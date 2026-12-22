package io.github.renhaowan.platform.gateway.usertoken;

/** 绑定个人令牌时校验失败；message 只含面向用户的通用说明，不含内部地址或响应体。 */
public class UserTokenVerificationException extends RuntimeException {

    /** 失败原因分类：调用方按类型分支，不读 message 文案。 */
    public enum Kind {
        /** 来源/校验配置不完整，需要管理员处理。 */
        CONFIG_INCOMPLETE,
        /** 用户令牌本身无效或过期。 */
        TOKEN_INVALID,
        /** 校验/授权上游不可用或响应不符合预期。 */
        UPSTREAM,
        /** 未分类。 */
        OTHER
    }

    private final Kind kind;

    public UserTokenVerificationException(String message, Kind kind) {
        super(message);
        this.kind = kind == null ? Kind.OTHER : kind;
    }

    public Kind kind() {
        return kind;
    }
}
