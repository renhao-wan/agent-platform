package io.github.renhaowan.platform.common.credential;

/** 凭证加密的 AAD 拼装：绑定用途与归属，防止密文被跨来源/跨用途搬用。 */
public final class CredentialAad {

    private CredentialAad() {
    }

    public static String sourceCredential(String sourceKey, String purpose) {
        return "source-credential:" + sourceKey + ":" + purpose;
    }

    public static String aiModel(String capability) {
        return "ai-model:" + capability;
    }

    public static String userToken(String sourceKey, Long userId) {
        return "user-token:" + sourceKey + ":" + userId;
    }

    public static String userRefreshToken(String sourceKey, Long userId) {
        return "user-refresh-token:" + sourceKey + ":" + userId;
    }
}
