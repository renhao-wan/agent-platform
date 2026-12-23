package io.github.renhaowan.platform.agent.tool;

import io.github.renhaowan.platform.agent.tool.builtin.BuiltinTool;
import io.github.renhaowan.platform.gateway.registry.entity.ToolDefinition;

/**
 * 统一工具描述：业务工具与平台内置工具共用同一种运行期形态。
 * 只携带模型与选择层需要的信息（名称、描述、输入 Schema、来源类型、模型可见权限要求）；
 * 来源连接、治理开关、确认等管理信息留在工具表与管理视图，不进入运行期选择模型。
 */
public record ToolDescriptor(
        String name,
        String description,
        String inputSchema,
        ToolOrigin origin,
        String requiredPermission) {

    public ToolDescriptor {
        if (inputSchema == null || inputSchema.isBlank()) {
            inputSchema = "{}";
        }
    }

    /** 模型可见描述：有权限要求的工具把要求写进描述，让模型知道能力存在但当前身份可能不足。 */
    public String modelDescription() {
        String base = description == null ? "" : description;
        if (requiredPermission == null || requiredPermission.isBlank()) {
            return base;
        }
        return base + "（此操作需要 " + requiredPermission + " 权限）";
    }

    public static ToolDescriptor business(ToolDefinition tool) {
        return new ToolDescriptor(tool.getName(), tool.getDescription(), tool.getInputSchema(),
                ToolOrigin.BUSINESS, tool.effectiveRequiredPermission());
    }

    public static ToolDescriptor builtin(BuiltinTool tool) {
        return new ToolDescriptor(tool.name(), tool.description(), tool.inputSchema(),
                ToolOrigin.BUILTIN, null);
    }
}
