package io.github.renhaowan.platform.gateway.credential;

/** 连接凭证不可用（解密失败、配置损坏等）；消息不含密文、密钥或原始异常细节。 */
public class CredentialUnavailableException extends RuntimeException {

    public CredentialUnavailableException(String message) {
        super(message);
    }
}
