package io.github.renhaowan.platform.agent.tool.impl;

import io.github.renhaowan.platform.agent.tool.DynamicToolRegistry;
import io.github.renhaowan.platform.agent.tool.ToolCatalogService;
import io.github.renhaowan.platform.agent.tool.ToolDescriptor;
import io.github.renhaowan.platform.agent.tool.builtin.BuiltinTool;
import io.github.renhaowan.platform.agent.tool.builtin.BuiltinToolRegistry;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.stereotype.Service;

/** 统一工具目录实现：业务描述与内置描述在同一边界汇合，执行方式保持分离。 */
@Service
@RequiredArgsConstructor
public class DefaultToolCatalogService implements ToolCatalogService {

    private final DynamicToolRegistry dynamicToolRegistry;
    private final BuiltinToolRegistry builtinToolRegistry;

    @Override
    public List<ToolDescriptor> businessCandidates() {
        return dynamicToolRegistry.descriptors();
    }

    @Override
    public List<ToolDescriptor> builtinCandidates() {
        List<BuiltinTool> tools = builtinToolRegistry.tools();
        if (tools == null || tools.isEmpty()) {
            return List.of();
        }
        return tools.stream().map(ToolDescriptor::fromBuiltin).toList();
    }

    @Override
    public List<ToolDescriptor> candidates() {
        List<ToolDescriptor> business = businessCandidates();
        List<ToolDescriptor> builtin = builtinCandidates();
        if (builtin.isEmpty()) {
            return business;
        }
        if (business.isEmpty()) {
            return builtin;
        }
        List<ToolDescriptor> combined = new ArrayList<>(business.size() + builtin.size());
        combined.addAll(business);
        combined.addAll(builtin);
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
