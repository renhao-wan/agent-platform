package io.github.renhaowan.platform.agent.tool.builtin.impl;

import io.github.renhaowan.platform.agent.auth.UserPrincipal;
import io.github.renhaowan.platform.agent.tool.ToolGateway;
import io.github.renhaowan.platform.agent.tool.builtin.BuiltinTool;
import io.github.renhaowan.platform.agent.tool.builtin.BuiltinToolContext;
import io.github.renhaowan.platform.agent.tool.builtin.BuiltinToolResult;
import io.github.renhaowan.platform.common.PlatformToolNames;
import io.github.renhaowan.platform.gateway.credential.SourceConnectionService;
import io.github.renhaowan.platform.gateway.credential.entity.SourceConnection;
import io.github.renhaowan.platform.gateway.forward.identity.OutboundIdentityMode;
import io.github.renhaowan.platform.gateway.mapping.UserMappingService;
import io.github.renhaowan.platform.gateway.registry.SourceRegistryService;
import io.github.renhaowan.platform.gateway.registry.entity.ToolDefinition;
import io.github.renhaowan.platform.gateway.registry.entity.ToolSource;
import io.github.renhaowan.platform.gateway.usertoken.UserTokenService;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** 查看当前已接入的业务系统及当前用户在各系统的可用状态；不返回内部地址与凭证。 */
@Service
@RequiredArgsConstructor
public class ListMySystemsTool implements BuiltinTool {

    private static final String DESCRIPTION =
            "查看平台已接入的业务系统，以及当前用户在每个系统中的可用状态"
                    + "（是否可直接使用、是否需要账号映射或先绑定个人令牌）。"
                    + "用户问“有哪些系统、能用哪些后台、为什么某个系统用不了、怎么绑定”时调用。";

    private static final String INPUT_SCHEMA = """
            {"type":"object","properties":{}}""";

    private final SourceRegistryService sourceRegistry;
    private final SourceConnectionService connectionService;
    private final UserMappingService userMappingService;
    private final UserTokenService userTokenService;
    private final ToolGateway toolGateway;

    @Override
    public String name() {
        return PlatformToolNames.LIST_MY_SYSTEMS;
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
        return Set.of("业务系统", "后台系统", "接入系统", "系统列表", "哪些系统", "能用哪些",
                "能用什么", "绑定", "后台", "接入", "接了");
    }

    @Override
    public BuiltinToolResult execute(BuiltinToolContext context, String argumentsJson) {
        UserPrincipal principal = context == null ? null : context.principal();
        if (principal == null) {
            return BuiltinToolResult.error("当前没有可用的登录身份，无法查询业务系统。");
        }
        List<ToolSource> sources = sourceRegistry.listActive();
        if (sources == null || sources.isEmpty()) {
            return BuiltinToolResult.ok("当前没有接入任何业务系统。");
        }
        List<ToolDefinition> allTools = toolGateway.listTools();
        List<String> lines = new ArrayList<>();
        lines.add("当前已接入的业务系统（共 " + sources.size() + " 个）：");
        for (ToolSource source : sources) {
            String key = source.getSourceKey();
            List<ToolDefinition> sourceTools = allTools == null ? List.of()
                    : allTools.stream().filter(tool -> key.equals(tool.getSourceKey())).toList();
            long usable = sourceTools.stream().filter(tool -> {
                String required = tool.effectiveRequiredPermission();
                return required == null || required.isBlank() || principal.hasPermission(required);
            }).count();
            ConnectionResult access = accessStatus(key, principal);
            String detail;
            if (!access.ready()) {
                detail = access.message()
                        + (sourceTools.isEmpty() ? "" : "（已接入 " + sourceTools.size() + " 个工具）");
            } else if (sourceTools.isEmpty()) {
                detail = "已接入，暂无启用工具";
            } else if (usable == 0) {
                detail = "已接入，但当前账号没有可用的工具权限（共 " + sourceTools.size() + " 个工具）";
            } else {
                detail = "可直接使用（" + usable + "/" + sourceTools.size() + " 个工具可调用）";
            }
            lines.add("- " + key + "：" + detail);
        }
        return BuiltinToolResult.ok(String.join("\n", lines));
    }

    private ConnectionResult accessStatus(String sourceKey, UserPrincipal principal) {
        SourceConnection connection = connectionService.findConnection(sourceKey).orElse(null);
        if (connection == null) {
            return ConnectionResult.denied("接入配置不完整，请联系管理员");
        }
        OutboundIdentityMode mode = OutboundIdentityMode.from(connection.getIdentityMode()).orElse(null);
        if (mode == null) {
            return ConnectionResult.denied("接入配置不完整，请联系管理员");
        }
        return switch (mode) {
            case DELEGATION_HEADER -> userMappingService.findExternalUserId(sourceKey, principal.uid()).isPresent()
                    ? ConnectionResult.ok() : ConnectionResult.denied("未配置业务账号映射，请联系管理员开通");
            case SHARED_SERVICE_ACCOUNT -> ConnectionResult.ok();
            case PER_USER_TOKEN -> tokenStatus(sourceKey, principal.uid());
        };
    }

    private ConnectionResult tokenStatus(String sourceKey, Long userId) {
        UserTokenService.TokenStatus status = userTokenService.tokenStatus(sourceKey, userId);
        if (status == UserTokenService.TokenStatus.ACTIVE) {
            return ConnectionResult.ok();
        }
        if (status == UserTokenService.TokenStatus.INVALID) {
            return ConnectionResult.denied("个人令牌已失效，请私聊发送 /bind " + sourceKey + " 重新绑定");
        }
        return ConnectionResult.denied("尚未绑定个人令牌，请私聊发送 /bind " + sourceKey + " 获取绑定链接");
    }

    private record ConnectionResult(boolean ready, String message) {
        static ConnectionResult ok() {
            return new ConnectionResult(true, null);
        }

        static ConnectionResult denied(String message) {
            return new ConnectionResult(false, message);
        }
    }
}
