package io.github.renhaowan.platform.gateway.web;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.renhaowan.platform.agent.AgentProperties;
import io.github.renhaowan.platform.agent.auth.RequiresPermission;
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
 * 列表接口把业务工具与内置工具合并为统一的查询入口与分页，两种工具只暴露同一组公共字段
 * （名称、描述、类型、输入 Schema、结构化参数与更新时间）；业务来源的治理信息放在可选
 * business 块，内置工具没有额外管理属性，更新时间取进程加载内置注册表的时间。
 */
@RequiredArgsConstructor
@RestController
@RequestMapping("/admin")
@RequiresPermission("admin:tools")
public class ProtocolAdminController {

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ToolView(String name, String description, String origin,
                           String inputSchema, List<ToolParameterView> parameters,
                           LocalDateTime updatedAt, BusinessToolDetail business) {

        public static ToolView of(ToolDefinition t) {
            String schema = normalizeSchema(t.getInputSchema());
            return new ToolView(t.getName(), t.getDescription(), ToolOrigin.BUSINESS.value(),
                    schema, parseParameters(schema), t.getUpdatedAt(),
                    new BusinessToolDetail(
                            t.getId(), t.getHttpMethod(), t.getUrlTemplate(), t.getSourceKey(),
                            t.getOperationKey(), t.getOperationId(), t.getContractHash(),
                            t.effectiveRequireConfirm(), t.effectiveRequiredPermission(),
                            t.getContractRequireConfirm() != null && t.getContractRequireConfirm() == 1,
                            t.getContractRequiredPermission(),
                            t.getPermissionOverridden() != null && t.getPermissionOverridden() == 1,
                            t.getConfirmOverridden() != null && t.getConfirmOverridden() == 1,
                            t.getPermissionReviewRequired() != null && t.getPermissionReviewRequired() == 1,
                            t.getRetainedRequiredPermission(),
                            t.getPresent() == null || t.getPresent() == 1,
                            t.getEnabled() != null && t.getEnabled() == 1));
        }

        public static ToolView ofBuiltin(BuiltinTool tool, LocalDateTime loadedAt) {
            String schema = normalizeSchema(tool.inputSchema());
            return new ToolView(tool.name(), tool.description(),
                    ToolOrigin.BUILTIN.value(), schema, parseParameters(schema), loadedAt, null);
        }
    }

    /** 业务工具特有字段：来源连接、接口身份、HTTP 与管理员治理状态。 */
    public record BusinessToolDetail(Long id, String httpMethod, String urlTemplate,
                                     String sourceKey, String operationKey, String operationId,
                                     String contractHash,
                                     boolean requireConfirm, String requiredPermission,
                                     boolean contractRequireConfirm, String contractRequiredPermission,
                                     boolean permissionOverridden, boolean confirmOverridden,
                                     boolean permissionReviewRequired, String retainedRequiredPermission,
                                     boolean present, boolean enabled) {
    }

    public record ToolPolicyRequest(Boolean enabled, String permissionMode, String requiredPermission,
                                    String confirmMode, Boolean requireConfirm) {
    }

    /** 输入参数的结构化视图；业务工具与内置工具共用同一解析口径。 */
    public record ToolParameterView(String name, String type, boolean required,
                                    String description, List<String> enumValues) {
    }

    private static final ObjectMapper SCHEMA_MAPPER = new ObjectMapper();

    private static String normalizeSchema(String inputSchema) {
        return inputSchema == null || inputSchema.isBlank() ? "{}" : inputSchema;
    }

    private static List<ToolParameterView> parseParameters(String inputSchema) {
        try {
            JsonNode root = SCHEMA_MAPPER.readTree(normalizeSchema(inputSchema));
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
            LocalDateTime loadedAt = builtinToolRegistry.loadedAt();
            for (BuiltinTool tool : builtinToolRegistry.tools()) {
                if (matchesBuiltin(tool, kw)) {
                    rows.add(ToolView.ofBuiltin(tool, loadedAt));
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

    private static boolean matchesBuiltin(BuiltinTool tool, String keyword) {
        if (keyword.isEmpty()) {
            return true;
        }
        return containsIgnoreCase(tool.name(), keyword) || containsIgnoreCase(tool.description(), keyword);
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
