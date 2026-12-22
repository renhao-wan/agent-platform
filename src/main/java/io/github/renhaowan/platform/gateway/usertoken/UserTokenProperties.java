package io.github.renhaowan.platform.gateway.usertoken;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** 每用户令牌配置（决策 16 第三阶段）。 */
@Data
@ConfigurationProperties(prefix = "platform.user-token")
public class UserTokenProperties {

    /** 一次性绑定链接与 OAuth 回调的页面根地址（如 https://platform.example.com），末尾不带斜杠。
     * 必须由 PLATFORM_PUBLIC_BASE_URL 配置；留空时在生成链接/回调地址时显式失败，不静默使用 localhost。 */
    private String bindPageBaseUrl = "";
    /** 绑定码有效期（秒）。 */
    private long bindCodeTtlSeconds = 600;
}
