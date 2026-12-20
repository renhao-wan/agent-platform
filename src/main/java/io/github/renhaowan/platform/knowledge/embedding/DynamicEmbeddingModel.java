package io.github.renhaowan.platform.knowledge.embedding;

import io.github.renhaowan.platform.aimodel.AiModelConfigService;
import io.github.renhaowan.platform.aimodel.AiModelConfigService.ModelConfig;
import io.github.renhaowan.platform.knowledge.KnowledgeProperties;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import org.springframework.ai.document.Document;
import org.springframework.ai.document.MetadataMode;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.ai.openai.OpenAiEmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingOptions;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.ai.retry.TransientAiException;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.retry.support.RetryTemplate;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

/**
 * 向量模型门面：按数据库中的当前 embedding 配置懒构建客户端，配置变更后自动重建。
 * <p>与 {@link DynamicChatModel} 同构；未配置 API Key 时在调用点抛可操作的错误，
 * 知识库模块本身照常装配（索引任务失败只记录在任务表，不影响平台其余功能）。
 */
public class DynamicEmbeddingModel implements EmbeddingModel {

    private final AiModelConfigService configService;
    private final KnowledgeProperties properties;
    private final EmbeddingUsageRepository usageRepository;
    private final MeterRegistry meterRegistry;
    private volatile Built built;

    private record Built(ModelConfig config, EmbeddingModel delegate) {
    }

    public DynamicEmbeddingModel(AiModelConfigService configService, KnowledgeProperties properties,
            EmbeddingUsageRepository usageRepository, MeterRegistry meterRegistry) {
        this.configService = configService;
        this.properties = properties;
        this.usageRepository = usageRepository;
        this.meterRegistry = meterRegistry;
    }

    @Override
    public EmbeddingResponse call(EmbeddingRequest request) {
        return delegate().call(request);
    }

    @Override
    public float[] embed(Document document) {
        return delegate().embed(document);
    }

    @Override
    public int dimensions() {
        return properties.getEmbeddingDimensions();
    }

    private EmbeddingModel delegate() {
        ModelConfig config = configService.embedding();
        if (!config.configured()) {
            throw new IllegalStateException(
                    "未配置知识库向量模型（API Key 为空）：请在管理后台「模型配置」填写后重试");
        }
        Built current = built;
        if (current != null && current.config().equals(config)) {
            return current.delegate();
        }
        synchronized (this) {
            current = built;
            if (current != null && current.config().equals(config)) {
                return current.delegate();
            }
            EmbeddingModel delegate = build(config);
            built = new Built(config, delegate);
            return delegate;
        }
    }

    private EmbeddingModel build(ModelConfig config) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofMillis(properties.getEmbeddingConnectTimeoutMs()));
        requestFactory.setReadTimeout(Duration.ofMillis(properties.getEmbeddingReadTimeoutMs()));

        OpenAiApi api = OpenAiApi.builder()
                .baseUrl(config.baseUrl())
                .apiKey(config.apiKey())
                .embeddingsPath("/v1/embeddings")
                .restClientBuilder(RestClient.builder().requestFactory(requestFactory))
                .build();
        // 只对可恢复错误重试：4xx（配额/鉴权/参数错）重试多少次都不会成功
        RetryTemplate retryTemplate = RetryTemplate.builder()
                .maxAttempts(properties.getEmbeddingMaxAttempts())
                .exponentialBackoff(properties.getEmbeddingRetryInitialBackoffMs(),
                        properties.getEmbeddingRetryMultiplier(),
                        properties.getEmbeddingRetryMaxBackoffMs())
                .retryOn(TransientAiException.class)
                .retryOn(ResourceAccessException.class)
                .build();
        EmbeddingModel delegate = new OpenAiEmbeddingModel(api, MetadataMode.EMBED,
                OpenAiEmbeddingOptions.builder().model(config.model()).build(),
                retryTemplate);
        return new UsageRecordingEmbeddingModel(delegate, usageRepository, config.model(), meterRegistry);
    }
}
