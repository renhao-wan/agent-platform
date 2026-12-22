package io.github.renhaowan.platform.gateway.forward.identity;

import io.github.renhaowan.platform.gateway.credential.SourceConnectionService;
import java.util.Locale;
import java.util.Optional;

/**
 * 来源的出站用户身份模式及其能力声明。
 * <p>
 * 模式决定是否需要业务系统用户映射、是否使用个人令牌、是否携带代表用户头；
 * 调用点按能力方法判断，不再散落比较字符串常量。
 */
public enum OutboundIdentityMode {

    DELEGATION_HEADER(SourceConnectionService.IDENTITY_DELEGATION_HEADER, true, false, false),
    SHARED_SERVICE_ACCOUNT(SourceConnectionService.IDENTITY_SHARED_SERVICE_ACCOUNT, false, false, false),
    PER_USER_TOKEN(SourceConnectionService.IDENTITY_PER_USER_TOKEN, false, true, true);

    private final String value;
    private final boolean mappingEligible;
    private final boolean userTokenEligible;
    private final boolean usesUserToken;

    OutboundIdentityMode(String value, boolean mappingEligible, boolean userTokenEligible,
                         boolean usesUserToken) {
        this.value = value;
        this.mappingEligible = mappingEligible;
        this.userTokenEligible = userTokenEligible;
        this.usesUserToken = usesUserToken;
    }

    public String value() {
        return value;
    }

    /** 是否允许配置平台用户到业务系统用户号的映射。 */
    public boolean mappingEligible() {
        return mappingEligible;
    }

    /** 是否允许绑定个人令牌。 */
    public boolean userTokenEligible() {
        return userTokenEligible;
    }

    /** 是否使用每用户令牌替代来源连接凭证。 */
    public boolean usesUserToken() {
        return usesUserToken;
    }

    /** 是否使用来源连接凭证。 */
    public boolean usesSourceCredential() {
        return !usesUserToken;
    }

    /** 是否按来源配置的代表用户头携带最终用户标识。 */
    public boolean sendsOnBehalfHeader() {
        return this == DELEGATION_HEADER;
    }

    public static Optional<OutboundIdentityMode> from(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        for (OutboundIdentityMode mode : values()) {
            if (mode.value.equals(normalized)) {
                return Optional.of(mode);
            }
        }
        return Optional.empty();
    }
}
