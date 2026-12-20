package io.github.renhaowan.platform.common.credential;

/** 凭证加解密失败；消息不携带密钥、密文或原始异常细节，调用方据此 fail-closed。 */
public class CredentialEncryptionException extends RuntimeException {

    public CredentialEncryptionException(String message) {
        super(message);
    }
}
