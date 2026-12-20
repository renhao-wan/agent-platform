package io.github.renhaowan.platform.knowledge;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;

/**
 * 知识库开关：仅看 platform.knowledge.enabled（默认 true）。
 * embedding 密钥改在管理后台「模型配置」维护，装配期不可判断是否已填；未填时检索/索引在调用点报错提示。
 */
public class KnowledgeEnabledCondition implements Condition {

    @Override
    public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
        return context.getEnvironment().getProperty("platform.knowledge.enabled", Boolean.class, true);
    }
}
