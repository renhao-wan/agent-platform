package io.github.renhaowan.platform.feishu;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;

/**
 * 飞书门面装配条件：总开关打开且 appId / appSecret 都非空。
 * 与知识库按 platform.knowledge.enabled 开关装配同理——可选增强，没配凭证时平台其余功能不受影响。
 */
public class FeishuConfiguredCondition implements Condition {

    @Override
    public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
        var env = context.getEnvironment();
        boolean enabled = env.getProperty("platform.feishu.enabled", Boolean.class, Boolean.TRUE);
        String appId = env.getProperty("platform.feishu.app-id", "");
        String appSecret = env.getProperty("platform.feishu.app-secret", "");
        return enabled && appId != null && !appId.isBlank()
                && appSecret != null && !appSecret.isBlank();
    }
}
