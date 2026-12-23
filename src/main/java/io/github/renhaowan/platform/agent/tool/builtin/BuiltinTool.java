package io.github.renhaowan.platform.agent.tool.builtin;

import java.util.Set;

/**
 * 平台自有内置工具：只读取平台自身状态，执行在进程内完成，不写工具表、不参与契约同步、
 * 不经过来源凭证与转发层。它由统一工具目录归一为 {@code ToolDescriptor}，
 * 是否出现在本轮模型上下文由选择策略决定，未命中的内置工具不会下发给模型。
 */
public interface BuiltinTool {

    String name();

    String description();

    String inputSchema();

    /** 平台自服务领域词，仅用于本地按需选择；不参与模型可见描述。 */
    default Set<String> selectionKeywords() {
        return Set.of();
    }

    BuiltinToolResult execute(BuiltinToolContext context, String argumentsJson);
}
