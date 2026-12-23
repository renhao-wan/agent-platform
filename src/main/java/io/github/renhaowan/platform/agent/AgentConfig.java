package io.github.renhaowan.platform.agent;

import io.github.renhaowan.platform.agent.context.ContextTrimmer;
import io.github.renhaowan.platform.agent.context.impl.ContextTrimmerImpl;
import io.github.renhaowan.platform.agent.loop.impl.DynamicChatModel;
import io.github.renhaowan.platform.aimodel.AiModelConfigService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Agent 模块装配：需要原始值参数的组件在此显式构造。
 */
@Configuration
public class AgentConfig {

    @Bean
    public ContextTrimmer contextTrimmer(AgentProperties properties) {
        return new ContextTrimmerImpl(properties.getContextThreshold());
    }

    /**
     * 对话模型门面：从数据库读当前模型配置并按需重建客户端（含超时）。
     */
    @Bean
    public DynamicChatModel dynamicChatModel(AiModelConfigService configService,
            AgentProperties properties) {
        return new DynamicChatModel(configService, properties);
    }
}
