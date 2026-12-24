package io.github.renhaowan.platform.agent.auth;

import java.util.List;
import java.util.Optional;

/**
 * 入站身份提供方扩展点：验证调用方提交的身份凭证，返回已验签的外部用户号。
 * <p>
 * 本轮实现 {@code platform}（平台账号密码校验）与 {@code feishu}（OAuth 授权 code 向飞书换取
 * open_id）；未来接入 OIDC 只需新增实现。验证失败返回 empty，由交换服务统一翻译成 401。
 */
public interface IdentityProvider {

    /** provider 标识（小写，如 platform / feishu），与 user_identity.provider 一致。 */
    String provider();

    /** 管理端展示名称，默认使用标识；提供方可覆盖为业务名称。 */
    default String displayName() {
        return provider();
    }

    /** 是否允许在入站身份绑定页手工绑定/解绑；本地身份随平台账号创建，默认不允许手工维护。 */
    default boolean supportsManualBinding() {
        return true;
    }

    /** 不允许手工绑定/解绑时的业务提示，由提供方声明原因。 */
    default String manualBindingDisabledReason() {
        return "该身份提供方不支持手工绑定或解绑";
    }

    /** 管理端填写该提供方用户标识时的输入提示。 */
    default String externalIdHint() {
        return "填写该身份提供方下的用户标识";
    }

    /** 平台账号创建时，该提供方需要自动生成的用户标识；默认不自动生成。 */
    default List<String> identitiesForNewPlatformUser(String username) {
        return List.of();
    }

    /** 该提供方的外部标识是否随平台账号自动创建（如平台账号提供方为用户名）；管理端据此渲染标识列。 */
    default boolean autoProvisionedIdentity() {
        return false;
    }

    /** 是否支持解析该提供方用户的可读名称（用于展示名快照与页面「刷新资料」）。 */
    default boolean supportsDisplayNameLookup() {
        return false;
    }

    /** 解析外部用户的可读名称；不支持、未授权或上游失败一律返回 empty（不阻塞绑定）。 */
    default Optional<String> resolveDisplayName(String externalUserId) {
        return Optional.empty();
    }

    /** 验证凭证并返回可信的外部用户号；凭证无效、配置缺失或上游失败一律返回 empty。 */
    Optional<String> verify(IdentityCredentials credentials);
}
