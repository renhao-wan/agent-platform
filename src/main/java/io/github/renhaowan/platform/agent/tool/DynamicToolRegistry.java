package io.github.renhaowan.platform.agent.tool;

import java.util.List;

/** 动态工具注册表：从工具层拉取已启用业务工具并缓存为业务描述。 */
public interface DynamicToolRegistry {

    /** 取当前已启用业务工具描述（整份缓存，过期由调用线程同步刷新）。 */
    List<BusinessToolDescriptor> descriptors();

    /** 敏感工具查询；须在 descriptors() 之后调用，保证查的是同一份清单。 */
    boolean requireConfirm(String toolName);
}
