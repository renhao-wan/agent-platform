package io.github.renhaowan.platform.gateway.registry.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.renhaowan.platform.gateway.registry.OpenApiImportService;
import io.github.renhaowan.platform.gateway.registry.entity.ToolDefinition;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/** OpenApiImportService 接口实现。 */
@Slf4j
@Service
public class OpenApiImportServiceImpl implements OpenApiImportService {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Pattern PATH_PARAM = Pattern.compile("\\{(\\w+)}");
    private static final Set<String> HTTP_METHODS = Set.of("get", "post", "put", "delete", "patch");

    @Override
    public List<ToolDefinition> parse(String gatewayId, String openApiJson, String baseUrlOverride) {
        List<ToolDefinition> tools = new ArrayList<>();
        JsonNode root;
        try {
            root = MAPPER.readTree(openApiJson);
        } catch (Exception e) {
            throw new IllegalArgumentException("openapi json invalid: " + e.getMessage());
        }

        String baseUrl = baseUrlOverride != null && !baseUrlOverride.isBlank()
                ? baseUrlOverride
                : declaredBaseUrl(root);
        while (baseUrl.endsWith("/")) {
            baseUrl = baseUrl.substring(0, baseUrl.length() - 1);
        }

        JsonNode paths = root.path("paths");
        Iterator<Map.Entry<String, JsonNode>> pathIter = paths.fields();
        while (pathIter.hasNext()) {
            Map.Entry<String, JsonNode> pathEntry = pathIter.next();
            String path = pathEntry.getKey();
            Iterator<Map.Entry<String, JsonNode>> methodIter = pathEntry.getValue().fields();
            while (methodIter.hasNext()) {
                Map.Entry<String, JsonNode> methodEntry = methodIter.next();
                String method = methodEntry.getKey().toLowerCase();
                if (!HTTP_METHODS.contains(method)) {
                    continue;
                }
                tools.add(buildTool(gatewayId, baseUrl, path, method, methodEntry.getValue(), root));
            }
        }
        return tools;
    }

    private ToolDefinition buildTool(String gatewayId, String baseUrl,
                                     String path, String method, JsonNode operation, JsonNode root) {
        ToolDefinition tool = new ToolDefinition();
        tool.setGatewayId(gatewayId);
        tool.setName(operation.hasNonNull("operationId")
                ? operation.get("operationId").asText()
                : slug(method + "_" + path));
        tool.setDescription(firstText(operation.path("summary"), operation.path("description"),
                method.toUpperCase() + " " + path));
        tool.setHttpMethod(method.toUpperCase());
        tool.setUrlTemplate(join(baseUrl, path));
        // 契约里的权限/确认声明只是建议默认值：管理员可在工具目录覆盖，
        // 没声明也不影响导入。DELETE 默认需要确认是平台安全默认值，不是业务语义判断。
        tool.setContractRequireConfirm("DELETE".equalsIgnoreCase(tool.getHttpMethod())
                || extensionFlag(operation, "x-require-confirm") ? 1 : 0);
        tool.setContractRequiredPermission(extensionText(operation, "x-required-permission"));
        tool.setTriggerKeywords(extensionKeywords(operation, "x-trigger-keywords"));
        tool.setPresent(1);
        tool.setInputSchema(buildInputSchema(operation, root).toString());
        tool.setCreatedAt(LocalDateTime.now());
        return tool;
    }

