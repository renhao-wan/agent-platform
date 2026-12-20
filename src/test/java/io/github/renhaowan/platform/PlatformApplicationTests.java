package io.github.renhaowan.platform;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {
        "spring.sql.init.mode=never",
        "platform.knowledge.enabled=false",
        "platform.gateway.sync-on-startup=false",
        "platform.gateway.seed-on-startup=false",
        "platform.rbac.seed-on-startup=false"
})
class PlatformApplicationTests {

    @Test
    void contextLoads() {
    }
}
