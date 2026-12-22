package io.github.renhaowan.platform.gateway.forward.identity;

/**
 * 一次工具调用解析后的出站身份：
 * <ul>
 *   <li>代表用户头模式：{@code onBehalfOfUserId} 是业务系统用户号（来自 user_mapping）；</li>
 *   <li>共享服务账号：不携带代表用户头；</li>
 *   <li>每用户令牌：使用 {@code platformUserId} 解析该用户的个人令牌，不携带代表用户头。</li>
 * </ul>
 */
public record OutboundIdentity(OutboundIdentityMode mode, String onBehalfOfUserId, Long platformUserId) {

    public OutboundIdentity {
        onBehalfOfUserId = onBehalfOfUserId == null || onBehalfOfUserId.isBlank()
                ? null : onBehalfOfUserId;
    }

    public static OutboundIdentity delegation(String externalUserId, Long platformUserId) {
        return new OutboundIdentity(OutboundIdentityMode.DELEGATION_HEADER, externalUserId, platformUserId);
    }

    public static OutboundIdentity sharedServiceAccount(Long platformUserId) {
        return new OutboundIdentity(OutboundIdentityMode.SHARED_SERVICE_ACCOUNT, null, platformUserId);
    }

    public static OutboundIdentity perUserToken(Long platformUserId) {
        return new OutboundIdentity(OutboundIdentityMode.PER_USER_TOKEN, null, platformUserId);
    }

    /** 仅代表用户头模式且确有业务系统用户号时才携带该头。 */
    public boolean sendsOnBehalfHeader() {
        return mode.sendsOnBehalfHeader() && onBehalfOfUserId != null;
    }
}