    /**
     * 工具 schema 是脱离原文档、单独发给模型的片段，因此文档内引用必须就地展开：
     * {@code {"$ref": "#/components/schemas/CreateBookingRequest"}} 这样的写法在模型侧
     * 没有 components 可查，OpenAI 兼容接口会以 "Pointer ... does not exist" 拒绝整轮请求。
     */
    private JsonNode resolveRefs(JsonNode node, JsonNode root, Set<String> visiting) {
        if (node == null || node.isMissingNode()) {
            return MAPPER.createObjectNode();
        }
        if (node.isObject() && node.hasNonNull("$ref")) {
            String ref = node.get("$ref").asText();
            JsonNode target = dereference(ref, root);
            if (target == null || visiting.contains(ref)) {
                log.warn("契约 $ref 无法展开或存在循环引用：{}，已降级为宽松 object", ref);
                // 指不到或绕回自身：留一个宽松的 object 骨架，模型仍能构造参数，且不会无限展开
                ObjectNode fallback = MAPPER.createObjectNode();
                fallback.put("type", "object");
                return fallback;
            }
            Set<String> next = new LinkedHashSet<>(visiting);
            next.add(ref);
            return resolveRefs(target, root, next);
        }
        if (node.isObject()) {
            ObjectNode copy = MAPPER.createObjectNode();
            Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> field = fields.next();
                copy.set(field.getKey(), resolveRefs(field.getValue(), root, visiting));
            }
            return copy;
        }
        if (node.isArray()) {
            ArrayNode copy = MAPPER.createArrayNode();
            for (JsonNode element : node) {
                copy.add(resolveRefs(element, root, visiting));
            }
            return copy;
        }
        return node.deepCopy();
    }

    /** 只处理文档内引用（{@code #/components/...}）；指向外部文件的引用不在单份契约的范围内，按解析不到处理。 */
    private JsonNode dereference(String ref, JsonNode root) {
        if (!ref.startsWith("#/")) {
            return null;
        }
        JsonNode current = root;
        for (String segment : ref.substring(2).split("/")) {
            current = current.path(segment.replace("~1", "/").replace("~0", "~"));
        }
        return current.isMissingNode() ? null : current;
    }

    /**
     * 读 OpenAPI 扩展字段的文本值，兼容两种写法：{@code "x-required-permission": "booking:cancel"}，
     * 以及 springdoc {@code @Extension} 生成的 {@code {"value": "booking:cancel"}}。
     */
    private static String extensionText(JsonNode operation, String name) {
        JsonNode node = operation.path(name);
        if (node.isTextual()) {
            return node.asText().isBlank() ? null : node.asText();
        }
        if (node.isObject() && node.hasNonNull("value")) {
            String value = node.get("value").asText();
            return value.isBlank() ? null : value;
        }
        return null;
    }

    /**
     * 读取可选的触发关键词扩展：支持字符串（逗号分隔）、数组，以及 springdoc {@code {"value": ...}} 包装；
     * 统一存成逗号分隔文本，供统一工具描述解析。
     */
    private static String extensionKeywords(JsonNode operation, String name) {
        JsonNode node = operation.path(name);
        if (node.isObject() && node.hasNonNull("value")) {
            node = node.get("value");
        }
        java.util.List<String> values = new java.util.ArrayList<>();
        if (node.isTextual()) {
            values.addAll(io.github.renhaowan.platform.common.ToolKeywords.parse(node.asText()));
        } else if (node.isArray()) {
            node.forEach(item -> {
                if (item.isTextual()) {
                    values.add(item.asText());
                }
            });
        }
        return io.github.renhaowan.platform.common.ToolKeywords.normalize(String.join(",", values));
    }

    /** 读 OpenAPI 扩展字段的布尔值，兼容 {@code true}、{@code "true"} 与 {@code {"value": "true"}}。 */
    private static boolean extensionFlag(JsonNode operation, String name) {
        JsonNode node = operation.path(name);
        if (node.isBoolean()) {
            return node.asBoolean();
        }
        if (node.isTextual()) {
            return Boolean.parseBoolean(node.asText());
        }
        return node.isObject() && node.hasNonNull("value")
                && Boolean.parseBoolean(node.get("value").asText());
    }

    /** 兼容 OpenAPI 3（servers[0].url）与 Swagger 2（schemes + host + basePath）。 */
    private static String declaredBaseUrl(JsonNode root) {
        String serverUrl = root.path("servers").path(0).path("url").asText("");
        if (!serverUrl.isBlank()) {
            return serverUrl;
        }
        String host = root.path("host").asText("");
        if (host.isBlank()) {
            return "";
        }
        String scheme = root.path("schemes").path(0).asText("http");
        String basePath = root.path("basePath").asText("");
        if (basePath.isBlank() || "/".equals(basePath)) {
            return scheme + "://" + host;
        }
        return scheme + "://" + host + (basePath.startsWith("/") ? basePath : "/" + basePath);
    }

    private ObjectNode buildInputSchema(JsonNode operation, JsonNode root) {
        ObjectNode schema = MAPPER.createObjectNode();
        schema.put("type", "object");
        ObjectNode properties = schema.putObject("properties");
        Set<String> required = new LinkedHashSet<>();

        for (JsonNode rawParameter : operation.path("parameters")) {
            // parameter 本身也可能写成 $ref，先展开再取字段
            JsonNode parameter = resolveRefs(rawParameter, root, Set.of());
            if ("body".equals(parameter.path("in").asText())) {
                // Swagger 2 把请求体写成 in=body 的参数；与 OpenAPI 3 的 requestBody 归一为 body 包装
                JsonNode bodySchema = parameter.path("schema");
                if (bodySchema.isObject()) {
                    properties.set("body", resolveRefs(bodySchema, root, Set.of()));
                    if (parameter.path("required").asBoolean(false)) {
                        required.add("body");
                    }
                }
                continue;
            }
            String name = parameter.path("name").asText();
            if (name.isBlank()) {
                continue;
            }
            ObjectNode property = parameterSchema(parameter, root);
            if (parameter.hasNonNull("description")) {
                property.put("description", parameter.get("description").asText());
            }
            properties.set(name, property);
            if (parameter.path("required").asBoolean(false)) {
                required.add(name);
            }
        }

        JsonNode requestBody = operation.path("requestBody");
        if (requestBody.isObject()) {
            JsonNode jsonSchema = requestBody.path("content").path("application/json").path("schema");
            if (jsonSchema.isObject()) {
                properties.set("body", resolveRefs(jsonSchema, root, Set.of()));
                if (requestBody.path("required").asBoolean(true)) {
                    required.add("body");
                }
            }
        }

        if (!required.isEmpty()) {
            ArrayNode requiredNode = schema.putArray("required");
            required.forEach(requiredNode::add);
        }
        return schema;
    }

    /**
     * 参数 schema 整体保留：{@code enum} / {@code items} / {@code default} / {@code minimum}
     * 等约束随契约一起下发给模型，否则模型只能靠后端 4xx 猜参数范围。
     * 兼容两种参数形状：常规的 {@code schema}，以及少见的
     * {@code content.application/json.schema}；缺失时兜底为 string。
     */
    private ObjectNode parameterSchema(JsonNode parameter, JsonNode root) {
        JsonNode schema = parameter.path("schema");
        if (schema.isMissingNode() || schema.isNull()) {
            schema = parameter.path("content").path("application/json").path("schema");
        }
        if (schema.isMissingNode() || schema.isNull()) {
            // Swagger 2 的非 body 参数把 type/format/default/enum 直接写在参数对象上
            ObjectNode inline = MAPPER.createObjectNode();
            parameter.fields().forEachRemaining(field -> {
                if (!Set.of("name", "in", "description", "required").contains(field.getKey())) {
                    inline.set(field.getKey(), field.getValue().deepCopy());
                }
            });
            if (!inline.hasNonNull("type")) {
                inline.put("type", "string");
            }
            return inline;
        }
        JsonNode resolved = resolveRefs(schema, root, Set.of());
        ObjectNode property = resolved.isObject()
                ? (ObjectNode) resolved
                : MAPPER.createObjectNode();
        if (!property.hasNonNull("type")) {
            property.put("type", "string");
        }
        return property;
    }

    private String join(String baseUrl, String path) {
        return path.startsWith("/") ? baseUrl + path : baseUrl + "/" + path;
    }

    private String firstText(JsonNode first, JsonNode second, String fallback) {
        if (first.isTextual() && !first.asText().isBlank()) {
            return first.asText();
        }
        if (second.isTextual() && !second.asText().isBlank()) {
            return second.asText();
        }
        return fallback;
    }

    private String slug(String raw) {
        Matcher matcher = PATH_PARAM.matcher(raw);
        String cleaned = matcher.replaceAll("$1");
        return cleaned.replaceAll("[^a-zA-Z0-9]+", "_").replaceAll("^_+|_+$", "").toLowerCase();
    }
}
