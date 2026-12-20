package io.github.renhaowan.platform.feishu;

/** 飞书 Open API 调用失败（响应非 0 或缺少字段）。 */
public class FeishuApiException extends RuntimeException {

    public FeishuApiException(String message) {
        super(message);
    }

    public FeishuApiException(String message, Throwable cause) {
        super(message, cause);
    }
}
