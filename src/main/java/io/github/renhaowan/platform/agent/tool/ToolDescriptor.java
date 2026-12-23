package io.github.renhaowan.platform.agent.tool;

import io.github.renhaowan.platform.agent.tool.builtin.BuiltinTool;
import io.github.renhaowan.platform.common.ToolKeywords;
import io.github.renhaowan.platform.gateway.registry.entity.ToolDefinition;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 统一工具描述模型：运行时选择、目录展示与 Agent 装配都围绕这一个模型，
 * 业务工具与内置工具只通过 origin 区分；执行方式由各自注册表负责，不进入该模型。
 */
public record ToolDescriptor(
        String name,
        String description,
        String inputSchema,
        ToolOrigin origin,
        List<String> triggerKeywords,
        String sourceKey,
        String requiredPermission,
        boolean requireConfirm,
        LocalDateTime updatedAt) {

    public ToolDescriptor {
        inputSchema = inputSchema == null || inputSchema.isBlank() ? "{}" : inputSchema;
        triggerKeywords = triggerKeywords == null ? List.of() : List.copyOf(triggerKeywords);
    }

    public static ToolDescriptor fromBusiness(ToolDefinition tool) {
        return new ToolDescriptor(
                tool.getName(),
                tool.getDescription(),
                tool.getInputSchema(),
                ToolOrigin.BUSINESS,
                ToolKeywords.parse(tool.getTriggerKeywords()),
                tool.getSourceKey(),
                tool.effectiveRequiredPermission(),
                tool.effectiveRequireConfirm(),
                tool.getUpdatedAt());
    }

    public static ToolDescriptor fromBuiltin(BuiltinTool tool) {
        return new ToolDescriptor(
                tool.name(),
                tool.description(),
                tool.inputSchema(),
                ToolOrigin.BUILTIN,
                ToolKeywords.sortedDistinct(tool.selectionKeywords()),
                null,
                null,
                false,
                null);
    }

    public boolean business() {
        return origin == ToolOrigin.BUSINESS;
    }

    public boolean builtin() {
        return origin == ToolOrigin.BUILTIN;
    }

    /** 模型可见描述：业务工具把权限要求写进描述，内置工具保持原描述。 */
    public String modelDescription() {
        String base = description == null ? "" : description;
        if (business() && requiredPermission != null && !requiredPermission.isBlank()) {
            return base + "（此操作需要 " + requiredPermission + " 权限）";
        }
        return base;
    }
}
