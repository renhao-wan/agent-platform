package io.github.renhaowan.platform.agent.auth;

import io.github.renhaowan.platform.common.ApiResponse;
import io.github.renhaowan.platform.common.PageQuery;
import io.github.renhaowan.platform.common.PageResult;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 入站身份绑定管理（admin:identities）：外部身份 ↔ 平台用户。
 * <p>
 * 未绑定的外部用户在交换接口会被拒绝并提示「请联系管理员绑定」，由管理员在这里完成绑定。
 */
@RequiredArgsConstructor
@RestController
@RequestMapping("/admin/identities")
@RequiresPermission("admin:identities")
public class IdentityAdminController {

    public record BindRequest(@NotNull(message = "userId 不能为空") Long userId) {
    }

    private final UserIdentityService userIdentityService;

    @GetMapping
    public ApiResponse<PageResult<UserIdentityService.IdentityView>> list(
            @RequestParam(required = false) String provider,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return ApiResponse.ok(userIdentityService.page(PageQuery.of(page, size), provider, keyword));
    }

    @PutMapping("/{provider}/{externalUserId}")
    public ApiResponse<UserIdentityService.IdentityView> bind(
            @PathVariable String provider, @PathVariable String externalUserId,
            @RequestBody @Valid BindRequest request) {
        return ApiResponse.ok(userIdentityService.bind(provider, externalUserId, request.userId()));
    }

    @DeleteMapping("/{provider}/{externalUserId}")
    public ResponseEntity<ApiResponse<Void>> unbind(
            @PathVariable String provider, @PathVariable String externalUserId) {
        if (!userIdentityService.unbind(provider, externalUserId)) {
            return ResponseEntity.status(404)
                    .body(ApiResponse.error(404, "绑定不存在：" + provider + "/" + externalUserId));
        }
        return ResponseEntity.ok(ApiResponse.ok());
    }
}
