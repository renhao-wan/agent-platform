package io.github.renhaowan.platform.agent.tool.builtin;

import java.util.Set;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;

/**
 * 平台自有内置工具：只读取平台自身状态，执行在进程内完成，不写工具表、不参与契约同步、
 * 不经过来源凭证与转发层。是否出现在本轮模型上下文由 {@code BuiltinToolSelector} 决定，
 * 未命中的内置工具不会随全量工具下发给模型。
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

    /** schema 广告位：真正执行始终由 AgentRunner 分派到注册表。 */
    default ToolCallback callback() {
        return new ToolCallback() {
            @Override
            public ToolDefinition getToolDefinition() {
                return ToolDefinition.builder()
                        .name(name())
                        .description(description())
                        .inputSchema(inputSchema())
                        .build();
            }

            @Override
            public String call(String toolInput) {
                throw new IllegalStateException(name() + " 由 ReAct 循环本地执行，不经 ToolCallback.call()");
            }
        };
    }
}
