package io.github.renhaowan.platform.gateway.web;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.renhaowan.platform.agent.AgentProperties;
import io.github.renhaowan.platform.agent.auth.RequiresPermission;
import io.github.renhaowan.platform.agent.tool.BuiltinToolDescriptor;
import io.github.renhaowan.platform.agent.tool.BusinessToolDescriptor;
import io.github.renhaowan.platform.agent.tool.ToolOrigin;
import io.github.renhaowan.platform.agent.tool.builtin.BuiltinTool;
import io.github.renhaowan.platform.agent.tool.builtin.BuiltinToolRegistry;
import io.github.renhaowan.platform.common.ApiResponse;
import io.github.renhaowan.platform.common.PageQuery;
import io.github.renhaowan.platform.common.PageResult;
import io.github.renhaowan.platform.common.QueryKeywords;
import io.github.renhaowan.platform.gateway.registry.ToolCatalogChangedEvent;
import io.github.renhaowan.platform.gateway.registry.ToolRegistryService;
import io.github.renhaowan.platform.gateway.registry.entity.ToolDefinition;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 统一工具目录与管理员治理（管理端）。
 * <p>
 * 列表接口把业务工具与内置工具合并为统一的查询入口与分页，但响应只放真正共有的字段
 * （名称、描述、类型、输入 Schema 与结构化参数），类型特有信息放在各自的 business / builtin 块：
 * 业务工具带来源、HTTP、权限/确认治理与启用状态；内置工具只带自服务选择关键词。
 */
@RequiredArgsConstructor
@RestController
@RequestMapping("/admin")
@RequiresPermission("admin:tools")
public class ProtocolAdminController {

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ToolView(String name, String description, String origin,
                           String inputSchema, List<ToolParameterView> parameters,
                           BusinessToolDetail business, BuiltinToolDetail builtin) {

        public static ToolView of(ToolDefinition t) {
            BusinessToolDescriptor descriptor = BusinessToolDescriptor.from(t);
            return new ToolView(t.getName(), t.getDescription(), ToolOrigin.BUSINESS.value(),
                    descriptor.inputSchema(), parseParameters(descriptor.inputSchema()),
                    new BusinessToolDetail(
                            t.getId(), t.getHttpMethod(), t.getUrlTemplate(), t.getSourceKey(),
                            t.getContractHash(),
                            t.effectiveRequireConfirm(), t.effectiveRequiredPermission(),
                            t.getContractRequireConfirm() != null && t.getContractRequireConfirm() == 1,
                            t.getContractRequiredPermission(),
                            t.getPermissionOverridden() != null && t.getPermissionOverridden() == 1,
                            t.getConfirmOverridden() != null && t.getConfirmOverridden() == 1,
                            t.getPresent() == null || t.getPresent() == 1,
                            t.getEnabled() != null && t.getEnabled() == 1,
                            t.getUpdatedAt()),
                    null);
        }

        public static ToolView ofBuiltin(BuiltinToolDescriptor descriptor) {
            return new ToolView(descriptor.name(), descriptor.description(),
                    ToolOrigin.BUILTIN.value(), descriptor.inputSchema(),
                    parseParameters(descriptor.inputSchema()), null,
                    new BuiltinToolDetail(descriptor.selectionKeywords()));
        }
    }

    /** 业务工具特有字段：来源连接、HTTP 与管理员治理状态。 */
    public record BusinessToolDetail(Long id, String httpMethod, String urlTemplate,
                                     String sourceKey, String contractHash,
                                     boolean requireConfirm, String requiredPermission,
                                     boolean contractRequireConfirm, String contractRequiredPermission,
                                     boolean permissionOverridden, boolean confirmOverridden,
                                     boolean present, boolean enabled, LocalDateTime updatedAt) {
    }

    /** 内置工具特有字段：只有自服务按需选择关键词，不参与启用/权限/确认治理。 */
    public record BuiltinToolDetail(List<String> triggerKeywords) {
    }

    public record ToolPolicyRequest(Boolean enabled, String permissionMode, String requiredPermission,
                                    String confirmMode, Boolean requireConfirm) {
    }

    /** 输入参数的结构化视图；业务工具与内置工具共用同一解析口径。 */
    public record ToolParameterView(String name, String type, boolean required,
                                    String description, List<String> enumValues) {
    }

    private static final ObjectMapper SCHEMA_MAPPER = new ObjectMapper();

    private static List<ToolParameterView> parseParameters(String inputSchema) {
        try {
            JsonNode root = SCHEMA_MAPPER.readTree(
                    inputSchema == null || inputSchema.isBlank() ? "{}" : inputSchema);
            JsonNode properties = root.path("properties");
            if (!properties.isObject()) {
                return List.of();
            }
            Set<String> required = new HashSet<>();
            root.path("required").forEach(node -> {
                String name = node.asText("");
                if (!name.isBlank()) {
                    required.add(name);
                }
            });
            List<ToolParameterView> parameters = new ArrayList<>();
            properties.fields().forEachRemaining(entry -> {
                JsonNode definition = entry.getValue();
                List<String> enumValues = new ArrayList<>();
                JsonNode enumNode = definition.path("enum");
                if (enumNode.isArray()) {
                    enumNode.forEach(value -> enumValues.add(value.asText()));
                }
                parameters.add(new ToolParameterView(
                        entry.getKey(),
                        definition.path("type").asText(""),
                        required.contains(entry.getKey()),
                        definition.path("description").asText(""),
                        enumValues));
            });
            return parameters;
        } catch (Exception e) {
            return List.of();
        }
    }

