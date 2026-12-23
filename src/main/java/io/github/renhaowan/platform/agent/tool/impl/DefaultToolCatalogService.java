package io.github.renhaowan.platform.agent.tool.impl;

import io.github.renhaowan.platform.agent.tool.BuiltinToolDescriptor;
import io.github.renhaowan.platform.agent.tool.BusinessToolDescriptor;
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

/** 统一工具目录实现：业务描述与内置描述在同一边界汇合，类型字段与执行方式保持分离。 */
@Service
@RequiredArgsConstructor
public class DefaultToolCatalogService implements ToolCatalogService {

    private final DynamicToolRegistry dynamicToolRegistry;
    private final BuiltinToolRegistry builtinToolRegistry;

    @Override
    public List<BusinessToolDescriptor> businessCandidates() {
        return dynamicToolRegistry.descriptors();
    }

    @Override
    public List<BuiltinToolDescriptor> builtinCandidates() {
        List<BuiltinTool> tools = builtinToolRegistry.tools();
        if (tools == null || tools.isEmpty()) {
            return List.of();
        }
        return tools.stream().map(BuiltinToolDescriptor::from).toList();
    }

    @Override
    public List<ToolDescriptor> candidates() {
        List<BusinessToolDescriptor> business = businessCandidates();
        List<BuiltinToolDescriptor> builtin = builtinCandidates();
        if (builtin.isEmpty()) {
            return List.copyOf(business);
        }
        if (business.isEmpty()) {
            return List.copyOf(builtin);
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
