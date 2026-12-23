package io.github.renhaowan.platform.agent.tool;

import java.util.List;
import java.util.Optional;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;

/**
 * 统一工具目录：把业务工具（动态注册表）与平台内置工具（内置注册表）归一为
 * {@link ToolDescriptor} 候选集，并按需物化 schema 广告位（ToolCallback）。
 * <p>
 * 执行权不在这里：TemplateCallback 的 call() 永远抛错，真正执行仍由 AgentRunner 按来源分派。
 */
public interface ToolCatalogService {

    /** 全部候选：已启用业务工具 + 平台内置工具。 */
    List<ToolDescriptor> candidates();

    List<ToolDescriptor> businessCandidates();

    List<ToolDescriptor> builtinCandidates();

    Optional<ToolDescriptor> find(String name);

    /** 待执行工具的敏感标记；内置工具恒为 false。 */
    boolean requireConfirm(String toolName);

    /** 将选中的统一描述物化为 Spring AI 广告位；未选中工具不应调用这里。 */
    ToolCallback callbackOf(ToolDescriptor descriptor);

    /** 统一的 schema 广告位实现；执行必须走 AgentRunner 手动通道。 */
    final class DescriptorToolCallback implements ToolCallback {
        private final ToolDescriptor descriptor;

        public DescriptorToolCallback(ToolDescriptor descriptor) {
            this.descriptor = descriptor;
        }

        @Override
        public ToolDefinition getToolDefinition() {
            return ToolDefinition.builder()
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
