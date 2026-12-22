package io.github.renhaowan.platform.gateway.forward;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import io.github.renhaowan.platform.common.TraceContext;
import io.github.renhaowan.platform.gateway.credential.CredentialUnavailableException;
import io.github.renhaowan.platform.gateway.credential.SourceConnectionService;
import io.github.renhaowan.platform.gateway.credential.entity.SourceConnection;
import io.github.renhaowan.platform.gateway.forward.auth.AuthContext;
import io.github.renhaowan.platform.gateway.forward.auth.AuthResult;
import io.github.renhaowan.platform.gateway.forward.auth.AuthStrategy;
import io.github.renhaowan.platform.gateway.forward.auth.AuthStrategyRegistry;
import io.github.renhaowan.platform.gateway.forward.auth.NoneAuthStrategy;
import io.github.renhaowan.platform.gateway.forward.auth.StaticHeaderAuthStrategy;
import io.github.renhaowan.platform.gateway.forward.identity.OutboundIdentity;
import io.github.renhaowan.platform.gateway.forward.identity.OutboundIdentityMode;
import io.github.renhaowan.platform.gateway.registry.entity.ToolDefinition;
import io.github.renhaowan.platform.gateway.usertoken.UserTokenService;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class GenericHttpForwarderTest {

    private HttpServer server;
    private int port;
    private SourceConnectionService connectionService;
    private GenericHttpForwarder forwarder;
    private final AtomicReference<String> lastQuery = new AtomicReference<>();
    private final AtomicReference<String> lastBody = new AtomicReference<>();
    private final AtomicReference<String> lastRawPath = new AtomicReference<>();
    private final AtomicReference<String> lastTraceHeader = new AtomicReference<>();

    @BeforeEach
    void start() throws Exception {
        connectionService = mock(SourceConnectionService.class);
        stubSource("booking", "delegation-header", "X-On-Behalf-Of-User",
                "static-header",
                Map.of(StaticHeaderAuthStrategy.CONFIG_HEADER_NAME, "X-Service-Key"),
                Map.of(StaticHeaderAuthStrategy.CONFIG_HEADER_VALUE, "booking-service-key"));
        forwarder = new GenericHttpForwarder(
                new ForwardProperties(),
                new AuthStrategyRegistry(List.of(new StaticHeaderAuthStrategy(), new NoneAuthStrategy())),
                connectionService, mock(UserTokenService.class));

        server = HttpServer.create(new InetSocketAddress(0), 0);
        port = server.getAddress().getPort();
        server.createContext("/ping", exchange -> {
            lastQuery.set(exchange.getRequestURI().getRawQuery());
            lastTraceHeader.set(exchange.getRequestHeaders().getFirst(TraceContext.HEADER));
            byte[] body = "{\"service\":\"ok\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.createContext("/echo", exchange -> {
            lastBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] body = lastBody.get().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.createContext("/big", exchange -> {
            byte[] body = ("x".repeat(10000)).getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.createContext("/emoji", exchange -> {
            // 截断点恰好落在 emoji 代理对中间
            byte[] body = ("a".repeat(GenericHttpForwarder.MAX_BODY_CHARS - 1) + "😀")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.createContext("/rooms/", exchange -> {
            lastRawPath.set(exchange.getRequestURI().getRawPath());
            byte[] body = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.createContext("/broken", exchange -> exchange.sendResponseHeaders(500, -1));
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private void stubSource(String sourceKey, String identityMode, String onBehalfHeaderName,
                            String strategyType, Map<String, String> publicConfig,
                            Map<String, String> secretConfig) {
        SourceConnection connection = new SourceConnection();
        connection.setSourceKey(sourceKey);
        connection.setIdentityMode(identityMode);
        connection.setOnBehalfHeaderName(onBehalfHeaderName);
        when(connectionService.findConnection(sourceKey)).thenReturn(Optional.of(connection));
        when(connectionService.resolveCredential(eq(sourceKey), eq(SourceConnectionService.PURPOSE_INVOKE)))
                .thenReturn(Optional.of(new SourceConnectionService.ResolvedCredential(
                        strategyType, publicConfig, secretConfig)));
    }

    private ToolDefinition tool(String method, String template) {
        ToolDefinition tool = new ToolDefinition();
        tool.setSourceKey("booking");
        tool.setHttpMethod(method);
        tool.setUrlTemplate(template);
        return tool;
    }

    private ObjectNode args(String json) throws Exception {
        return (ObjectNode) new ObjectMapper().readTree(json);
    }

    private static OutboundIdentity delegation(String externalUserId) {
        return new OutboundIdentity(OutboundIdentityMode.DELEGATION_HEADER, externalUserId, null);
    }

    @Test
    void getForwardsRemainingArgsAsQuery() throws Exception {
        var result = forwarder.forward(tool("GET", "http://localhost:" + port + "/ping"),
                args("{\"name\":\"room-a\",\"capacity\":8}"), delegation(null));

        assertThat(result.success()).isTrue();
        assertThat(result.status()).isEqualTo(200);
        assertThat(result.body()).contains("\"service\":\"ok\"");
        assertThat(lastQuery.get()).contains("name=room-a").contains("capacity=8");
    }

    @Test
    void outboundRequestCarriesCurrentTraceId() throws Exception {
        TraceContext.set("0123456789abcdef");
        try {
            forwarder.forward(tool("GET", "http://localhost:" + port + "/ping"), args("{}"), delegation(null));

            assertThat(lastTraceHeader.get()).isEqualTo("0123456789abcdef");
        } finally {
            TraceContext.clear();
        }
    }

    @Test
    void outboundRequestOmitsTraceHeaderOutsideRequestContext() throws Exception {
        forwarder.forward(tool("GET", "http://localhost:" + port + "/ping"), args("{}"), delegation(null));

        assertThat(lastTraceHeader.get()).isNull();
    }

    @Test
    void postForwardsRemainingArgsAsJsonBody() throws Exception {
        var result = forwarder.forward(tool("POST", "http://localhost:" + port + "/echo"),
                args("{\"roomId\":1,\"title\":\"周会\"}"), delegation(null));

        assertThat(result.success()).isTrue();
        assertThat(result.body()).contains("\"roomId\":1").contains("周会");
        assertThat(lastBody.get()).contains("周会");
    }

    @Test
    void pathParamsFilledAndExcludedFromBody() throws Exception {
        var result = forwarder.forward(tool("POST", "http://localhost:" + port + "/echo/{id}/cancel"),
                args("{\"id\":42,\"reason\":\"日程冲突\"}"), delegation(null));

        assertThat(result.success()).isTrue();
        assertThat(lastBody.get()).doesNotContain("\"id\"");
        assertThat(lastBody.get()).contains("日程冲突");
    }

    @Test
    void missingPathParamIsRejectedWithoutSendingRequest() throws Exception {
        var result = forwarder.forward(tool("GET", "http://localhost:" + port + "/rooms/{name}"),
                args("{}"), delegation(null));

        assertThat(result.success()).isFalse();
        assertThat(result.status()).isZero();
        assertThat(result.error()).contains("缺少必填参数").contains("name");
    }

    @Test
    void pathValueIsPercentEncodedNotFormEncoded() throws Exception {
        var result = forwarder.forward(tool("GET", "http://localhost:" + port + "/rooms/{name}"),
                args("{\"name\":\"大 会议室\"}"), delegation(null));

        assertThat(result.success()).isTrue();
        // 路径段里的空格必须是 %20；URLEncoder 的 '+' 在 path 中是字面量，会被后端当成不同的名字
        assertThat(lastRawPath.get()).contains("%20").doesNotContain("+");
    }

    @Test
    void oversizedResponseTruncatedTo8KB() {
        var result = forwarder.forward(tool("GET", "http://localhost:" + port + "/big"), null, delegation(null));

        assertThat(result.success()).isTrue();
        assertThat(result.body().length()).isEqualTo(GenericHttpForwarder.MAX_BODY_CHARS);
    }

    @Test
    void truncationDoesNotSplitSurrogatePair() {
        var result = forwarder.forward(tool("GET", "http://localhost:" + port + "/emoji"), null, delegation(null));

        assertThat(result.success()).isTrue();
        assertThat(result.body().length()).isEqualTo(GenericHttpForwarder.MAX_BODY_CHARS - 1);
        assertThat(Character.isHighSurrogate(result.body().charAt(result.body().length() - 1))).isFalse();
    }

    @Test
    void backendErrorBecomesFailedResult() {
        var result = forwarder.forward(tool("GET", "http://localhost:" + port + "/broken"), null, delegation(null));

        assertThat(result.success()).isFalse();
        assertThat(result.unknown()).isFalse();
        assertThat(result.error()).contains("500");
    }

    @Test
    void unreachableBackendIsDefinitelyNotDelivered() {
        var result = forwarder.forward(tool("GET", "http://localhost:1/ping"), null, delegation(null));

        assertThat(result.success()).isFalse();
        assertThat(result.unknown()).isFalse();
        assertThat(result.error()).contains("请求未送达");
    }

    @Test
    void localConstructionFailureIsNotReportedAsUnknown() {
        // 非法 URL 在请求发出之前就失败，不能按"结果未知"让模型去查询业务状态
        var result = forwarder.forward(tool("GET", "http://bad host/rooms"), null, delegation(null));

        assertThat(result.success()).isFalse();
        assertThat(result.unknown()).isFalse();
        assertThat(result.error()).contains("调用未发出");
    }

    @Test
    void authHeaderAttachedWhenConfigured() {
        AtomicReference<String> receivedKey = new AtomicReference<>();
        server.createContext("/secure", exchange -> {
            receivedKey.set(exchange.getRequestHeaders().getFirst("X-Service-Key"));
            byte[] body = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        ToolDefinition secureTool = tool("GET", "http://localhost:" + port + "/secure");

        var result = forwarder.forward(secureTool, null, delegation(null));

        assertThat(result.success()).isTrue();
        assertThat(receivedKey.get()).isEqualTo("booking-service-key");
    }

    @Test
    void noneStrategySendsNoAuthHeader() {
        stubSource("booking", "delegation-header", "X-On-Behalf-Of-User",
                "none", Map.of(), Map.of());
        AtomicReference<String> receivedKey = new AtomicReference<>("unset");
        server.createContext("/anon", exchange -> {
            receivedKey.set(exchange.getRequestHeaders().getFirst("X-Service-Key"));
            byte[] body = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });

        var result = forwarder.forward(tool("GET", "http://localhost:" + port + "/anon"), null, delegation(null));

        assertThat(result.success()).isTrue();
        assertThat(receivedKey.get()).isNull();
    }

    @Test
    void missingConnectionFailsClosedWithoutSendingRequest() {
        AtomicInteger hits = new AtomicInteger();
        server.createContext("/never-conn", exchange -> {
            hits.incrementAndGet();
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        ToolDefinition tool = tool("GET", "http://localhost:" + port + "/never-conn");
        tool.setSourceKey("unregistered");

        var result = forwarder.forward(tool, null, delegation(null));

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("未配置连接信息");
        assertThat(hits.get()).isZero();
    }

    @Test
    void missingCredentialFailsClosedWithoutSendingRequest() {
        SourceConnection connection = new SourceConnection();
        connection.setSourceKey("booking");
        connection.setIdentityMode("delegation-header");
        when(connectionService.findConnection("booking")).thenReturn(Optional.of(connection));
        when(connectionService.resolveCredential(eq("booking"), eq("invoke"))).thenReturn(Optional.empty());
        AtomicInteger hits = new AtomicInteger();
        server.createContext("/never-cred", exchange -> {
            hits.incrementAndGet();
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });

        var result = forwarder.forward(tool("GET", "http://localhost:" + port + "/never-cred"), null, delegation(null));

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("未配置连接凭证");
        assertThat(hits.get()).isZero();
    }

    @Test
    void undecryptableCredentialFailsClosedWithSafeMessage() {
        SourceConnection connection = new SourceConnection();
        connection.setSourceKey("booking");
        connection.setIdentityMode("delegation-header");
        when(connectionService.findConnection("booking")).thenReturn(Optional.of(connection));
        when(connectionService.resolveCredential(eq("booking"), eq("invoke")))
                .thenThrow(new CredentialUnavailableException("凭证无法解密"));
        AtomicInteger hits = new AtomicInteger();
        server.createContext("/never-decrypt", exchange -> {
            hits.incrementAndGet();
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });

        var result = forwarder.forward(tool("GET", "http://localhost:" + port + "/never-decrypt"), null, delegation(null));

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("连接凭证无法解密").contains("请联系管理员")
                .doesNotContain("凭证无法解密：").doesNotContain("Cipher");
        assertThat(hits.get()).isZero();
    }

    @Test
    void customAuthStrategyCanAddHeaderAndQueryParameter() throws Exception {
        AtomicReference<String> receivedAuth = new AtomicReference<>();
        server.createContext("/custom-auth", exchange -> {
            receivedAuth.set(exchange.getRequestHeaders().getFirst("X-Custom-Auth"));
            lastQuery.set(exchange.getRequestURI().getRawQuery());
            byte[] body = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        AuthStrategy custom = new AuthStrategy() {
            @Override
            public String type() {
                return "test-custom";
            }

            @Override
            public AuthResult apply(AuthContext context) {
                return AuthResult.ok(
                        Map.of("X-Custom-Auth", context.secretConfig().get("token")),
                        Map.of("sig", "abc"));
            }
        };
        stubSource("booking", "delegation-header", "X-On-Behalf-Of-User",
                "test-custom", Map.of(), Map.of("token", "emp-7"));
        GenericHttpForwarder customForwarder = new GenericHttpForwarder(
                new ForwardProperties(),
                new AuthStrategyRegistry(List.of(new StaticHeaderAuthStrategy(), custom)),
                connectionService, mock(UserTokenService.class));
        ToolDefinition tool = tool("GET", "http://localhost:" + port + "/custom-auth");

        var result = customForwarder.forward(tool, args("{\"room\":1}"), delegation("emp-7"));

        assertThat(result.success()).isTrue();
        assertThat(receivedAuth.get()).isEqualTo("emp-7");
        assertThat(lastQuery.get()).contains("room=1").contains("sig=abc");
    }

    @Test
    void unknownAuthStrategyFailsClosedWithoutSendingRequest() {
        stubSource("booking", "delegation-header", "X-On-Behalf-Of-User",
                "not-registered", Map.of(), Map.of());
        AtomicInteger hits = new AtomicInteger();
        server.createContext("/never", exchange -> {
            hits.incrementAndGet();
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        ToolDefinition tool = tool("GET", "http://localhost:" + port + "/never");

        var result = forwarder.forward(tool, null, delegation(null));

        assertThat(result.success()).isFalse();
        assertThat(result.unknown()).isFalse();
        assertThat(result.error()).contains("连接凭证不可用").doesNotContain("not-registered");
        assertThat(hits.get()).isZero();
    }

    @Test
    void onBehalfOfUserHeaderCarriesExternalUserId() {
        AtomicReference<String> received = new AtomicReference<>();
        server.createContext("/whoami", exchange -> {
            received.set(exchange.getRequestHeaders().getFirst(GenericHttpForwarder.ON_BEHALF_OF_HEADER));
            byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });

        // external_user_id 是业务系统用户号（可以是工号这类字符串），不是平台数字 uid
        var result = forwarder.forward(tool("GET", "http://localhost:" + port + "/whoami"), null, delegation("emp-042"));

        assertThat(result.success()).isTrue();
        assertThat(received.get()).isEqualTo("emp-042");
    }

    @Test
    void customOnBehalfHeaderNameIsUsed() {
        stubSource("booking", "delegation-header", "X-User-Id",
                "none", Map.of(), Map.of());
        AtomicReference<String> customHeader = new AtomicReference<>();
        server.createContext("/whoami-custom", exchange -> {
            customHeader.set(exchange.getRequestHeaders().getFirst("X-User-Id"));
            byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });

        var result = forwarder.forward(tool("GET", "http://localhost:" + port + "/whoami-custom"), null, delegation("emp-9"));

        assertThat(result.success()).isTrue();
        assertThat(customHeader.get()).isEqualTo("emp-9");
    }

    @Test
    void sharedServiceAccountDoesNotSendOnBehalfHeader() {
        stubSource("booking", "shared-service-account", "X-On-Behalf-Of-User",
                "none", Map.of(), Map.of());
        AtomicReference<String> received = new AtomicReference<>("unset");
        server.createContext("/whoami-shared", exchange -> {
            received.set(exchange.getRequestHeaders().getFirst(GenericHttpForwarder.ON_BEHALF_OF_HEADER));
            byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });

        var result = forwarder.forward(tool("GET", "http://localhost:" + port + "/whoami-shared"), null,
                new OutboundIdentity(OutboundIdentityMode.SHARED_SERVICE_ACCOUNT, "emp-042", null));

        assertThat(result.success()).isTrue();
        assertThat(received.get()).isNull();
    }

    @Test
    void onBehalfOfUserHeaderOmittedWhenNoIdentity() {
        AtomicReference<String> received = new AtomicReference<>();
        server.createContext("/whoami-guest", exchange -> {
            received.set(exchange.getRequestHeaders().getFirst(GenericHttpForwarder.ON_BEHALF_OF_HEADER));
            byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });

        var result = forwarder.forward(tool("GET", "http://localhost:" + port + "/whoami-guest"), null, delegation(null));

        assertThat(result.success()).isTrue();
        assertThat(received.get()).isNull();
    }

    @Test
    void mismatchedIdentityModeFailsClosedWithoutSendingRequest() {
        stubSource("booking", "shared-service-account", "X-On-Behalf-Of-User",
                "none", Map.of(), Map.of());
        AtomicInteger hits = new AtomicInteger();
        server.createContext("/never-mismatch", exchange -> {
            hits.incrementAndGet();
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });

        var result = forwarder.forward(tool("GET", "http://localhost:" + port + "/never-mismatch"),
                null, delegation("emp-1"));

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("身份").contains("不一致").contains("联系管理员");
        assertThat(hits.get()).isZero();
    }

    @Test
    void bodyWrapperUnwrappedWhenSchemaDeclaresBodyProperty() throws Exception {
        ToolDefinition wrapped = tool("POST", "http://localhost:" + port + "/echo");
        wrapped.setInputSchema("{\"type\":\"object\",\"properties\":{\"body\":{"
                + "\"type\":\"object\",\"properties\":{\"roomId\":{\"type\":\"integer\"}}}}}");

        var result = forwarder.forward(wrapped,
                args("{\"body\":{\"roomId\":2,\"title\":\"周会\"}}"), delegation(null));

        assertThat(result.success()).isTrue();
        assertThat(lastBody.get()).contains("\"roomId\":2").contains("周会");
        assertThat(lastBody.get()).doesNotContain("\"body\"");
    }
}
