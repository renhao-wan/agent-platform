package io.github.renhaowan.platform.agent.tool;

import java.util.List;

/**
 * 动态工具注册表：从工具层拉取已启用工具并缓存为统一 {@link ToolDescriptor}。
 * 5 分钟滑动缓存；它只提供业务工具候选，不直接产出 Spring AI ToolCallback，
 * schema 广告位由统一目录按需物化，执行始终走 ToolGateway 手动通道。
 * <p>
 * 清单与身份无关——无权调用的工具同样在册（权限要求写在描述里），真正的拦截在执行点（闸门 2），
 * 因此一份缓存即可，不必按角色分桶。
 */
public interface DynamicToolRegistry {

    /** 取当前已启用业务工具的统一描述（整份缓存，过期由调用线程同步刷新）。 */
    List<ToolDescriptor> descriptors();

    /** 敏感工具查询；须在 descriptors() 之后调用，保证查的是同一份清单。 */
    boolean requireConfirm(String toolName);
}
