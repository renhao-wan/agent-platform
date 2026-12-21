package io.github.renhaowan.platform.agent.auth;

import io.github.renhaowan.platform.common.ApiResponse;
import io.github.renhaowan.platform.common.PageQuery;
import io.github.renhaowan.platform.common.PageResult;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 平台用户管理（管理后台，admin:console）：列表、创建、启停、改角色。
 * 对应待补项 A「新员工入职/离职」的人工维护入口；密码只在创建时设置，库内仅存 PBKDF2 摘要。
 */
@RequiredArgsConstructor
@RestController
@RequestMapping("/admin/users")
@RequiresPermission("admin:users")
public class UserAdminController {

    public record CreateUserRequest(
            @NotBlank(message = "用户名不能为空") String username,
            @NotBlank(message = "密码不能为空")
            @Size(min = 8, max = 128, message = "密码长度需在 8-128 字符之间") String password,
            @NotBlank(message = "角色不能为空") String role) {
    }

    public record RoleRequest(@NotBlank(message = "角色不能为空") String role) {
    }

    private final AppUserAdminService userAdminService;

    @GetMapping
    public ApiResponse<PageResult<AppUserAdminService.UserView>> list(
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String role,
            @RequestParam(required = false) Boolean enabled) {
        return ApiResponse.ok(userAdminService.page(PageQuery.of(page, size), keyword, role, enabled));
    }

    @PostMapping
    public ApiResponse<AppUserAdminService.UserView> create(@RequestBody @Valid CreateUserRequest request) {
        return ApiResponse.ok(userAdminService.create(
                new AppUserAdminService.CreateCommand(request.username(), request.password(), request.role())));
    }

    @PutMapping("/{id}/enabled")
    public ResponseEntity<ApiResponse<AppUserAdminService.UserView>> setEnabled(
            @PathVariable long id, @RequestParam boolean enabled) {
        long actorUid = currentUid();
        return userAdminService.setEnabled(id, enabled, actorUid)
                .map(view -> ResponseEntity.ok(ApiResponse.ok(view)))
                .orElseGet(() -> ResponseEntity.status(404).body(ApiResponse.error(404, "用户不存在：" + id)));
    }

    @PutMapping("/{id}/role")
    public ResponseEntity<ApiResponse<AppUserAdminService.UserView>> setRole(
            @PathVariable long id, @RequestBody @Valid RoleRequest request) {
        long actorUid = currentUid();
        return userAdminService.setRole(id, request.role(), actorUid)
                .map(view -> ResponseEntity.ok(ApiResponse.ok(view)))
                .orElseGet(() -> ResponseEntity.status(404).body(ApiResponse.error(404, "用户不存在：" + id)));
    }

    private static long currentUid() {
        UserPrincipal principal = UserContext.get();
        return principal == null ? -1L : principal.uid();
    }
}
