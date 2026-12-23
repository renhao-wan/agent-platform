package io.github.renhaowan.platform.agent.tool.builtin.impl;

import io.github.renhaowan.platform.agent.auth.RbacService;
import io.github.renhaowan.platform.agent.auth.UserPrincipal;
import io.github.renhaowan.platform.agent.tool.ToolGateway;
import io.github.renhaowan.platform.agent.tool.builtin.BuiltinTool;
import io.github.renhaowan.platform.agent.tool.builtin.BuiltinToolContext;
import io.github.renhaowan.platform.agent.tool.builtin.BuiltinToolResult;
import io.github.renhaowan.platform.common.PlatformToolNames;
import io.github.renhaowan.platform.gateway.registry.entity.ToolDefinition;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** 查看当前用户的平台角色、权限与业务工具可用情况；只读、只看本人。 */
@Service
@RequiredArgsConstructor
public class GetMyCapabilitiesTool implements BuiltinTool {

    private static final String DESCRIPTION =
            "查看当前登录用户的平台角色、已有权限，以及已接入业务工具中哪些可以直接调用、哪些还需要额外权限。"
                    + "用户问“我能做什么、我有什么权限、为什么某个功能用不了”时调用；仅返回当前用户自己的信息。";

    private static final String INPUT_SCHEMA = """
            {"type":"object","properties":{}}""";

    private static final int DESCRIPTION_LIMIT = 60;

    private final RbacService rbacService;
    private final ToolGateway toolGateway;

    @Override
    public String name() {
        return PlatformToolNames.GET_MY_CAPABILITIES;
    }

    @Override
    public String description() {
        return DESCRIPTION;
    }

    @Override
    public String inputSchema() {
        return INPUT_SCHEMA;
    }

    @Override
    public Set<String> selectionKeywords() {
        return Set.of("能力", "权限", "角色", "身份", "能做什么", "会什么", "可用工具", "功能");
    }

    @Override
    public BuiltinToolResult execute(BuiltinToolContext context, String argumentsJson) {
        UserPrincipal principal = context == null ? null : context.principal();
        if (principal == null) {
            return BuiltinToolResult.error("当前没有可用的登录身份，无法查询平台能力。");
        }
        List<String> lines = new ArrayList<>();
        lines.add("平台账号：" + principal.username() + "（调用入口：" + principal.clientId() + "）");
        lines.add("角色：" + rolesText(principal));
        appendPermissions(lines, principal);
        appendTools(lines, principal);
        return BuiltinToolResult.ok(String.join("\n", lines));
    }

    private String rolesText(UserPrincipal principal) {
        if (principal.roles().isEmpty()) {
            return "无";
        }
        Map<String, String> names = new LinkedHashMap<>();
        for (RbacService.RoleView role : rbacService.listRoles()) {
            names.put(role.code(), role.name());
        }
        return principal.roles().stream()
                .sorted(Comparator.naturalOrder())
                .map(code -> {
                    String name = names.get(code);
                    return name == null || name.isBlank() ? code : name + "（" + code + "）";
                })
                .reduce((a, b) -> a + "、" + b)
                .orElse("无");
    }

    private void appendPermissions(List<String> lines, UserPrincipal principal) {
        List<String> items = new ArrayList<>();
        for (RbacService.PermissionGroup group : rbacService.permissionCatalog().groups()) {
            if ("stale".equals(group.key())) {
                continue;
            }
            for (RbacService.PermissionItem item : group.permissions()) {
                if (item.stale() || !principal.hasPermission(item.code())) {
                    continue;
                }
                StringBuilder text = new StringBuilder("  - ").append(group.title()).append("：");
                text.append(item.name() == null || item.name().isBlank()
                        ? item.code() : item.name() + "（" + item.code() + "）");
                if (item.description() != null && !item.description().isBlank()) {
                    text.append(" — ").append(brief(item.description()));
                }
                items.add(text.toString());
            }
        }
        if (items.isEmpty()) {
            lines.add("已有权限：无");
            return;
        }
        lines.add("已有权限：");
        lines.addAll(items);
    }

    private void appendTools(List<String> lines, UserPrincipal principal) {
        List<ToolDefinition> tools = toolGateway.listTools();
        List<String> usable = new ArrayList<>();
        List<String> needPermission = new ArrayList<>();
        for (ToolDefinition tool : tools == null ? List.<ToolDefinition>of() : tools) {
            String required = tool.effectiveRequiredPermission();
            boolean allowed = required == null || required.isBlank() || principal.hasPermission(required);
            String line = "  - " + tool.getName()
                    + (tool.getDescription() == null || tool.getDescription().isBlank()
                    ? "" : "：" + brief(tool.getDescription()));
            if (allowed) {
                usable.add(line);
            } else {
                needPermission.add("  - " + tool.getName() + "（需要 " + required + "）："
                        + (tool.getDescription() == null ? "" : brief(tool.getDescription())));
            }
        }
        lines.add("可直接调用的业务工具（" + usable.size() + " 个）：");
        lines.addAll(usable.isEmpty() ? List.of("  无") : usable);
        if (!needPermission.isEmpty()) {
            lines.add("需要额外权限的业务工具（" + needPermission.size() + " 个）：");
            lines.addAll(needPermission);
        }
    }

    private static String brief(String text) {
        String flat = text.replaceAll("\\s+", " ").trim();
        return flat.length() <= DESCRIPTION_LIMIT ? flat : flat.substring(0, DESCRIPTION_LIMIT) + "…";
    }
}
