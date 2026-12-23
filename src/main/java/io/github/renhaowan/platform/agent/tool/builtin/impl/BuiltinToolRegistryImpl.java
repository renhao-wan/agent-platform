package io.github.renhaowan.platform.agent.tool.builtin.impl;

import io.github.renhaowan.platform.agent.tool.builtin.BuiltinTool;
import io.github.renhaowan.platform.agent.tool.builtin.BuiltinToolContext;
import io.github.renhaowan.platform.agent.tool.builtin.BuiltinToolRegistry;
import io.github.renhaowan.platform.agent.tool.builtin.BuiltinToolResult;
import io.github.renhaowan.platform.common.PlatformToolNames;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

@Slf4j
@Component
public class BuiltinToolRegistryImpl implements BuiltinToolRegistry {

    private final List<BuiltinTool> tools;
    private final Map<String, BuiltinTool> byName;
    private final LocalDateTime loadedAt;

    public BuiltinToolRegistryImpl(List<BuiltinTool> tools) {
        Map<String, BuiltinTool> sorted = new TreeMap<>();
        for (BuiltinTool tool : tools) {
            String name = tool.name() == null ? "" : tool.name().trim();
            if (name.isEmpty()) {
                throw new IllegalStateException("内置工具缺少名称：" + tool.getClass().getName());
            }
            if (!PlatformToolNames.RESERVED.contains(name)) {
                throw new IllegalStateException("内置工具 " + name + " 未登记到 PlatformToolNames.RESERVED");
            }
            if (sorted.putIfAbsent(name, tool) != null) {
                throw new IllegalStateException("内置工具名称重复：" + name);
            }
        }
        this.byName = Map.copyOf(sorted);
        this.tools = List.copyOf(sorted.values());
        this.loadedAt = LocalDateTime.now();
    }

    @Override
    public List<BuiltinTool> tools() {
        return tools;
    }

    @Override
    public LocalDateTime loadedAt() {
        return loadedAt;
    }

    @Override
    public Optional<BuiltinTool> find(String name) {
        return name == null ? Optional.empty() : Optional.ofNullable(byName.get(name));
    }

    @Override
    public boolean handles(String name) {
        return name != null && byName.containsKey(name);
    }

    @Override
    public BuiltinToolResult execute(String name, BuiltinToolContext context, String argumentsJson) {
        BuiltinTool tool = name == null ? null : byName.get(name);
        if (tool == null) {
            return BuiltinToolResult.error("内置工具不存在：" + name);
        }
        try {
            BuiltinToolResult result = tool.execute(context, argumentsJson);
            return result == null ? BuiltinToolResult.error("内置工具暂不可用，请稍后重试。") : result;
        } catch (Exception e) {
            log.warn("内置工具 {} 执行失败: {}", name, e.toString());
            return BuiltinToolResult.error("内置工具暂不可用，请稍后重试。");
        }
    }
}
