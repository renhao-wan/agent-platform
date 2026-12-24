package io.github.renhaowan.platform.agent.auth;

import io.github.renhaowan.platform.agent.auth.entity.AppUser;
import io.github.renhaowan.platform.agent.auth.mapper.AppUserMapper;
import io.github.renhaowan.platform.agent.memory.AgentSessionService;
import io.github.renhaowan.platform.common.ApiResponse;
import io.github.renhaowan.platform.common.PageQuery;
import io.github.renhaowan.platform.common.PageResult;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 调用方管理（admin:clients）：统一查看管理后台、飞书机器人与第三方调用方及其认证方式，
 * 支持新建调用方密钥认证的调用方、启停以及按调用方查会话与用量。
 * <p>
 * 调用方密钥只在创建响应里返回一次明文，库内只存摘要。
 */
@RequiredArgsConstructor
@RestController
@RequestMapping("/admin/clients")
@RequiresPermission("admin:clients")
public class ApiClientAdminController {

    public record CreateClientRequest(
            @NotBlank(message = "clientId 不能为空")
            @Pattern(regexp = "[A-Za-z0-9._-]{1,64}",
                    message = "clientId 只允许字母、数字、点、下划线和连字符，最长 64")
            String clientId,
            @NotBlank(message = "name 不能为空") String name) {
    }

    /** 管理端会话视图：附带平台用户名，避免前端只看到内部用户编号。 */
    public record ClientSessionResponse(String sessionKey, String title, Long userId, String username,
                                        String clientId, LocalDateTime createdAt) {
    }

    private final ApiClientService apiClientService;
    private final AgentSessionService sessionService;
    private final AppUserMapper userMapper;

    @GetMapping
    public ApiResponse<PageResult<ApiClientService.ClientView>> list(
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Boolean enabled) {
        return ApiResponse.ok(apiClientService.page(PageQuery.of(page, size), keyword, enabled));
    }

    @PostMapping
    public ApiResponse<ApiClientService.CreatedClient> create(@RequestBody @Valid CreateClientRequest request) {
        return ApiResponse.ok(apiClientService.create(request.clientId(), request.name()));
    }

    @PutMapping("/{clientId}/enabled")
    public ResponseEntity<ApiResponse<Void>> setEnabled(@PathVariable String clientId,
                                                        @RequestParam boolean enabled) {
        if (!apiClientService.setEnabled(clientId, enabled)) {
            return ResponseEntity.status(404)
                    .body(ApiResponse.error(404, "客户端不存在：" + clientId));
        }
        return ResponseEntity.ok(ApiResponse.ok());
    }

    @DeleteMapping("/{clientId}")
    public ResponseEntity<ApiResponse<Void>> delete(@PathVariable String clientId) {
        if (!apiClientService.delete(clientId)) {
            return ResponseEntity.status(404)
                    .body(ApiResponse.error(404, "客户端不存在：" + clientId));
        }
        return ResponseEntity.ok(ApiResponse.ok());
    }

    @GetMapping("/{clientId}/sessions")
    public ApiResponse<List<ClientSessionResponse>> sessions(@PathVariable String clientId) {
        List<AgentSessionService.ClientSessionView> rows = sessionService.listSessionsByClient(clientId);
        List<Long> userIds = rows.stream().map(AgentSessionService.ClientSessionView::userId)
                .filter(Objects::nonNull).distinct().toList();
        Map<Long, String> usernames = new HashMap<>();
        if (!userIds.isEmpty()) {
            for (AppUser user : userMapper.selectBatchIds(userIds)) {
                usernames.put(user.getId(), user.getUsername());
            }
        }
        return ApiResponse.ok(rows.stream()
                .map(row -> new ClientSessionResponse(row.sessionKey(), row.title(), row.userId(),
                        usernames.get(row.userId()), row.clientId(), row.createdAt()))
                .toList());
    }

    @GetMapping("/{clientId}/usage")
    public ApiResponse<AgentSessionService.UsageSummary> usage(@PathVariable String clientId) {
        return ApiResponse.ok(sessionService.usageOfClient(clientId));
    }

    @GetMapping("/{clientId}/usage/trend")
    public ApiResponse<AgentSessionService.UsageTrend> usageTrend(
            @PathVariable String clientId,
            @RequestParam(required = false, defaultValue = "14") Integer days) {
        return ApiResponse.ok(sessionService.usageTrendOfClient(clientId, days == null ? 14 : days));
    }

    @GetMapping("/usage/trend")
    public ApiResponse<AgentSessionService.UsageTrend> platformUsageTrend(
            @RequestParam(required = false, defaultValue = "14") Integer days) {
        return ApiResponse.ok(sessionService.platformUsageTrend(days == null ? 14 : days));
    }
}
