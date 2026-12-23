package io.github.renhaowan.platform.agent.tool;

import io.github.renhaowan.platform.gateway.registry.entity.ToolDefinition;
import java.time.LocalDateTime;

/** 业务工具描述：接口事实、来源与生效治理值均来自契约同步和工具表。 */
public record BusinessToolDescriptor(
        String name,
        String description,
        String inputSchema,
        String sourceKey,
        String requiredPermission,
        boolean requireConfirm,
        LocalDateTime updatedAt) implements ToolDescriptor {

    public BusinessToolDescriptor {
        if (inputSchema == null || inputSchema.isBlank()) {
            inputSchema = "{}";
        }
    }

    @Override
    public ToolOrigin origin() {
        return ToolOrigin.BUSINESS;
    }

    /** 权限要求写进描述：模型据此知道"这个能力存在、但当前身份不够"，可先告知用户而非盲目尝试。 */
    @Override
    public String modelDescription() {
        String base = description == null ? "" : description;
        if (requiredPermission == null || requiredPermission.isBlank()) {
            return base;
        }
        return base + "（此操作需要 " + requiredPermission + " 权限）";
    }

    public static BusinessToolDescriptor from(ToolDefinition tool) {
        return new BusinessToolDescriptor(
                tool.getName(),
                tool.getDescription(),
                tool.getInputSchema(),
                tool.getSourceKey(),
                tool.effectiveRequiredPermission(),
                tool.effectiveRequireConfirm(),
                tool.getUpdatedAt());
    }
}
