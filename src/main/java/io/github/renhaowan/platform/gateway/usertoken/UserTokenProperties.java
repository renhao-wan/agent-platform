package io.github.renhaowan.platform.gateway.usertoken;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** 每用户令牌配置（决策 16 第三阶段）。 */
@Data
@ConfigurationProperties(prefix = "platform.user-token")
public class UserTokenProperties {

    /** 一次性绑定链接的页面根地址（如 https://platform.example.com），末尾不带斜杠。 */
    private String bindPageBaseUrl = "http://localhost";
    /** 绑定码有效期（秒）。 */
    private long bindCodeTtlSeconds = 600;
}
