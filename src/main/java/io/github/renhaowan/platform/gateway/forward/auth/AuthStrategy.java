package io.github.renhaowan.platform.gateway.forward.auth;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 出站调用业务系统时的鉴权策略扩展点。
 * <p>
 * 策略按来源连接凭证的策略类型选择，负责根据一次出站请求生成鉴权材料（请求头或查询参数），
 * 并负责自身凭证配置的校验与归一，不发送业务请求，也不理解业务语义。
 * 平台只按来源配置选策略，不写"哪个系统用什么凭证"，也不在来源服务里识别具体策略字段。
 * <p>
 * 动态令牌策略可额外声明 {@link #supportsRefresh()} 并实现 {@link #refresh(AuthContext, AuthResult)}：
 * 转发器在收到 401 时调用刷新（按来源单飞）、重新应用鉴权材料并重发同一请求一次；
 * 刷新逻辑不放在 {@link #apply(AuthContext)} 里，因为 apply 拿不到响应，也无法区分 401 与 403。
 * <p>
 * 当前实现 {@link NoneAuthStrategy}（显式匿名）、{@link StaticHeaderAuthStrategy}（静态单一 header）、
 * {@link FormLoginTokenAuthStrategy}（表单登录换令牌，内存缓存 + 单飞刷新）与
 * {@link PerUserTokenAuthStrategy}（每用户令牌）。
 */
public interface AuthStrategy {

    /** 历史配置未显式声明策略类型时的默认值：静态服务凭证头。 */
    String DEFAULT_TYPE = "static-header";

    /** 策略类型标识，对应来源连接凭证的策略类型。 */
    String type();

    /** 返回本次请求要附加的鉴权材料；失败时返回 {@link AuthResult#failure(String)}，不向循环抛异常。 */
    AuthResult apply(AuthContext context);

    /** 该策略是否支持在收到 401 后强制刷新鉴权材料并重试一次。 */
    default boolean supportsRefresh() {
        return false;
    }

    /**
     * 收到 401 后强制刷新并返回新的鉴权材料（由转发器编排，按来源单飞）。
     *
     * @param previousAuth 本次请求实际使用的鉴权材料，用于并发 401 时合并刷新
     */
    default AuthResult refresh(AuthContext context, AuthResult previousAuth) {
        return AuthResult.failure("鉴权策略不支持刷新");
    }

    /** 统一类型格式：去空白、转小写；空值回落默认策略。 */
    static String normalizeType(String type) {
        return type == null || type.isBlank() ? DEFAULT_TYPE : type.trim().toLowerCase(Locale.ROOT);
    }

    /**
     * 是否允许作为来源连接凭证/契约拉取凭证配置。每用户令牌由用户绑定提供，不在此配置。
     */
    default boolean supportsSourceCredential() {
        return true;
    }

    /**
     * 校验并归一化公开配置。配置错误抛 {@link IllegalArgumentException}，消息带 label 前缀。
     */
    default Map<String, String> normalizePublicConfig(Map<String, String> input, String label) {
        return input == null ? Map.of() : new LinkedHashMap<>(input);
    }

    /**
     * 校验并归一化敏感配置；{@code input} 为 null 表示调用方没有提供敏感值，按策略要求决定是否拒绝。
     */
    default Map<String, String> normalizeSecretConfig(Map<String, String> input, String label) {
        return input == null ? Map.of() : new LinkedHashMap<>(input);
    }

    /**
     * 统一校验公开配置与敏感配置：编辑时同策略留空可沿用旧密文，否则交给策略判断是否缺失必需敏感值。
     */
    default NormalizedConfig normalizeCredentialConfig(Map<String, String> publicInput,
                                                       Map<String, String> secretInput,
                                                       boolean canKeepSecret, String label) {
        Map<String, String> normalizedPublic = normalizePublicConfig(publicInput, label);
        if (secretInput == null && canKeepSecret) {
            return new NormalizedConfig(normalizedPublic, null);
        }
        return new NormalizedConfig(normalizedPublic, normalizeSecretConfig(secretInput, label));
    }

    /** 策略校验/归一后的凭证配置；secretConfig 为 null 表示保存时沿用旧密文。 */
    record NormalizedConfig(Map<String, String> publicConfig, Map<String, String> secretConfig) {
    }
}
