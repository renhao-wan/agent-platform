package io.github.renhaowan.platform.agent.auth;

import java.util.Optional;

/**
 * 入站身份提供方扩展点：验证调用方提交的身份凭证，返回已验签的外部用户号。
 * <p>
 * 本轮实现 {@code local}（平台账号密码校验）与 {@code feishu}（OAuth 授权 code 向飞书换取
 * open_id）；未来接入 OIDC 只需新增实现。验证失败返回 empty，由交换服务统一翻译成 401。
 */
public interface IdentityProvider {

    /** provider 标识（小写，如 local / feishu），与 user_identity.provider 一致。 */
    String provider();

    /** 验证凭证并返回可信的外部用户号；凭证无效、配置缺失或上游失败一律返回 empty。 */
    Optional<String> verify(ExchangeRequest request);
}
