package io.github.renhaowan.platform.gateway.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.renhaowan.platform.agent.AgentProperties;
import io.github.renhaowan.platform.agent.auth.RequiresPermission;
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
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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
 * 工具目录与管理员治理（管理端）。
 * <p>
 * 接口事实由契约对账写入，没有手工导入入口；管理员在这里决定启用哪些工具、
 * 需要什么权限、哪些操作需要人工确认。治理策略独立存储，契约同步不会覆盖。
 */
@RequiredArgsConstructor
@RestController
@RequestMapping("/admin")
@RequiresPermission("admin:tools")
public class ProtocolAdminController {

    public record ToolView(Long id, String name, String description, String httpMethod,
                           String urlTemplate, boolean requireConfirm, String requiredPermission,
                           boolean contractRequireConfirm, String contractRequiredPermission,
                           boolean permissionOverridden, boolean confirmOverridden,
                           String sourceKey, String contractHash,
                           boolean present, boolean enabled, LocalDateTime updatedAt) {

        public static ToolView of(ToolDefinition t) {
            return new ToolView(t.getId(), t.getName(), t.getDescription(),
                    t.getHttpMethod(), t.getUrlTemplate(),
                    t.effectiveRequireConfirm(), t.effectiveRequiredPermission(),
                    t.getContractRequireConfirm() != null && t.getContractRequireConfirm() == 1,
                    t.getContractRequiredPermission(),
                    t.getPermissionOverridden() != null && t.getPermissionOverridden() == 1,
                    t.getConfirmOverridden() != null && t.getConfirmOverridden() == 1,
                    t.getSourceKey(), t.getContractHash(),
                    t.getPresent() == null || t.getPresent() == 1,
                    t.getEnabled() != null && t.getEnabled() == 1,
                    t.getUpdatedAt());
        }
    }

    public record ToolPolicyRequest(Boolean enabled, String permissionMode, String requiredPermission,
                                    String confirmMode, Boolean requireConfirm) {
    }

    /** 平台内置工具只读视图：来自代码注册表，不参与契约同步与管理员治理。 */
    public record BuiltinToolView(String name, String description, String inputSchema,
                                  List<String> selectionKeywords,
                                  List<BuiltinParameterView> parameters) {

        public static BuiltinToolView of(BuiltinTool tool) {
            List<String> keywords = tool.selectionKeywords() == null ? List.of()
                    : tool.selectionKeywords().stream().sorted().toList();
            return new BuiltinToolView(tool.name(), tool.description(), tool.inputSchema(),
                    keywords, parseParameters(tool.inputSchema()));
        }
    }

    public record BuiltinParameterView(String name, String type, boolean required,
                                       String description, List<String> enumValues) {
    }

    private static final ObjectMapper SCHEMA_MAPPER = new ObjectMapper();

    private static List<BuiltinParameterView> parseParameters(String inputSchema) {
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
            List<BuiltinParameterView> parameters = new ArrayList<>();
            properties.fields().forEachRemaining(entry -> {
                JsonNode definition = entry.getValue();
                List<String> enumValues = new ArrayList<>();
                JsonNode enumNode = definition.path("enum");
                if (enumNode.isArray()) {
                    enumNode.forEach(value -> enumValues.add(value.asText()));
                }
                parameters.add(new BuiltinParameterView(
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

    /** gatewayId 可选：管理台只有一个运行时网关，缺省取当前配置。 */
    @GetMapping("/tools")
    public ApiResponse<PageResult<ToolView>> listTools(
            @RequestParam(required = false) String gatewayId,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String sourceKey,
            @RequestParam(required = false) String state) {
        String scope = gatewayId == null || gatewayId.isBlank()
                ? agentProperties.getGatewayId()
                : gatewayId;
        return ApiResponse.ok(registryService.pageAll(scope, PageQuery.of(page, size), keyword, sourceKey, state)
                .map(ToolView::of));
    }

    /** 平台内置工具只读目录：支持关键字过滤与分页；不提供启停、删除或治理编辑。 */
    @GetMapping("/tools/builtin")
    public ApiResponse<PageResult<BuiltinToolView>> listBuiltinTools(
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size,
            @RequestParam(required = false) String keyword) {
        PageQuery pageQuery = PageQuery.of(page, size);
        String kw = QueryKeywords.normalized(keyword).toLowerCase(Locale.ROOT);
        List<BuiltinToolView> all = builtinToolRegistry.tools().stream()
                .map(BuiltinToolView::of)
                .filter(tool -> matches(tool, kw))
                .toList();
        int from = (int) Math.min(pageQuery.offset(), all.size());
        int to = Math.min(from + pageQuery.size(), all.size());
        return ApiResponse.ok(PageResult.of(all.subList(from, to), all.size(), pageQuery));
    }

    private static boolean matches(BuiltinToolView tool, String keyword) {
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
