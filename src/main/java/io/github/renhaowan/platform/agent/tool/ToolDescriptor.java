package io.github.renhaowan.platform.agent.tool;

/**
 * 正式工具规格接口：只声明两类工具真正共有的部分（换模型必需的名称、描述、参数 Schema）与来源类型。
 * 类型特有字段放在各自实现里——业务工具带来源/权限/确认，内置工具带自服务选择关键词——
 * 不再用一个包含大量可空字段的扁平记录硬拼两者。
 */
public sealed interface ToolDescriptor permits BusinessToolDescriptor, BuiltinToolDescriptor {

    String name();

    String description();

    String inputSchema();

    ToolOrigin origin();

    /** 模型可见描述；默认使用原描述，业务工具可追加权限要求。 */
    default String modelDescription() {
        return description() == null ? "" : description();
    }
}
