package io.github.renhaowan.platform.gateway.registry;

import io.github.renhaowan.platform.gateway.forward.auth.AuthContext;

/** 拉取 OpenAPI 契约正文；抽成接口是为了让对账逻辑不依赖 HTTP，可直接用固定 JSON 测试。 */
public interface ContractFetcher {

    String fetch(String url);

    /**
     * 按契约拉取认证配置拉取契约；默认实现忽略认证上下文（供测试替身使用），
     * HTTP 实现会按策略附加认证头/查询参数。
     */
    default String fetch(String url, AuthContext authContext) {
        return fetch(url);
    }
}
