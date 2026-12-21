package io.github.renhaowan.platform.gateway.web;

import io.github.renhaowan.platform.agent.auth.RequiresPermission;
import io.github.renhaowan.platform.common.ApiResponse;
import io.github.renhaowan.platform.common.PageQuery;
import io.github.renhaowan.platform.common.PageResult;
import io.github.renhaowan.platform.gateway.usertoken.UserTokenService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理端个人令牌绑定查看与撤销（/admin/user-tokens，权限 admin:user-tokens）。
 * 管理员只可查看绑定状态/后台用户名并撤销，不能代录或查看令牌原文（不做管理员代录）。
 */
@RequiredArgsConstructor
@RestController
@RequestMapping("/admin/user-tokens")
@RequiresPermission("admin:user-tokens")
public class UserTokenAdminController {

    private final UserTokenService userTokenService;

    @GetMapping
    public ApiResponse<PageResult<UserTokenService.BindingView>> list(
            @RequestParam(required = false) String sourceKey,
            @RequestParam(required = false) Long userId,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return ApiResponse.ok(userTokenService.page(sourceKey, userId, PageQuery.of(page, size), keyword, status));
    }

    @DeleteMapping("/{sourceKey}/{userId}")
    public ResponseEntity<ApiResponse<Void>> revoke(@PathVariable String sourceKey,
                                                    @PathVariable Long userId) {
        if (!userTokenService.revoke(sourceKey, userId)) {
            return ResponseEntity.status(404)
                    .body(ApiResponse.error(404, "绑定不存在：" + sourceKey + " / " + userId));
        }
        return ResponseEntity.ok(ApiResponse.ok());
    }
}
