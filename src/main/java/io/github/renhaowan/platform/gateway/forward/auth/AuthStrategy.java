package io.github.renhaowan.platform.gateway.forward.auth;

import java.util.Locale;

/**
 * 出站调用业务系统时的鉴权策略扩展点。
 * <p>
 * 策略按来源配置的类型选择，只负责根据一次出站请求生成鉴权材料（请求头或查询参数），
 * 不发送 HTTP 请求，也不理解业务语义。平台只按来源配置选策略，不写"哪个系统用什么凭证"。
 * <p>
 * 当前仅实现 {@link StaticHeaderAuthStrategy}（静态单一 header）；OAuth2、Basic、签名、
 * query 参数凭证、用户级 token 等具体策略在确认真实后台后再按需实现。
 */
public interface AuthStrategy {

    /** 未配置来源鉴权类型时的默认策略：沿用历史静态服务凭证头行为。 */
    String DEFAULT_TYPE = "static-header";

    /** 策略类型标识，对应来源配置的鉴权类型。 */
    String type();

    /** 返回本次请求要附加的鉴权材料；失败时返回 {@link AuthResult#failure(String)}，不向循环抛异常。 */
    AuthResult apply(AuthContext context);

    /** 统一类型格式：去空白、转小写；空值回落默认策略。 */
    static String normalizeType(String type) {
        return type == null || type.isBlank() ? DEFAULT_TYPE : type.trim().toLowerCase(Locale.ROOT);
    }
}
