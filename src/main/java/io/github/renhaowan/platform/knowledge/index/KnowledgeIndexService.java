package io.github.renhaowan.platform.knowledge.index;

import io.github.renhaowan.platform.knowledge.KnowledgeProperties;
import io.github.renhaowan.platform.knowledge.chunk.FrontMatter;
import io.github.renhaowan.platform.knowledge.chunk.KnowledgeChunk;
import io.github.renhaowan.platform.knowledge.chunk.MarkdownChunker;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.function.Supplier;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.Filter;
import org.springframework.ai.vectorstore.filter.FilterExpressionTextParser;

/**
 * 知识库索引：扫描目录 → content hash 比对 → 只重索引变更文档。
 * <p>启动路径上零 embedding 调用：hash 未变的文档直接跳过；首次部署才付一次全量成本。
 * 索引跑在独立线程池，不阻塞 Web 启动。单文档失败只标 FAILED，不影响其余文档。
 */
@Slf4j
public class KnowledgeIndexService {

    private final KnowledgeProperties properties;
    private final KnowledgeDocRepository repository;
    private final KnowledgeIndexJobRepository jobRepository;
    private final VectorStore vectorStore;
    private final MarkdownChunker chunker;
    private final ExecutorService executor;
    /** 当前向量模型名（来自管理后台「模型配置」）：模型切换后下次索引按名比对触发全量重建。 */
    private final Supplier<String> embeddingModelName;

    public KnowledgeIndexService(KnowledgeProperties properties, KnowledgeDocRepository repository,
            KnowledgeIndexJobRepository jobRepository, VectorStore vectorStore,
            MarkdownChunker chunker, ExecutorService executor, Supplier<String> embeddingModelName) {
        this.properties = properties;
        this.repository = repository;
        this.jobRepository = jobRepository;
        this.vectorStore = vectorStore;
        this.chunker = chunker;
        this.executor = executor;
        this.embeddingModelName = embeddingModelName;
    }

    /** 启动时调用：后台跑，不阻塞 Web 启动；已有任务在跑则跳过。 */
    public void indexAsync() {
        try {
            submitIndex("STARTUP", false);
        } catch (Exception e) {
            // 索引提交失败不能拖垮应用启动——知识库是增强能力，不是启动前置条件
            log.warn("启动索引提交失败：{}", e.getMessage());
        }
    }

    /**
     * 提交一次索引任务，立即返回 jobId。
     * <p>空返回值表示已有任务在运行（本实例或其他实例）——任务表的部分唯一索引是跨实例的互斥点。
     */
    public Optional<Long> submitIndex(String trigger, boolean force) {
        Optional<Long> jobId = jobRepository.start(trigger, force, properties.getJobTimeoutMinutes());
        if (jobId.isEmpty()) {
            log.info("已有知识库索引任务在运行，跳过本次 {} 触发", trigger);
            return Optional.empty();
        }
        executor.submit(() -> runJob(jobId.get(), force));
        return jobId;
    }

    private void runJob(long jobId, boolean force) {
        try {
            IndexResult result = index(force);
            jobRepository.finish(jobId, result);
            log.info("知识库索引完成 job={}：{}", jobId, result);
        } catch (Exception e) {
            jobRepository.fail(jobId, e.getMessage());
            log.warn("知识库索引失败 job={}：{}", jobId, e.getMessage());
        }
    }

    public List<KnowledgeIndexJobRepository.Job> jobs(int limit) {
        return jobRepository.recent(limit);
    }

    public Optional<KnowledgeIndexJobRepository.Job> job(long id) {
        return jobRepository.find(id);
    }

    /** 实际执行体；启动、手动重建共用。force=true 时忽略 hash，全部重新切块与向量化。 */
    public synchronized IndexResult index(boolean force) {
        Path root = Path.of(properties.getDirectory()).toAbsolutePath().normalize();
        if (!Files.isDirectory(root)) {
            log.info("知识库目录不存在，跳过索引：{}", root);
            return new IndexResult(0, 0, 0, 0, 0);
        }

        List<Path> files;
        try (Stream<Path> stream = Files.walk(root)) {
            files = stream.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().endsWith(".md"))
                    .sorted()
                    .toList();
        } catch (Exception e) {
            log.warn("知识库目录扫描失败 {}：{}", root, e.getMessage());
            return new IndexResult(0, 0, 0, 0, 0);
        }

        Set<String> presentPaths = new HashSet<>();
        String chunkConfig = chunkConfig();
        int indexed = 0;
        int skipped = 0;
        int failed = 0;

        for (int fileIndex = 0; fileIndex < files.size(); fileIndex++) {
            Path file = files.get(fileIndex);
            String docPath = root.relativize(file).toString().replace('\\', '/');
            presentPaths.add(docPath);
            if (docPath.indexOf('\'') >= 0) {
                // 检索过滤器里的字符串字面量用单引号；含单引号的路径暂不支持（极罕见）
                failed++;
                log.warn("知识文档路径含单引号，跳过：{}", docPath);
                continue;
            }
            try {
                String content = Files.readString(file, StandardCharsets.UTF_8);
                String hash = sha256(content);
                Optional<KnowledgeDoc> existing = repository.find(docPath);
                // FAILED 必须重试；chunk_config 参与比对，切块参数改了才不会继续用旧索引
                if (!force && existing.isPresent()
                        && KnowledgeDoc.STATUS_INDEXED.equals(existing.get().status())
                        && hash.equals(existing.get().contentHash())
                        && embeddingModelName.get().equals(existing.get().embeddingModel())
                        && chunkConfig.equals(existing.get().chunkConfig())) {
                    skipped++;
                    continue;
                }
                indexOne(docPath, content, hash, chunkConfig);
                indexed++;
            } catch (Exception e) {
                failed++;
                log.warn("知识文档索引失败 {}：{}", docPath, e.getMessage());
                markFailedQuietly(docPath);
            }
            if (properties.getIndexDelayMs() > 0 && fileIndex < files.size() - 1) {
                try {
                    Thread.sleep(properties.getIndexDelayMs());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    log.warn("知识库索引被中断，剩余文档下次扫描继续");
                    break;
                }
            }
        }

