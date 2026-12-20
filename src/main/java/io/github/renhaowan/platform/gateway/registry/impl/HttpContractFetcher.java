package io.github.renhaowan.platform.gateway.registry.impl;

import io.github.renhaowan.platform.gateway.forward.ForwardProperties;
import io.github.renhaowan.platform.gateway.forward.auth.AuthContext;
import io.github.renhaowan.platform.gateway.forward.auth.AuthResult;
import io.github.renhaowan.platform.gateway.forward.auth.AuthStrategyRegistry;
import io.github.renhaowan.platform.gateway.registry.ContractFetcher;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;

/** 用与工具转发一致的超时设置拉取契约；非 2xx 或鉴权失败直接失败，交给上层记 FAILED 并保留旧数据。 */
@Component
public class HttpContractFetcher implements ContractFetcher {

    private final RestClient restClient;
    private final AuthStrategyRegistry authStrategyRegistry;

    public HttpContractFetcher(ForwardProperties forwardProperties,
                               AuthStrategyRegistry authStrategyRegistry) {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(forwardProperties.getConnectTimeoutMs()))
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(Duration.ofMillis(forwardProperties.getReadTimeoutMs()));
        this.restClient = RestClient.builder().requestFactory(factory).build();
        this.authStrategyRegistry = authStrategyRegistry;
    }

    @Override
    public String fetch(String url) {
        return fetch(url, new AuthContext(null, "none", "GET", url, null, Map.of(), Map.of()));
    }

    @Override
    public String fetch(String url, AuthContext authContext) {
        AuthResult auth = authStrategyRegistry.authenticate(authContext);
        if (!auth.success()) {
            throw new IllegalStateException("鉴权失败：" + auth.error());
        }
        String target = url;
        if (!auth.queryParams().isEmpty()) {
            UriComponentsBuilder builder = UriComponentsBuilder.fromUriString(url);
            auth.queryParams().forEach(builder::queryParam);
            target = builder.encode().build().toUriString();
        }
        RestClient.RequestHeadersSpec<?> spec = restClient.get().uri(URI.create(target))
                .accept(MediaType.APPLICATION_JSON);
        for (Map.Entry<String, String> header : auth.headers().entrySet()) {
            spec = spec.header(header.getKey(), header.getValue() == null ? "" : header.getValue());
        }
        return spec.exchange((request, response) -> {
            if (!response.getStatusCode().is2xxSuccessful()) {
                throw new IllegalStateException("契约地址返回 " + response.getStatusCode().value());
            }
            return new String(response.getBody().readAllBytes(), StandardCharsets.UTF_8);
        });
    }
}