    private final ToolRegistryService registryService;
    private final ApplicationEventPublisher events;
    private final AgentProperties agentProperties;
    private final BuiltinToolRegistry builtinToolRegistry;

    /**
     * 统一工具目录：业务工具与平台内置工具合并后按名称排序、服务端分页。
     * type 为 business/builtin 时只返回对应来源；为空返回全部。
     * sourceKey 与 state 只作用于业务工具（内置工具无来源、始终按需可用）。
     */
    @GetMapping("/tools")
    public ApiResponse<PageResult<ToolView>> listTools(
            @RequestParam(required = false) String gatewayId,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String sourceKey,
            @RequestParam(required = false) String state,
            @RequestParam(required = false) String type) {
        String scope = gatewayId == null || gatewayId.isBlank()
                ? agentProperties.getGatewayId()
                : gatewayId;
        PageQuery pageQuery = PageQuery.of(page, size);
        String origin = normalizeOrigin(type);
        boolean wantBusiness = origin == null || ToolOrigin.BUSINESS.value().equals(origin);
        boolean wantBuiltin = origin == null || ToolOrigin.BUILTIN.value().equals(origin);
        boolean builtinSourceAllowed = sourceKey == null || sourceKey.isBlank();
        boolean builtinStateAllowed = state == null || state.isBlank() || "enabled".equalsIgnoreCase(state.strip());
        String kw = QueryKeywords.normalized(keyword).toLowerCase(Locale.ROOT);

        List<ToolView> rows = new ArrayList<>();
        if (wantBusiness) {
            rows.addAll(registryService.listAll(scope, keyword, sourceKey, state).stream()
                    .map(ToolView::of).toList());
        }
        if (wantBuiltin && builtinSourceAllowed && builtinStateAllowed) {
            for (BuiltinTool tool : builtinToolRegistry.tools()) {
                BuiltinToolDescriptor descriptor = BuiltinToolDescriptor.from(tool);
                if (matchesBuiltin(descriptor, kw)) {
                    rows.add(ToolView.ofBuiltin(descriptor));
                }
            }
        }
        rows.sort(Comparator.comparing(ToolView::name, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(ToolView::origin));
        int from = (int) Math.min(pageQuery.offset(), rows.size());
        int to = Math.min(from + pageQuery.size(), rows.size());
        return ApiResponse.ok(PageResult.of(rows.subList(from, to), rows.size(), pageQuery));
    }

    private static String normalizeOrigin(String type) {
        if (type == null || type.isBlank()) {
            return null;
        }
        String normalized = type.strip().toLowerCase(Locale.ROOT);
        if (!ToolOrigin.BUSINESS.value().equals(normalized)
                && !ToolOrigin.BUILTIN.value().equals(normalized)) {
            throw new IllegalArgumentException("type 只能是 business 或 builtin");
        }
        return normalized;
    }

    private static boolean matchesBuiltin(BuiltinToolDescriptor tool, String keyword) {
        if (keyword.isEmpty()) {
            return true;
        }
        if (containsIgnoreCase(tool.name(), keyword) || containsIgnoreCase(tool.description(), keyword)) {
            return true;
        }
        return tool.selectionKeywords().stream()
                .anyMatch(k -> k.toLowerCase(Locale.ROOT).contains(keyword));
    }

    private static boolean containsIgnoreCase(String text, String keyword) {
        return text != null && text.toLowerCase(Locale.ROOT).contains(keyword);
    }

    /** 人工启停。契约对账只改 present，不会覆盖这里设置的 enabled。 */
    @PutMapping("/tools/{id}/enabled")
    public ResponseEntity<ApiResponse<Void>> setEnabled(@PathVariable Long id,
                                                        @RequestParam boolean enabled) {
        if (!registryService.setEnabled(id, enabled)) {
            return ResponseEntity.status(404).body(ApiResponse.error(404, "工具不存在：" + id));
        }
        events.publishEvent(new ToolCatalogChangedEvent("manual-toggle"));
        return ResponseEntity.ok(ApiResponse.ok());
    }

    /** 更新管理员治理策略：启用状态、权限要求、人工确认及其「跟随契约/管理员设置」模式。 */
    @PutMapping("/tools/{id}/policy")
    public ResponseEntity<ApiResponse<ToolView>> updatePolicy(@PathVariable Long id,
                                                              @RequestBody ToolPolicyRequest request) {
        ToolRegistryService.ToolPolicyCommand command = new ToolRegistryService.ToolPolicyCommand(
                request.enabled(), request.permissionMode(), request.requiredPermission(),
                request.confirmMode(), request.requireConfirm());
        return registryService.updatePolicy(id, command)
                .map(tool -> {
                    events.publishEvent(new ToolCatalogChangedEvent("manual-policy"));
                    return ResponseEntity.ok(ApiResponse.ok(ToolView.of(tool)));
                })
                .orElseGet(() -> ResponseEntity.status(404)
                        .body(ApiResponse.error(404, "工具不存在：" + id)));
    }
}
