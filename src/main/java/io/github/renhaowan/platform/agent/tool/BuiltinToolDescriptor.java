package io.github.renhaowan.platform.agent.tool;

import io.github.renhaowan.platform.agent.tool.builtin.BuiltinTool;
import java.util.List;
import java.util.Set;

/** 平台内置工具描述：只有自服务选择关键词是本类型特有信息。 */
public record BuiltinToolDescriptor(
        String name,
        String description,
        String inputSchema,
        List<String> selectionKeywords) implements ToolDescriptor {

    public BuiltinToolDescriptor {
        if (inputSchema == null || inputSchema.isBlank()) {
            inputSchema = "{}";
        }
        selectionKeywords = normalizeKeywords(selectionKeywords);
    }

    @Override
    public ToolOrigin origin() {
        return ToolOrigin.BUILTIN;
    }

    public static BuiltinToolDescriptor from(BuiltinTool tool) {
        Set<String> keywords = tool.selectionKeywords();
        return new BuiltinToolDescriptor(tool.name(), tool.description(), tool.inputSchema(),
                keywords == null ? List.of() : List.copyOf(keywords));
    }

    private static List<String> normalizeKeywords(List<String> keywords) {
        if (keywords == null || keywords.isEmpty()) {
            return List.of();
        }
        return keywords.stream()
                .filter(keyword -> keyword != null && !keyword.isBlank())
                .map(String::strip)
                .distinct()
                .sorted()
                .toList();
    }
}
