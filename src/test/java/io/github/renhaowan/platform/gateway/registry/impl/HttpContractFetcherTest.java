package io.github.renhaowan.platform.gateway.registry.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import io.github.renhaowan.platform.gateway.forward.ForwardProperties;
import io.github.renhaowan.platform.gateway.forward.auth.AuthContext;
import io.github.renhaowan.platform.gateway.forward.auth.AuthResult;
import io.github.renhaowan.platform.gateway.forward.auth.AuthStrategy;
import io.github.renhaowan.platform.gateway.forward.auth.AuthStrategyRegistry;
import io.github.renhaowan.platform.gateway.forward.auth.DynamicTokenCache;
import io.github.renhaowan.platform.gateway.forward.auth.FormLoginTokenAuthStrategy;
import io.github.renhaowan.platform.gateway.forward.auth.NoneAuthStrategy;
import io.github.renhaowan.platform.gateway.forward.auth.StaticHeaderAuthStrategy;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class HttpContractFetcherTest {

    private HttpServer server;
    private int port;
    private final AtomicReference<String> lastHeader = new AtomicReference<>();
    private final AtomicReference<String> lastQuery = new AtomicReference<>();
    private final AtomicInteger hits = new AtomicInteger();

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress(0), 0);
        port = server.getAddress().getPort();
        server.createContext("/openapi.json", exchange -> {
            hits.incrementAndGet();
            lastHeader.set(exchange.getRequestHeaders().getFirst("X-Fetch-Key"));
            lastQuery.set(exchange.getRequestURI().getRawQuery());
            byte[] body = "{\"openapi\":\"3.0.0\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.createContext("/missing", exchange -> {
            exchange.sendResponseHeaders(404, -1);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private HttpContractFetcher fetcher() {
        ForwardProperties properties = new ForwardProperties();
        properties.setConnectTimeoutMs(2000);
        properties.setReadTimeoutMs(2000);
        return new HttpContractFetcher(properties,
                new AuthStrategyRegistry(List.of(new StaticHeaderAuthStrategy(), new NoneAuthStrategy())));
    }

    @Test
    void fetchWithAuthContextSendsStrategyHeaders() {
        AuthContext context = new AuthContext("booking", "static-header", "GET",
                "http://localhost:" + port + "/openapi.json", null,
                Map.of("headerName", "X-Fetch-Key"), Map.of("headerValue", "fetch-secret"));

        String body = fetcher().fetch("http://localhost:" + port + "/openapi.json", context);

        assertThat(body).contains("\"openapi\":\"3.0.0\"");
        assertThat(lastHeader.get()).isEqualTo("fetch-secret");
    }

    @Test
    void anonymousFetchUsesNoneStrategyWithoutAuthHeader() {
        String body = fetcher().fetch("http://localhost:" + port + "/openapi.json");

        assertThat(body).contains("\"openapi\"");
        assertThat(lastHeader.get()).isNull();
    }

    @Test
    void authFailureFailsBeforeSendingRequest() {
        AuthContext context = new AuthContext("booking", "not-registered", "GET",
                "http://localhost:" + port + "/openapi.json", null, Map.of(), Map.of());

        assertThatThrownBy(() -> fetcher().fetch("http://localhost:" + port + "/openapi.json", context))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("鉴权失败");
        assertThat(hits.get()).isZero();
    }

    @Test
    void queryParametersFromStrategyAreAppended() {
        AuthStrategy queryAuth = new AuthStrategy() {
            @Override
            public String type() {
                return "query-token";
            }

            @Override
            public AuthResult apply(AuthContext context) {
                return AuthResult.ok(Map.of(), Map.of("token", "abc"));
            }
        };
        ForwardProperties properties = new ForwardProperties();
        HttpContractFetcher customFetcher = new HttpContractFetcher(properties,
                new AuthStrategyRegistry(List.of(new StaticHeaderAuthStrategy(), queryAuth)));
        AuthContext context = new AuthContext("booking", "query-token", "GET",
                "http://localhost:" + port + "/openapi.json", null, Map.of(), Map.of());

        customFetcher.fetch("http://localhost:" + port + "/openapi.json", context);

        assertThat(lastQuery.get()).contains("token=abc");
    }

    @Test
    void non2xxResponseThrows() {
        assertThatThrownBy(() -> fetcher().fetch("http://localhost:" + port + "/missing"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("404");
    }

    @Test
    void formLoginTokenStrategyWorksForContractFetchThroughSameStrategyChain() {
        server.createContext("/login", exchange -> {
            byte[] body = "{\"data\":{\"accessToken\":\"contract-token\"}}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        AtomicReference<String> receivedAuth = new AtomicReference<>();
        server.createContext("/openapi-auth", exchange -> {
            receivedAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] body = "{\"openapi\":\"3.0.0\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        ForwardProperties properties = new ForwardProperties();
        FormLoginTokenAuthStrategy loginStrategy =
                new FormLoginTokenAuthStrategy(properties, new DynamicTokenCache());
        HttpContractFetcher loginFetcher = new HttpContractFetcher(properties,
                new AuthStrategyRegistry(List.of(loginStrategy)));
        AuthContext authContext = new AuthContext("booking", "contract-fetch",
                FormLoginTokenAuthStrategy.TYPE, "GET", "http://localhost:" + port + "/openapi-auth", null,
                Map.of(FormLoginTokenAuthStrategy.CONFIG_LOGIN_URL, "http://localhost:" + port + "/login",
                        FormLoginTokenAuthStrategy.CONFIG_USERNAME, "svc",
                        FormLoginTokenAuthStrategy.CONFIG_TOKEN_JSON_PATH, "data.accessToken"),
                Map.of("password", "pw"));

        String body = loginFetcher.fetch("http://localhost:" + port + "/openapi-auth", authContext);

        assertThat(body).contains("\"openapi\"");
        assertThat(receivedAuth.get()).isEqualTo("Bearer contract-token");
    }
}
