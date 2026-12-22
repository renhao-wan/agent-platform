package io.github.renhaowan.platform.gateway.registry;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.renhaowan.platform.gateway.registry.entity.ToolDefinition;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 工具 input_schema 的统一解析入口：所有读取 schema 的地方都走这里。
 * 解析失败显式抛出，由调用方决定返回错误文本或跳过分析，不再各自吞成空对象。
 */
public final class ToolInputSchema {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Pattern PATH_PARAM = Pattern.compile("\\{(\\w+)}");

    private final JsonNode root;

    private ToolInputSchema(JsonNode root) {
        this.root = root;
    }

    public static ToolInputSchema parse(ToolDefinition tool) {
        String raw = tool.getInputSchema();
        try {
            JsonNode node = (raw == null || raw.isBlank()) ? MAPPER.createObjectNode() : MAPPER.readTree(raw);
            if (!node.isObject()) {
                throw new IllegalArgumentException("input_schema 不是 JSON 对象");
            }
            return new ToolInputSchema(node);
        } catch (Exception e) {
            throw new IllegalArgumentException(
                    "工具 " + tool.getName() + " 的 input_schema 无法解析：" + e.getMessage(), e);
        }
    }

    public boolean hasBodyWrapper() {
        return root.path("properties").has("body");
    }

    public List<String> requiredFields() {
        List<String> fields = new ArrayList<>();
        for (JsonNode item : root.path("required")) {
            if (item.isTextual() && !item.asText().isBlank()) {
                fields.add(item.asText());
            }
        }
        return fields;
    }

    public String propertyType(String name) {
        return root.path("properties").path(name).path("type").asText("");
    }

    /**
     * 执行前参数校验：契约声明的 required 字段与 URL 模板中的路径占位符都必须有非空值。
     * 返回缺失的字段名（去重、保持顺序）。
     */
    public List<String> missingArguments(JsonNode arguments, String urlTemplate) {
        LinkedHashSet<String> missing = new LinkedHashSet<>();
        for (String field : requiredFields()) {
            if (isMissing(arguments, field)) {
                missing.add(field);
            }
        }
        Matcher matcher = PATH_PARAM.matcher(urlTemplate == null ? "" : urlTemplate);
        while (matcher.find()) {
            String name = matcher.group(1);
            if (isMissing(arguments, name)) {
                missing.add(name);
            }
        }
        return new ArrayList<>(missing);
    }

    private static boolean isMissing(JsonNode arguments, String field) {
        JsonNode value = arguments == null ? null : arguments.get(field);
        if (value == null || value.isNull()) {
            return true;
        }
        return value.isTextual() && value.asText().isBlank();
    }
}
