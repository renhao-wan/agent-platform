package io.github.renhaowan.platform.agent.tool.impl;

import io.github.renhaowan.platform.agent.tool.DynamicToolRegistry;
import io.github.renhaowan.platform.agent.tool.ToolCatalogService;
import io.github.renhaowan.platform.agent.tool.ToolDescriptor;
import io.github.renhaowan.platform.agent.tool.builtin.BuiltinTool;
import io.github.renhaowan.platform.agent.tool.builtin.BuiltinToolRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.stereotype.Service;

/** 统一工具目录实现：业务工具与内置工具归一为同一种描述后汇合。 */
@Service
@RequiredArgsConstructor
public class DefaultToolCatalogService implements ToolCatalogService {

    private final DynamicToolRegistry dynamicToolRegistry;
    private final BuiltinToolRegistry builtinToolRegistry;

    @Override
    public List<ToolDescriptor> candidates() {
        List<ToolDescriptor> business = dynamicToolRegistry.descriptors();
        List<BuiltinTool> builtinTools = builtinToolRegistry.tools();
        if (builtinTools == null || builtinTools.isEmpty()) {
            return business == null ? List.of() : List.copyOf(business);
        }
        List<ToolDescriptor> combined = new ArrayList<>(
                (business == null ? 0 : business.size()) + builtinTools.size());
        if (business != null) {
            combined.addAll(business);
        }
        for (BuiltinTool tool : builtinTools) {
            combined.add(ToolDescriptor.builtin(tool));
        }
        return List.copyOf(combined);
    }

    @Override
    public Optional<ToolDescriptor> find(String name) {
        if (name == null || name.isBlank()) {
            return Optional.empty();
        }
        for (ToolDescriptor descriptor : candidates()) {
            if (descriptor.name().equals(name)) {
                return Optional.of(descriptor);
            }
        }
        return Optional.empty();
    }

    @Override
    public boolean requireConfirm(String toolName) {
        // 业务工具的确认标记由动态注册表维护；内置工具恒为只读，不进入该标记表
        return toolName != null && dynamicToolRegistry.requireConfirm(toolName);
    }

    @Override
    public ToolCallback callbackOf(ToolDescriptor descriptor) {
        return new DescriptorToolCallback(descriptor);
    }
}
