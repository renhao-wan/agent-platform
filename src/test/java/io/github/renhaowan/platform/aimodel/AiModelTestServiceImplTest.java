package io.github.renhaowan.platform.aimodel;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.github.tomakehurst.wiremock.WireMockServer;
import io.github.renhaowan.platform.aimodel.AiModelConfigService.ModelConfig;
import io.github.renhaowan.platform.aimodel.AiModelTestService.TestCommand;
import io.github.renhaowan.platform.aimodel.AiModelTestService.TestResult;
import io.github.renhaowan.platform.aimodel.AiModelTestService.ToolCalling;
import io.github.renhaowan.platform.aimodel.impl.AiModelTestServiceImpl;
import io.github.renhaowan.platform.aimodel.impl.ModelClientFactory;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class AiModelTestServiceImplTest {

    private static final String PONG_BODY = """
            {
              "id": "chatcmpl-1",
              "object": "chat.completion",
              "created": 1,
              "model": "test-model",
              "choices": [{"index": 0, "message": {"role": "assistant", "content": "pong"}, "finish_reason": "stop"}],
              "usage": {"prompt_tokens": 5, "completion_tokens": 1, "total_tokens": 6}
            }
            """;

    private static final String TOOL_CALL_BODY = """
            {
              "id": "chatcmpl-2",
              "object": "chat.completion",
              "created": 1,
              "model": "test-model",
              "choices": [{"index": 0, "message": {"role": "assistant", "content": null, "tool_calls": [
                {"id": "call_1", "type": "function", "function": {"name": "connection_probe", "arguments": "{\\"text\\":\\"ping\\"}"}}
              ]}, "finish_reason": "tool_calls"}],
              "usage": {"prompt_tokens": 10, "completion_tokens": 5, "total_tokens": 15}
            }
            """;

    private static WireMockServer server;
    private final AiModelConfigService configService = mock(AiModelConfigService.class);
    private final AiModelTestServiceImpl service =
            new AiModelTestServiceImpl(configService, new ModelClientFactory());

    @BeforeAll
    static void startServer() {
        server = new WireMockServer(options().dynamicPort());
        server.start();
    }

    @AfterAll
    static void stopServer() {
        server.stop();
    }

    @BeforeEach
    void resetStubs() {
        server.resetAll();
    }

    private String baseUrl() {
        return "http://localhost:" + server.port();
    }

    private void stubChat(String body) {
        server.stubFor(post(urlEqualTo("/v1/chat/completions"))
                .atPriority(5)
                .willReturn(aResponse().withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody(body)));
    }

    private TestCommand command(String apiKey) {
        return new TestCommand(null, baseUrl(), "test-model", apiKey, Map.of());
    }

    @Test
    void successfulTestReportsReplyLatencyAndToolSupport() {
        stubChat(PONG_BODY);
        server.stubFor(post(urlEqualTo("/v1/chat/completions"))
                .withRequestBody(containing("connection_probe"))
                .atPriority(1)
                .willReturn(aResponse().withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody(TOOL_CALL_BODY)));

        TestResult result = service.test(command("test-key"));

        assertThat(result.ok()).isTrue();
        assertThat(result.reply()).isEqualTo("pong");
        assertThat(result.toolCalling()).isEqualTo(ToolCalling.SUPPORTED);
        assertThat(result.message()).contains("连接成功");
        assertThat(result.latencyMs()).isGreaterThanOrEqualTo(0);
        server.verify(postRequestedFor(urlEqualTo("/v1/chat/completions"))
                .withHeader("Authorization", equalTo("Bearer test-key")));
    }

    @Test
    void successWithoutToolCallIsInconclusive() {
        stubChat(PONG_BODY);

        TestResult result = service.test(command("test-key"));

        assertThat(result.ok()).isTrue();
        assertThat(result.toolCalling()).isEqualTo(ToolCalling.UNKNOWN);
    }

    @Test
    void rejectedToolProbeReportsToolCallingUnsupported() {
        stubChat(PONG_BODY);
        server.stubFor(post(urlEqualTo("/v1/chat/completions"))
                .withRequestBody(containing("connection_probe"))
                .atPriority(1)
                .willReturn(aResponse().withStatus(400)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"error\":{\"message\":\"tools is not supported\"}}")));

        TestResult result = service.test(command("test-key"));

        assertThat(result.ok()).isTrue();
        assertThat(result.toolCalling()).isEqualTo(ToolCalling.UNSUPPORTED);
        assertThat(result.reply()).isEqualTo("pong");
    }

    @Test
    void unauthorizedIsReportedWithActionableMessage() {
        server.stubFor(post(urlEqualTo("/v1/chat/completions"))
                .willReturn(aResponse().withStatus(401)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"error\":{\"message\":\"invalid api key\"}}")));

        TestResult result = service.test(command("bad-key"));

        assertThat(result.ok()).isFalse();
        assertThat(result.message()).contains("401").contains("API Key");
        assertThat(result.message()).doesNotContain("bad-key");
    }

    @Test
    void notFoundSuggestsCheckingBaseUrlSuffix() {
        server.stubFor(post(urlEqualTo("/v1/v1/chat/completions"))
                .willReturn(aResponse().withStatus(404).withBody("not found")));

        TestResult result = service.test(
                new TestCommand(null, baseUrl() + "/v1", "test-model", "test-key", Map.of()));

        assertThat(result.ok()).isFalse();
        assertThat(result.message()).contains("404").contains("接口地址");
    }

    @Test
    void serverErrorIncludesStatusAndDetail() {
        server.stubFor(post(urlEqualTo("/v1/chat/completions"))
                .willReturn(aResponse().withStatus(500)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"error\":{\"message\":\"upstream overloaded\"}}")));

        TestResult result = service.test(command("test-key"));

        assertThat(result.ok()).isFalse();
        assertThat(result.message()).contains("500").contains("upstream overloaded");
    }

    @Test
    void blankApiKeyWithSavedConfigReusesStoredKey() {
        stubChat(PONG_BODY);
        when(configService.requireModel(5L)).thenReturn(
                new ModelConfig(5L, "已保存", baseUrl(), "stored-key", "test-model", Map.of()));

        TestResult result = service.test(new TestCommand(5L, baseUrl(), "test-model", "", Map.of()));

        assertThat(result.ok()).isTrue();
        server.verify(postRequestedFor(urlEqualTo("/v1/chat/completions"))
                .withHeader("Authorization", equalTo("Bearer stored-key")));
    }

    @Test
    void blankApiKeyWithoutSavedConfigIsRejected() {
        assertThatThrownBy(() -> service.test(command("  ")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("API Key");
        assertThatThrownBy(() -> service.test(new TestCommand(null, baseUrl(), " ", "k", Map.of())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("模型名称");
        assertThatThrownBy(() -> service.test(new TestCommand(null, "localhost:8080", "m", "k", Map.of())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("http://");
    }

    @Test
    void connectionFailureIsReportedInsteadOfThrown() {
        // 没有监听该端口的本地地址：连接被拒绝
        int unusedPort;
        try (java.net.ServerSocket socket = new java.net.ServerSocket(0)) {
            unusedPort = socket.getLocalPort();
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }

        TestResult result = service.test(
                new TestCommand(null, "http://127.0.0.1:" + unusedPort, "test-model", "k", Map.of()));

        assertThat(result.ok()).isFalse();
        assertThat(result.message()).contains("无法连接接口地址");
    }
}
