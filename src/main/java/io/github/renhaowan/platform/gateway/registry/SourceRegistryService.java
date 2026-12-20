package io.github.renhaowan.platform.gateway.registry;

import io.github.renhaowan.platform.gateway.registry.entity.ToolSource;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 契约来源注册表。
 * <p>
 * 来源可由配置文件种子创建，也可由管理员在运行时新增/编辑/下线。配置文件只负责首次种子
 * （以及未被子接管时的刷新），一旦管理员编辑过某来源，它就归管理端所有，配置不再覆盖。
 * <p>
 * 来源连接配置（身份模式、代表用户头名、契约拉取认证方式）与连接凭证（加密存储）随来源维护；
 * 接口事实永远由拉到的契约推导。工具的启用、权限要求与人工确认属于管理员治理策略，在工具目录维护。
 */
public interface SourceRegistryService {

    /** 连接凭证的配置命令：策略类型 + 公开配置 + 敏感配置（敏感配置为 null 表示保留旧值）。 */
    record CredentialCommand(String strategyType, Map<String, String> publicConfig,
                             Map<String, String> secretConfig) {
    }

    /**
     * 每用户令牌来源的可选 OAuth2 授权码客户端配置。全部字段为空表示关闭并删除已有 OAuth 配置；
     * clientSecret 为 null/空字符串时，编辑场景下若已有配置则保留旧密文。
     */
    record OAuthClientCommand(String authorizeUrl, String tokenUrl, String clientId,
                              String clientSecret, String scope) {
    }

    /**
     * 新建/编辑来源的参数。
     * <p>
     * 新建时必须显式声明 {@code identityMode}；非每用户令牌模式必须提供 {@code invokeCredential}。
     * 编辑时对应字段为 null 表示保持原值。{@code contractFetchCredential} 仅在契约拉取认证为
     * dedicated 时使用。每用户令牌模式使用 {@code userToken*} 四个配置（注入头名、前缀、校验地址、
     * 用户名 JSON 位置）与可选的 {@code oauthClient}，不使用来源级连接凭证。
     */
    record SourceCommand(String sourceKey, String contractUrl, String baseUrl, Boolean enabled,
                         String identityMode, String onBehalfHeaderName, String contractFetchMode,
                         CredentialCommand invokeCredential, CredentialCommand contractFetchCredential,
                         String userTokenHeaderName, String userTokenPrefix,
                         String userTokenVerifyUrl, String userTokenUsernameJsonPath,
                         OAuthClientCommand oauthClient) {

        public SourceCommand(String sourceKey, String contractUrl, String baseUrl, Boolean enabled,
                             String identityMode, String onBehalfHeaderName, String contractFetchMode,
                             CredentialCommand invokeCredential, CredentialCommand contractFetchCredential,
                             String userTokenHeaderName, String userTokenPrefix,
                             String userTokenVerifyUrl, String userTokenUsernameJsonPath) {
            this(sourceKey, contractUrl, baseUrl, enabled, identityMode, onBehalfHeaderName, contractFetchMode,
                    invokeCredential, contractFetchCredential, userTokenHeaderName, userTokenPrefix,
                    userTokenVerifyUrl, userTokenUsernameJsonPath, null);
        }

        /** 兼容既有调用方的构造：不携带每用户令牌配置。 */
        public SourceCommand(String sourceKey, String contractUrl, String baseUrl, Boolean enabled,
                             String identityMode, String onBehalfHeaderName, String contractFetchMode,
                             CredentialCommand invokeCredential, CredentialCommand contractFetchCredential) {
            this(sourceKey, contractUrl, baseUrl, enabled, identityMode, onBehalfHeaderName, contractFetchMode,
                    invokeCredential, contractFetchCredential, null, null, null, null, null);
        }
    }

    /**
     * 以配置为种子对来源表收敛：配置新增则插入、配置变化则刷新（仅 CONFIG 来源）、
     * 配置移除则软下线（仅 CONFIG 来源）。id 缺失或重复视为配置错误，直接抛异常阻止启动。
     */
    void seedFromConfig();

    /** 全部来源（含已下线），供管理端查看。 */
    List<ToolSource> listAll();

    /** 参与对账的来源：enabled=1 且未 RETIRED。 */
    List<ToolSource> listActive();

    Optional<ToolSource> find(String sourceKey);

    /** 管理端新建来源；同键已存在时抛 {@link SourceConflictException}。 */
    ToolSource create(SourceCommand command);

    /** 管理端编辑来源；不存在返回 empty。编辑会把来源提升为 ADMIN，之后配置不再覆盖。 */
    Optional<ToolSource> update(String sourceKey, SourceCommand command);

    /** 管理端下线来源：状态置 RETIRED，名下工具立即软下线。配置管理的来源拒绝下线。 */
    boolean retire(String sourceKey);
}
