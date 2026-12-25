package io.github.renhaowan.platform.gateway.registry;

import io.github.renhaowan.platform.gateway.registry.entity.ToolSource;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 契约来源注册表。来源由管理员在管理后台登记、编辑、下线与彻底删除。
 * <p>来源连接配置（身份模式、代表用户头名、契约拉取认证方式）与连接凭证（加密存储）随来源维护；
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
    }

    /** 全部来源（含已下线），供管理端查看。 */
    List<ToolSource> listAll();

    /** 参与对账的来源：enabled=1 且未 RETIRED。 */
    List<ToolSource> listActive();

    Optional<ToolSource> find(String sourceKey);

    /** 管理端新建来源；同键已存在时抛 {@link SourceConflictException}。 */
    ToolSource create(SourceCommand command);

    /** 管理端编辑来源；不存在返回 empty。 */
    Optional<ToolSource> update(String sourceKey, SourceCommand command);

    /** 管理端下线来源：状态置 RETIRED，名下工具立即软下线。 */
    boolean retire(String sourceKey);

    /**
     * 彻底删除已下线的来源及其工具、连接配置、凭证、业务映射与个人令牌。
     * 不存在返回 false；尚未下线的来源抛 {@link SourceConflictException}。
     */
    boolean purge(String sourceKey);
}
