package io.github.renhaowan.platform.agent.loop.impl;

import io.github.renhaowan.platform.agent.AgentProperties;
import io.github.renhaowan.platform.aimodel.AiModelConfigService;
import io.github.renhaowan.platform.aimodel.AiModelConfigService.ModelConfig;
import java.net.http.HttpClient;
import java.time.Duration;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.ai.retry.TransientAiException;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.retry.support.RetryTemplate;
import org.springframework.web.client.RestClient;
import reactor.core.publisher.Flux;

/**
 * 对话模型门面：按数据库中的当前模型配置懒构建 OpenAiChatModel，配置变更后下一次调用自动重建。
 * 未配置 API Key 时给出可操作的错误（指向管理后台「模型配置」），而不是把供应商 401 直接抛给前端。
 */
public class DynamicChatModel implements ChatModel {

    private final AiModelConfigService configService;
    private final AgentProperties properties;
    private volatile Built built;

    private record Built(ModelConfig config, ChatModel delegate) {
    }

    public DynamicChatModel(AiModelConfigService configService, AgentProperties properties) {
        this.configService = configService;
        this.properties = properties;
    }

    @Override
    public ChatResponse call(Prompt prompt) {
        return delegate().call(prompt);
    }

    @Override
    public Flux<ChatResponse> stream(Prompt prompt) {
        return delegate().stream(prompt);
    }

    @Override
    public ChatOptions getDefaultOptions() {
        return OpenAiChatOptions.builder()
                .model(configService.chat().model())
                .temperature(0.2)
                .build();
    }

    private ChatModel delegate() {
        ModelConfig config = configService.chat();
        if (!config.configured()) {
            throw new IllegalStateException("未配置对话模型（API Key 为空）：请在管理后台「模型配置」填写后重试");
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
            ChatModel delegate = build(config);
            built = new Built(config, delegate);
            return delegate;
        }
    }

    private ChatModel build(ModelConfig config) {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(properties.getLlmConnectTimeoutMs()))
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(Duration.ofMillis(properties.getLlmReadTimeoutMs()));
        OpenAiApi api = OpenAiApi.builder()
                .baseUrl(config.baseUrl())
                .apiKey(config.apiKey())
                .restClientBuilder(RestClient.builder().requestFactory(factory))
                .build();
        // 只重试供应商限流/5xx（TransientAiException）；读超时/连接失败不重试，
        // 避免供应商挂起时在 loop 线程里反复等待把一次对话拖到分钟级。
        RetryTemplate retryTemplate = RetryTemplate.builder()
                .maxAttempts(3)
                .retryOn(TransientAiException.class)
                .exponentialBackoff(500, 2.0, 4000)
                .build();
        return OpenAiChatModel.builder()
                .openAiApi(api)
                .defaultOptions(OpenAiChatOptions.builder()
                        .model(config.model())
                        .temperature(0.2)
                        .build())
                .retryTemplate(retryTemplate)
                .build();
    }
}
