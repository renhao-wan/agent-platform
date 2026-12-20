package io.github.renhaowan.platform.gateway.credential;

/** 来源凭证或连接配置发生变更；后续内存令牌缓存据此失效。 */
public record SourceCredentialChangedEvent(String sourceKey, String purpose, long version) {
}
