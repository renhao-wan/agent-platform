package io.github.renhaowan.platform.knowledge;

import io.github.renhaowan.platform.aimodel.AiModelConfigService;
import io.github.renhaowan.platform.knowledge.chunk.MarkdownChunker;
import io.github.renhaowan.platform.knowledge.embedding.DynamicEmbeddingModel;
import io.github.renhaowan.platform.knowledge.embedding.EmbeddingUsageRepository;
import io.github.renhaowan.platform.knowledge.eval.KnowledgeEvalService;
import io.github.renhaowan.platform.knowledge.index.KnowledgeDocRepository;
import io.github.renhaowan.platform.knowledge.index.KnowledgeIndexJobRepository;
import io.github.renhaowan.platform.knowledge.index.KnowledgeIndexService;
import io.github.renhaowan.platform.knowledge.search.KnowledgeSearchAuditRepository;
import io.github.renhaowan.platform.knowledge.search.KnowledgeSearchService;
import io.github.renhaowan.platform.knowledge.search.KnowledgeSearchTool;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.pgvector.PgVectorStore;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;

/**
 * 知识库装配。整个配置类受 {@link KnowledgeEnabledCondition}（platform.knowledge.enabled）控制，
 * 测试环境置 false 即可不连 Postgres、不注册工具。
 * <p>为什么手动构造而不走 starter 自动配置：chat 与 embedding 是两套独立配置（模型/密钥/地址），
 * embedding 配置在管理后台维护，动态客户端见 {@link DynamicEmbeddingModel}；
 * 自动配置还会抓主 DataSource，也不适合。
 */
@Slf4j
@Configuration
@Conditional(KnowledgeEnabledCondition.class)
public class KnowledgeConfig {

    @Bean(destroyMethod = "close")
    public KnowledgeJdbc knowledgeJdbc(KnowledgeProperties properties) {
        try {
            return new KnowledgeJdbc(properties);
        } catch (RuntimeException e) {
            // 配置了 key 却连不上向量库属于部署错误：明确失败，不静默摘掉知识库
            throw new IllegalStateException(
                    "知识库 Postgres 不可用（" + properties.getVectorStoreUrl()
                            + "）。请先启动 pgvector（docker compose up -d pgvector），"
                            + "或设置 platform.knowledge.enabled=false 以禁用知识库。", e);
        }
    }

    @Bean
    public KnowledgeDocRepository knowledgeDocRepository(KnowledgeJdbc knowledgeJdbc) {
        KnowledgeDocRepository repository = new KnowledgeDocRepository(knowledgeJdbc.jdbcTemplate());
        repository.initSchema();
        return repository;
    }

    @Bean
    public KnowledgeIndexJobRepository knowledgeIndexJobRepository(KnowledgeJdbc knowledgeJdbc) {
        KnowledgeIndexJobRepository repository = new KnowledgeIndexJobRepository(knowledgeJdbc.jdbcTemplate());
        repository.initSchema();
        return repository;
    }

    @Bean
    public KnowledgeSearchAuditRepository knowledgeSearchAuditRepository(KnowledgeJdbc knowledgeJdbc,
            KnowledgeProperties properties) {
        KnowledgeSearchAuditRepository repository =
                new KnowledgeSearchAuditRepository(knowledgeJdbc.jdbcTemplate());
        repository.initSchema();
        int purged = repository.purgeOlderThan(properties.getAuditRetentionDays());
        if (purged > 0) {
            log.info("已清理过期检索审计 {} 条（留存 {} 天）", purged, properties.getAuditRetentionDays());
        }
        return repository;
    }

    @Bean
    public EmbeddingUsageRepository embeddingUsageRepository(KnowledgeJdbc knowledgeJdbc) {
        EmbeddingUsageRepository repository = new EmbeddingUsageRepository(knowledgeJdbc.jdbcTemplate());
        repository.initSchema();
        return repository;
    }

    @Bean
    public EmbeddingModel knowledgeEmbeddingModel(AiModelConfigService configService,
            KnowledgeProperties properties, EmbeddingUsageRepository usageRepository,
            MeterRegistry meterRegistry) {
        return new DynamicEmbeddingModel(configService, properties, usageRepository, meterRegistry);
    }

    @Bean
    public VectorStore knowledgeVectorStore(KnowledgeJdbc knowledgeJdbc,
            EmbeddingModel knowledgeEmbeddingModel, KnowledgeProperties properties) {
        return PgVectorStore.builder(knowledgeJdbc.jdbcTemplate(), knowledgeEmbeddingModel)
                // dimensions 必须与 embedding 模型一致；写在配置里而不是靠模型自省，
                // 是为了让"换了维度不匹配的模型"在建表阶段就暴露，而不是查询时才报错。
                .dimensions(properties.getEmbeddingDimensions())
                .distanceType(PgVectorStore.PgDistanceType.COSINE_DISTANCE)
                .indexType(PgVectorStore.PgIndexType.HNSW)
                .initializeSchema(true)
                .vectorTableName("knowledge_vector")
                .build();
    }

    @Bean
    public MarkdownChunker markdownChunker(KnowledgeProperties properties) {
        return new MarkdownChunker(properties.getMaxChars(), properties.getMinChars(), properties.getOverlapChars());
    }

    @Bean(destroyMethod = "shutdown")
    public ExecutorService knowledgeIndexExecutor() {
        return Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "knowledge-index-0");
            thread.setDaemon(false);
            return thread;
        });
    }

    @Bean
    public KnowledgeIndexService knowledgeIndexService(KnowledgeProperties properties,
            KnowledgeDocRepository repository, KnowledgeIndexJobRepository jobRepository,
            VectorStore vectorStore, MarkdownChunker markdownChunker,
            ExecutorService knowledgeIndexExecutor, AiModelConfigService configService) {
        return new KnowledgeIndexService(properties, repository, jobRepository, vectorStore,
                markdownChunker, knowledgeIndexExecutor, () -> configService.embedding().model());
    }

    @Bean
    public KnowledgeSearchService knowledgeSearchService(VectorStore vectorStore,
            KnowledgeProperties properties, KnowledgeDocRepository docRepository,
            KnowledgeSearchAuditRepository auditRepository, MeterRegistry meterRegistry) {
        return new KnowledgeSearchService(vectorStore, properties, docRepository, auditRepository,
                meterRegistry);
    }

    @Bean
    public KnowledgeHealthIndicator knowledgeHealthIndicator(KnowledgeJdbc knowledgeJdbc) {
        return new KnowledgeHealthIndicator(knowledgeJdbc);
    }

    @Bean
    public KnowledgeEvalService knowledgeEvalService(KnowledgeSearchService searchService,
            KnowledgeProperties properties) {
        return new KnowledgeEvalService(searchService, properties);
    }

    @Bean
    public KnowledgeSearchTool knowledgeSearchTool(KnowledgeSearchService searchService,
            KnowledgeProperties properties) {
        return new KnowledgeSearchTool(searchService, properties);
    }

    @Bean
    public ApplicationRunner knowledgeIndexRunner(KnowledgeIndexService indexService) {
        return args -> {
            log.info("知识库已启用，开始后台索引");
            indexService.indexAsync();
        };
    }
}
