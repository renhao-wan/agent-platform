package io.github.renhaowan.platform.agent.auth;

import java.util.Optional;

/**
 * 调用方认证策略扩展点：声明一种认证方式的展示名、能力与凭证行为。
 * <p>
 * 调用方统一记录在同一模型中，认证方式差异由策略承担，业务服务与前端不再按认证类型字符串写分支。
 */
public interface CallerAuthStrategy {

    /** 认证方式标识，与 api_client.auth_type 一致。 */
    String authType();

    /** 管理端展示名称。 */
    String label();

    /** 该认证方式是否使用调用方密钥进行凭证校验。 */
    boolean secretCredential();

    /** 平台内置、由种子维护的认证方式：对应调用方不可删除；启停与其他调用方一致。 */
    boolean platformManaged();

    /** 校验调用方提供的凭证；不使用调用方密钥的认证方式返回 false。 */
    default boolean verifyCredential(String storedHash, String providedSecret) {
        return false;
    }

    /** 新建调用方时签发认证材料；无密钥认证方式返回 empty。 */
    default Optional<IssuedSecret> issueSecret() {
        return Optional.empty();
    }

    /** 签发结果：明文只返回给管理员一次，摘要落库。 */
    record IssuedSecret(String plaintext, String hash) {
    }
}