        int removed = 0;
        for (String known : repository.allPaths()) {
            if (!presentPaths.contains(known)) {
                try {
                    removeOne(known);
                    removed++;
                } catch (Exception e) {
                    log.warn("知识文档清理失败 {}：{}", known, e.getMessage());
                }
            }
        }
        return new IndexResult(files.size(), indexed, skipped, failed, removed);
    }

    private void indexOne(String docPath, String content, String hash, String chunkConfig) {
        FrontMatter frontMatter = FrontMatter.parse(content);
        String docTitle = firstNonBlank(frontMatter.title(),
                MarkdownChunker.firstH1(frontMatter.body()), fileNameWithoutSuffix(docPath));
        String visiblePermission = frontMatter.visiblePermission();
        List<KnowledgeChunk> chunks = chunker.chunk(frontMatter.body());

        List<Document> documents = new ArrayList<>(chunks.size());
        List<KnowledgeDocRepository.ChunkRef> refs = new ArrayList<>(chunks.size());
        for (int i = 0; i < chunks.size(); i++) {
            KnowledgeChunk chunk = chunks.get(i);
            String id = UUID.nameUUIDFromBytes(
                    (docPath + "#" + i).getBytes(StandardCharsets.UTF_8)).toString();

            Map<String, Object> metadata = new LinkedHashMap<>();
            metadata.put("doc_path", docPath);
            metadata.put("doc_title", docTitle);
            metadata.put("section", chunk.section());
            metadata.put("visible_permission", visiblePermission);
            metadata.put("chunk_index", i);
            metadata.put("embedding_model", embeddingModelName.get());
            // text 带前缀参与向量化；raw_text 保留正文，返回给模型时不重复来源标题
            metadata.put("raw_text", chunk.text());

            documents.add(Document.builder()
                    .id(id)
                    .text(chunk.prefixed(docTitle))
                    .metadata(metadata)
                    .build());
            refs.add(new KnowledgeDocRepository.ChunkRef(
                    id, docTitle, chunk.section(), i, visiblePermission, chunk.text()));
        }

        // 版本化写入：先写新块，成功后再删"新版本不再包含"的旧块。
        // 不能先按 doc_path 全删——重建期间该文档会出现检索空白窗口。
        Set<String> oldIds = repository.chunkIds(docPath);
        if (oldIds.isEmpty()) {
            // chunk 表没有记录说明上次写入可能中断，先清掉无法定位的孤儿向量
            vectorStore.delete(docFilter(docPath));
        }
        if (!documents.isEmpty()) {
            vectorStore.add(documents);
        }
        Set<String> newIds = documents.stream().map(Document::getId).collect(java.util.stream.Collectors.toSet());
        List<String> staleIds = oldIds.stream().filter(id -> !newIds.contains(id)).toList();
        if (!staleIds.isEmpty()) {
            vectorStore.delete(staleIds);
        }
        repository.replaceChunks(docPath, refs);
        repository.upsertDoc(new KnowledgeDoc(docPath, hash, chunkConfig, documents.size(),
                embeddingModelName.get(), LocalDateTime.now(), KnowledgeDoc.STATUS_INDEXED));
        log.info("知识文档已索引 {}（{} 块，清理旧块 {}）", docPath, documents.size(), staleIds.size());
    }

    private void removeOne(String docPath) {
        vectorStore.delete(docFilter(docPath));
        repository.deleteDoc(docPath);
        log.info("知识文档已移除 {}", docPath);
    }

    /** 用元数据过滤删除整篇文档的向量，不依赖 knowledge_chunk 里是否留有记录。 */
    private static Filter.Expression docFilter(String docPath) {
        return new FilterExpressionTextParser().parse("doc_path == '" + docPath + "'");
    }

    private String chunkConfig() {
        return MarkdownChunker.VERSION + "-" + properties.getMaxChars() + "-"
                + properties.getMinChars() + "-" + properties.getOverlapChars();
    }

    private void markFailedQuietly(String docPath) {
        try {
            repository.markFailed(docPath);
        } catch (Exception e) {
            log.warn("知识库状态写入失败 {}：{}", docPath, e.getMessage());
        }
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value.strip();
            }
        }
        return "";
    }

    private static String fileNameWithoutSuffix(String docPath) {
        String name = Path.of(docPath).getFileName().toString();
        return name.endsWith(".md") ? name.substring(0, name.length() - 3) : name;
    }

    private static String sha256(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                out.append(String.format("%02x", b));
            }
            return out.toString();
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    public record IndexResult(int total, int indexed, int skipped, int failed, int removed) {
    }
}
