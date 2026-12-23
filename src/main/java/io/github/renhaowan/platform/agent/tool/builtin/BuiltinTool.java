package io.github.renhaowan.platform.agent.tool.builtin;

/**
 * 平台自有内置工具：只读取平台自身状态，执行在进程内完成，不写工具表、不参与契约同步、
 * 不经过来源凭证与转发层。它由统一工具目录归一为 {@code ToolDescriptor}。
 */
public interface BuiltinTool {

    String name();

    String description();

    String inputSchema();

    BuiltinToolResult execute(BuiltinToolContext context, String argumentsJson);
}
