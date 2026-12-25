package io.github.renhaowan.platform.aimodel.impl;

import io.github.renhaowan.platform.aimodel.AiModelConfigService.ModelConfig;
import java.net.http.HttpClient;
import java.time.Duration;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.retry.support.RetryTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * 按一份模型配置构建 OpenAI 兼容客户端（运行时决策与测试连接共用同一套地址拼接与超时设置）。
 * 每次构建返回独立实例；调用方（OpenAiPlanner）按配置缓存，配置变更时重建。
 */
@Component
public class ModelClientFactory {

    public OpenAiApi openAiApi(ModelConfig config, int connectTimeoutMs, int readTimeoutMs) {
        // 显式 HTTP/1.1：JDK HttpClient 默认对明文地址发起 h2c 升级，部分内网模型网关/反向代理不兼容
        HttpClient httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofMillis(connectTimeoutMs))
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(Duration.ofMillis(readTimeoutMs));
        return OpenAiApi.builder()
                .baseUrl(config.baseUrl())
                .apiKey(config.apiKey())
                .restClientBuilder(RestClient.builder().requestFactory(factory))
                .build();
    }

    public OpenAiChatModel chatModel(ModelConfig config, int connectTimeoutMs, int readTimeoutMs,
                                     RetryTemplate retryTemplate) {
        return OpenAiChatModel.builder()
                .openAiApi(openAiApi(config, connectTimeoutMs, readTimeoutMs))
                .defaultOptions(OpenAiChatOptions.builder()
                        .model(config.model())
                        .temperature(0.2)
                        .build())
                .retryTemplate(retryTemplate)
                .build();
    }

    public ChatClient chatClient(ModelConfig config, int connectTimeoutMs, int readTimeoutMs,
                                 RetryTemplate retryTemplate) {
        return ChatClient.builder(chatModel(config, connectTimeoutMs, readTimeoutMs, retryTemplate)).build();
    }
}
