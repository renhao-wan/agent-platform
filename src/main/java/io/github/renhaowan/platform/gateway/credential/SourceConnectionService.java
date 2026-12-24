package io.github.renhaowan.platform.gateway.credential;

import io.github.renhaowan.platform.gateway.credential.entity.SourceConnection;
import java.util.Map;
import java.util.Optional;

/**
 * 来源连接配置与凭证的统一读写入口。
 * <p>凭证只入不出：管理端只能拿策略类型、公开配置与「是否已配置敏感值」；
 * 只有转发/契约抓取路径能通过 resolveCredential 拿到解密后的敏感配置。
 */
public interface SourceConnectionService {

    String IDENTITY_DELEGATION_HEADER = "delegation-header";
    String IDENTITY_SHARED_SERVICE_ACCOUNT = "shared-service-account";
    String IDENTITY_PER_USER_TOKEN = "per-user-token";

    String FETCH_NONE = "none";
    String FETCH_REUSE = "reuse";
    String FETCH_DEDICATED = "dedicated";

    String PURPOSE_INVOKE = "invoke";
    String PURPOSE_CONTRACT_FETCH = "contract-fetch";
    /** 每用户令牌来源的可选 OAuth 客户端配置（公开配置 + 加密的 clientSecret）。 */
    String PURPOSE_OAUTH_CLIENT = "oauth-client";

    String DEFAULT_ON_BEHALF_HEADER = "X-On-Behalf-Of-User";
    String DEFAULT_USER_TOKEN_HEADER = "Authorization";
    String DEFAULT_USER_TOKEN_PREFIX = "Bearer ";

    Optional<SourceConnection> findConnection(String sourceKey);

    void saveConnection(SourceConnection connection);

    /**
     * 创建或更新凭证。{@code secretConfig} 为 null 表示保留旧密文（新行视为空）；
     * 传入空 Map 表示清空敏感配置。每次更新递增凭证版本并发布变更事件。
     */
    void saveCredential(String sourceKey, String purpose, String strategyType,
                        Map<String, String> publicConfig, Map<String, String> secretConfig);

    void deleteCredential(String sourceKey, String purpose);

    /**
     * 清空来源的全部连接配置与凭证（来源彻底删除时使用），并发布动态令牌失效事件。
     */
    void purgeForSource(String sourceKey);

    Optional<CredentialSummary> credentialSummary(String sourceKey, String purpose);

    /**
     * 读取管理端/绑定页展示用的凭证状态：缺失、正常、损坏/无法解密分开返回，
     * 不把配置损坏伪装成未配置。只读取公开配置与密文可解密性，不返回敏感值。
     */
    CredentialInspection inspectCredential(String sourceKey, String purpose);

    /**
     * 取得解密后的凭证供调用使用；不存在返回 empty，解密/解析失败抛
     * {@link CredentialUnavailableException}（fail-closed）。
     */
    Optional<ResolvedCredential> resolveCredential(String sourceKey, String purpose);

    record CredentialSummary(String strategyType, Map<String, String> publicConfig,
                             boolean secretConfigured) {
    }

    record CredentialInspection(State state, CredentialSummary summary) {

        public enum State {
            MISSING, OK, CORRUPTED
        }

        public static CredentialInspection missing() {
            return new CredentialInspection(State.MISSING, null);
        }

        public static CredentialInspection ok(CredentialSummary summary) {
            return new CredentialInspection(State.OK, summary);
        }

        public static CredentialInspection corrupted() {
            return new CredentialInspection(State.CORRUPTED, null);
        }
    }

    record ResolvedCredential(String strategyType, Map<String, String> publicConfig,
                              Map<String, String> secretConfig) {
    }
}
