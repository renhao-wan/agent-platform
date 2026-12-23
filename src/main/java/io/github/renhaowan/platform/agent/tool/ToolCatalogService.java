package io.github.renhaowan.platform.agent.tool;

import java.util.List;
import java.util.Optional;
import org.springframework.ai.tool.ToolCallback;

/**
 * 统一工具目录：业务工具与平台内置工具归一为同一种 {@link ToolDescriptor}，
 * 提供同一候选清单，并只为入选工具物化 Spring AI schema 广告位。
 * <p>
 * 执行权不在这里：DescriptorToolCallback 的 call() 永远抛错，真正执行仍由 AgentRunner 按来源分派。
 */
public interface ToolCatalogService {

    /** 全部可用候选，业务工具与内置工具按统一描述合并。 */
    List<ToolDescriptor> candidates();

    Optional<ToolDescriptor> find(String name);

    /** 待执行工具的敏感标记；内置工具恒为 false。 */
    boolean requireConfirm(String toolName);

    /** 将工具描述物化为 Spring AI 广告位。 */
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
