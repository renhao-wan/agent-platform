package io.github.renhaowan.platform.agent.loop.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.sun.net.httpserver.HttpServer;
import io.github.renhaowan.platform.agent.AgentProperties;
import io.github.renhaowan.platform.aimodel.AiModelConfigService;
import io.github.renhaowan.platform.aimodel.AiModelConfigService.ModelConfig;
import java.net.InetSocketAddress;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.web.client.ResourceAccessException;

class DynamicChatModelTest {

    @Test
    void unconfiguredKeyFailsWithActionableMessage() {
        AiModelConfigService service = mock(AiModelConfigService.class);
        when(service.chat()).thenReturn(new ModelConfig("chat", "https://api.deepseek.com", "", "deepseek-flash", java.util.Map.of()));
        DynamicChatModel model = new DynamicChatModel(service, new AgentProperties());

        assertThatThrownBy(() -> model.call(new Prompt("你好")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("模型配置");
    }

    @Test
    void defaultOptionsFollowCurrentModelConfig() {
        AiModelConfigService service = mock(AiModelConfigService.class);
        when(service.chat()).thenReturn(
                new ModelConfig("chat", "https://api.deepseek.com", "k", "deepseek-flash", java.util.Map.of()),
                new ModelConfig("chat", "https://api.deepseek.com", "k", "deepseek-chat", java.util.Map.of()));
        DynamicChatModel model = new DynamicChatModel(service, new AgentProperties());

        assertThat(model.getDefaultOptions().getModel()).isEqualTo("deepseek-flash");
        assertThat(model.getDefaultOptions().getModel()).isEqualTo("deepseek-chat");
    }

    @Test
    void honorsConfiguredReadTimeout() throws Exception {
        HttpServer slow = HttpServer.create(new InetSocketAddress(0), 0);
        slow.createContext("/v1/chat/completions", exchange -> {
            try {
                Thread.sleep(2000);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        slow.setExecutor(java.util.concurrent.Executors.newCachedThreadPool());
        slow.start();
        try {
            AiModelConfigService service = mock(AiModelConfigService.class);
            when(service.chat()).thenReturn(new ModelConfig("chat",
                    "http://localhost:" + slow.getAddress().getPort(), "test-key", "test-model", java.util.Map.of()));
            AgentProperties properties = new AgentProperties();
            properties.setLlmReadTimeoutMs(200);
            DynamicChatModel model = new DynamicChatModel(service, properties);
            long startedAt = System.nanoTime();

            assertThatThrownBy(() -> model.call(new Prompt("你好")))
                    .isInstanceOf(ResourceAccessException.class);
            assertThat(Duration.ofNanos(System.nanoTime() - startedAt))
                    .isLessThan(Duration.ofSeconds(2));
        } finally {
            slow.stop(0);
        }
    }
}
