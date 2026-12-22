package io.github.renhaowan.platform.gateway.registry;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.renhaowan.platform.agent.auth.UserPrincipal;
import io.github.renhaowan.platform.gateway.credential.SourceConnectionService;
import io.github.renhaowan.platform.gateway.credential.entity.SourceConnection;
import io.github.renhaowan.platform.gateway.forward.GenericHttpForwarder;
import io.github.renhaowan.platform.gateway.mapping.UserMappingService;
import io.github.renhaowan.platform.gateway.registry.entity.ToolDefinition;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * 工具访问的唯一入口：清单组装 + 执行点鉴权 + 泛化转发。
 * <p>
 * 闸门 1（清单组装）：下发该网关<b>全部启用</b>工具，不按权限裁剪。权限要求写进工具描述，
 * 模型因此知道"这个能力存在、但当前身份不够"，被拒时能给出准确答复；若在这里就裁掉，
 * 模型只会答"我没有这个功能"，把权限问题说成能力问题。
 * <p>
 * 闸门 2（执行点 ★ 安全边界）：模型可能幻觉出不存在的工具名，也可能被提示注入诱导去调越权工具，
 * 因此执行前必须按<b>请求时从 RBAC 表加载的权限集合</b>再校验一次——校验依据是代码里的身份，
 * 不是模型说了什么，也不是客户端 token 里写的内容。
 * <p>
 * 两道闸门的共同约定：<b>拒绝一律以文本结果返回（isError=true），不抛异常</b>。
 * 这是 ReAct 循环能"看到失败并自己决定下一步"的前提，也是本项目的核心不变量之一。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ToolAccessService {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final ToolRegistryService registryService;
    private final GenericHttpForwarder forwarder;
    private final UserMappingService userMappingService;
    private final SourceConnectionService connectionService;

    /** 闸门 1：下发该网关全部启用工具。权限要求不在此处裁剪，改由工具描述向模型披露。 */
    public List<ToolDefinition> listForModel(String gatewayId) {
        return registryService.listEnabled(gatewayId);
    }

    /**
     * 只读授权预判：返回拒绝文本表示"执行必然失败"，empty 表示可以继续。
     * <p>
     * 供 ReAct 循环在<b>弹确认之前</b>使用：无权限用户不该先点一次注定失败的确认。
     * 预判只能跳过确认，不能替代 {@link #invoke} 里的执行点鉴权——模型幻觉或被注入后
     * 仍可能绕过预判直接调工具，真正的安全边界永远在执行点。
     */
    public Optional<String> denial(String gatewayId, UserPrincipal user, String name) {
        Optional<ToolDefinition> tool = registryService.find(gatewayId, name);
        if (tool.isEmpty()) {
            return Optional.of("unknown tool: " + name);
        }
        return permissionDenial(tool.get(), user);
    }

    /**
     * 权限判定：工具声明的权限码命中用户权限集合即放行；未声明权限的工具全员可用。
     */
    private static Optional<String> permissionDenial(ToolDefinition tool, UserPrincipal user) {
        String requiredPermission = tool.effectiveRequiredPermission();
        if (requiredPermission != null && !requiredPermission.isBlank()
                && (user == null || !user.hasPermission(requiredPermission))) {
            return Optional.of("权限不足：需要 " + requiredPermission + " 权限");
        }
        return Optional.empty();
    }

    /**
     * 闸门 2，通过后校验参数再泛化转发。任何失败都包装成可读文本回喂模型。
     * <p>
     * {@code user} 取自请求上下文：权限集合用于闸门 2 判定；转发身份按工具所属来源查
     * {@code user_mapping}，用业务系统自己的用户号填 {@code X-On-Behalf-Of-User}。
     * 查不到映射即 fail-closed——不退回平台 uid（同 id 只是演示期假设），循环不中断。
     */
    public ToolCallResult invoke(String gatewayId, UserPrincipal user, String name, String argsJson) {
        Optional<ToolDefinition> tool = registryService.find(gatewayId, name);
        if (tool.isEmpty()) {
            return new ToolCallResult(true, false, "unknown tool: " + name);
        }

        Optional<String> denial = permissionDenial(tool.get(), user);
        if (denial.isPresent()) {
            return new ToolCallResult(true, true, denial.get());
        }

        JsonNode arguments;
        try {
            arguments = (argsJson == null || argsJson.isBlank()) ? null : MAPPER.readTree(argsJson);
        } catch (Exception e) {
            // 参数不是合法 JSON：如实回喂，模型可自行修正后重试（自愈路径）
            return new ToolCallResult(true, false, "参数解析失败，需要合法 JSON 对象");
        }
        if (arguments != null && !arguments.isObject()) {
            return new ToolCallResult(true, false, "参数解析失败，需要合法 JSON 对象");
        }

        ToolInputSchema schema;
        try {
            schema = ToolInputSchema.parse(tool.get());
        } catch (IllegalArgumentException e) {
            log.warn("工具 {} 的契约参数定义无法解析：{}", name, e.getMessage());
            return new ToolCallResult(true, false, "工具参数定义无法解析，请联系管理员");
        }
        List<String> missing = schema.missingArguments(arguments, tool.get().getUrlTemplate());
        if (!missing.isEmpty()) {
            return new ToolCallResult(true, false,
                    "缺少必填参数：" + String.join("、", missing) + "，请补充后重试");
        }

        String sourceKey = tool.get().getSourceKey();
        if (sourceKey == null || sourceKey.isBlank()) {
            return new ToolCallResult(true, false, "未配置该业务系统账号映射，请联系管理员");
        }
        Optional<SourceConnection> connection = connectionService.findConnection(sourceKey);
        if (connection.isEmpty()) {
            return new ToolCallResult(true, false, "系统 " + sourceKey + " 未配置连接信息，请联系管理员");
        }
        String identityMode = connection.get().getIdentityMode();
        String onBehalfOfUserId = null;
        if (SourceConnectionService.IDENTITY_DELEGATION_HEADER.equals(identityMode)) {
            if (user == null) {
                return new ToolCallResult(true, false,
                        "未配置业务系统「" + sourceKey + "」的账号映射，请联系管理员");
            }
            Optional<String> externalUserId = userMappingService.findExternalUserId(sourceKey, user.uid());
            if (externalUserId.isEmpty() || externalUserId.get().isBlank()) {
                return new ToolCallResult(true, false,
                        "未配置业务系统「" + sourceKey + "」的账号映射，请联系管理员");
            }
            onBehalfOfUserId = externalUserId.get();
        } else if (SourceConnectionService.IDENTITY_SHARED_SERVICE_ACCOUNT.equals(identityMode)) {
            // 共享服务账号：后台只有单一身份，不查映射也不附代表用户头；平台侧授权与审计仍按平台用户
            onBehalfOfUserId = null;
        } else if (SourceConnectionService.IDENTITY_PER_USER_TOKEN.equals(identityMode)) {
            // 每用户令牌：不查映射、不附代表用户头；转发器按当前平台用户取个人令牌（缺失/失效 fail-closed）
            onBehalfOfUserId = null;
        } else {
            return new ToolCallResult(true, false, "系统 " + sourceKey + " 的身份模式未配置，请联系管理员");
        }

        Long userId = user == null ? null : user.uid();
        GenericHttpForwarder.ForwardResult result =
                forwarder.forward(tool.get(), arguments, onBehalfOfUserId, userId);
        if (result.success()) {
            return new ToolCallResult(false, false, result.body());
        }
        return new ToolCallResult(true, false,
                result.error() == null ? "tool execution failed" : result.error());
    }

    /** 调用结果：isError=true 时 text 是失败原因；denied=true 表示因权限不足被拒。 */
    public record ToolCallResult(boolean isError, boolean denied, String text) {
    }
}
