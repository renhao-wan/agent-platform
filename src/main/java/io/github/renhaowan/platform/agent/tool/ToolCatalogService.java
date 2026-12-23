package io.github.renhaowan.platform.agent.tool;

import java.util.List;
import java.util.Optional;
import org.springframework.ai.tool.ToolCallback;

/**
 * 统一工具目录：把业务工具与平台内置工具按各自类型提供为候选，并只为选中的工具
 * 物化 Spring AI schema 广告位。两类描述只在公共接口 {@link ToolDescriptor} 上汇合，
 * 类型特有字段保留在 {@link BusinessToolDescriptor} / {@link BuiltinToolDescriptor}。
 * <p>
 * 执行权不在这里：DescriptorToolCallback 的 call() 永远抛错，真正执行仍由 AgentRunner 按来源分派。
 */
public interface ToolCatalogService {

    List<BusinessToolDescriptor> businessCandidates();

    List<BuiltinToolDescriptor> builtinCandidates();

    /** 全部候选（公共接口视图），用于对话端简要目录与按名查找。 */
    List<ToolDescriptor> candidates();

    Optional<ToolDescriptor> find(String name);

    /** 待执行工具的敏感标记；内置工具恒为 false。 */
    boolean requireConfirm(String toolName);

    /** 将选中的工具描述物化为 Spring AI 广告位；未选中工具不应调用这里。 */
    ToolCallback callbackOf(ToolDescriptor descriptor);

    /** 统一的 schema 广告位实现；执行必须走 AgentRunner 手动通道。 */
    final class DescriptorToolCallback implements ToolCallback {
        private final ToolDescriptor descriptor;

        public DescriptorToolCallback(ToolDescriptor descriptor) {
            this.descriptor = descriptor;
        }

        @Override
        public org.springframework.ai.tool.definition.ToolDefinition getToolDefinition() {
            return org.springframework.ai.tool.definition.ToolDefinition.builder()
                    .name(descriptor.name())
                    .description(descriptor.modelDescription())
                    .inputSchema(descriptor.inputSchema())
                    .build();
        }

        @Override
        public String call(String toolInput) {
            throw new UnsupportedOperationException(
                    "tool execution is handled by AgentRunner; ToolCallback.call() must not be invoked");
        }
    }
}
