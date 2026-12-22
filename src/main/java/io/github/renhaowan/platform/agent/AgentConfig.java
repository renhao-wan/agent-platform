package io.github.renhaowan.platform.agent;

import io.github.renhaowan.platform.agent.context.ContextTrimmer;
import io.github.renhaowan.platform.agent.context.impl.ContextTrimmerImpl;
import io.github.renhaowan.platform.agent.loop.impl.DynamicChatModel;
import io.github.renhaowan.platform.agent.tool.ToolSelector;
import io.github.renhaowan.platform.agent.tool.ToolSelectorFactory;
import io.github.renhaowan.platform.aimodel.AiModelConfigService;
import io.github.renhaowan.platform.agent.tool.impl.ToolSelectorChain;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
     * 工具路由责任链：按 routing-handlers 声明顺序装配节点，逐环尝试、弃权传递、链尾兜底全量。
     * 节点实现通过 {@link ToolSelectorFactory} 按名称注册，新增节点无需改这里。
     * 工具数未达 routing-tool-count-threshold 时整链休眠（个位数工具下路由收益为负，决策 04）。
     */
    @Bean
    public ToolSelector toolSelector(AgentProperties properties, List<ToolSelectorFactory> factories) {
        Map<String, ToolSelectorFactory> byName = new LinkedHashMap<>();
        for (ToolSelectorFactory factory : factories) {
            String name = factory.name() == null ? "" : factory.name().trim();
            if (name.isEmpty()) {
                throw new IllegalStateException("工具路由节点缺少名称：" + factory.getClass().getName());
            }
            if (byName.putIfAbsent(name, factory) != null) {
                throw new IllegalStateException("工具路由节点重复：" + name);
            }
        }
        List<ToolSelector> handlers = new ArrayList<>();
        String configured = properties.getRoutingHandlers();
        if (configured != null) {
            for (String raw : configured.split(",")) {
                String name = raw.trim();
                if (name.isEmpty()) {
                    continue;
                }
                ToolSelectorFactory factory = byName.get(name);
                if (factory == null) {
                    throw new IllegalStateException("未知工具路由节点: " + name
                            + "（当前支持: " + String.join(" / ", byName.keySet()) + "）");
                }
                factory.create(properties).ifPresent(handlers::add);
            }
        }
        return new ToolSelectorChain(handlers, properties.getRoutingToolCountThreshold());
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
