package io.github.renhaowan.platform.feishu;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;

/**
 * 配置了飞书凭证时门面组件随主应用装配；长连接关闭，不访问真实飞书网络。
 */
@SpringBootTest(properties = {
        "spring.sql.init.mode=never",
        "platform.gateway.sync-on-startup=false",
        "platform.gateway.seed-on-startup=false",
        "platform.rbac.seed-on-startup=false",
        "platform.feishu.app-id=cli_context_test",
        "platform.feishu.app-secret=secret_context_test",
        "platform.feishu.long-connection-enabled=false"
})
class FeishuContextTest {

    @Autowired
    private ApplicationContext context;

    @Test
    void feishuBeansAreAssembledWhenCredentialsConfigured() {
        assertThat(context.getBean(FeishuApi.class)).isInstanceOf(LarkFeishuApi.class);
        assertThat(context.getBean(FeishuCardService.class)).isNotNull();
        assertThat(context.getBean(FeishuMessageHandler.class)).isNotNull();
        assertThat(context.getBean(FeishuCardCallbackHandler.class)).isNotNull();
        assertThat(context.getBean(FeishuLongConnectionClient.class)).isNotNull();
        assertThat(context.getBean(FeishuEventDeduplicator.class)).isNotNull();
        assertThat(context.getBean(FeishuUserRateLimiter.class)).isNotNull();
    }
}
