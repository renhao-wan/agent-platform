package io.github.renhaowan.platform.agent.tool;

import io.github.renhaowan.platform.agent.AgentProperties;
import java.util.Optional;

/**
 * 工具路由节点工厂：按 {@code platform.agent.routing-handlers} 声明的名称创建节点。
 * <p>
 * 新增路由实现只需注册一个 Factory，不再修改 AgentConfig 的字符串 switch。
 */
public interface ToolSelectorFactory {

    /** 配置中引用的节点名称，如 wattai。 */
    String name();

    /** 按当前配置创建节点；未配置或不可用时返回 empty，装配时跳过且不影响其他节点。 */
    Optional<ToolSelector> create(AgentProperties properties);
}
