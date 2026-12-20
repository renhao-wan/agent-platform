package io.github.renhaowan.platform.gateway.forward.auth;

import java.util.Locale;

/**
 * 出站调用业务系统时的鉴权策略扩展点。
 * <p>
 * 策略按来源连接凭证的策略类型选择，只负责根据一次出站请求生成鉴权材料（请求头或查询参数），
 * 不发送业务请求，也不理解业务语义。平台只按来源配置选策略，不写"哪个系统用什么凭证"。
 * <p>
 * 动态令牌策略可额外声明 {@link #supportsRefresh()} 并实现 {@link #refresh(AuthContext, AuthResult)}：
 * 转发器在收到 401 时调用刷新（按来源单飞）、重新应用鉴权材料并重发同一请求一次；
 * 刷新逻辑不放在 {@link #apply(AuthContext)} 里，因为 apply 拿不到响应，也无法区分 401 与 403。
 * <p>
 * 当前实现 {@link NoneAuthStrategy}（显式匿名）、{@link StaticHeaderAuthStrategy}（静态单一 header）
 * 与 {@link FormLoginTokenAuthStrategy}（表单登录换令牌，内存缓存 + 单飞刷新）。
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
}
