package io.github.renhaowan.platform.gateway.usertoken;

/** 绑定个人令牌时校验失败；message 只含面向用户的通用说明，不含内部地址或响应体。 */
public class UserTokenVerificationException extends RuntimeException {

    public UserTokenVerificationException(String message) {
        super(message);
    }
}
