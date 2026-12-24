package io.github.renhaowan.platform.agent.auth;

import io.github.renhaowan.platform.common.ApiResponse;
import io.github.renhaowan.platform.common.PageQuery;
import io.github.renhaowan.platform.common.PageResult;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.Set;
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
 * 平台用户管理（管理后台，admin:users）：列表、创建、启停、分配平台角色与业务角色、重置密码。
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
            Set<String> platformRoles,
            Set<String> businessRoles) {
    }

    public record RolesRequest(Set<String> platformRoles, Set<String> businessRoles) {
    }

    public record PasswordResetRequest(
            @NotBlank(message = "密码不能为空")
            @Size(min = 8, max = 128, message = "密码长度需在 8-128 字符之间") String password) {
    }

    private final AppUserAdminService userAdminService;

    /** 用户列表同时供身份绑定页加载用户下拉（admin:identities），满足任一权限即可读取。 */
    @GetMapping
    @RequiresPermission({"admin:users", "admin:identities"})
    public ApiResponse<PageResult<AppUserAdminService.UserView>> list(
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String platformRole,
            @RequestParam(required = false) String businessRole,
            @RequestParam(required = false) Boolean enabled) {
        return ApiResponse.ok(userAdminService.page(PageQuery.of(page, size), keyword,
                platformRole, businessRole, enabled));
    }

    /** 用户管理页只需要角色编码/名称，单独提供接口，避免依赖角色管理页权限。 */
    @GetMapping("/role-options")
    public ApiResponse<AppUserAdminService.RoleOptions> roleOptions() {
        return ApiResponse.ok(userAdminService.roleOptions());
    }

    @PostMapping
    public ApiResponse<AppUserAdminService.UserView> create(@RequestBody @Valid CreateUserRequest request) {
        return ApiResponse.ok(userAdminService.create(
                new AppUserAdminService.CreateCommand(request.username(), request.password(),
                        request.platformRoles(), request.businessRoles())));
    }

    @PutMapping("/{id}/enabled")
    public ResponseEntity<ApiResponse<AppUserAdminService.UserView>> setEnabled(
            @PathVariable long id, @RequestParam boolean enabled) {
        long actorUid = currentUid();
        return userAdminService.setEnabled(id, enabled, actorUid)
                .map(view -> ResponseEntity.ok(ApiResponse.ok(view)))
                .orElseGet(() -> ResponseEntity.status(404).body(ApiResponse.error(404, "用户不存在：" + id)));
    }

    @PutMapping("/{id}/roles")
    public ResponseEntity<ApiResponse<AppUserAdminService.UserView>> setRoles(
            @PathVariable long id, @RequestBody RolesRequest request) {
        long actorUid = currentUid();
        return userAdminService.setRoles(id,
                        request == null ? null : request.platformRoles(),
                        request == null ? null : request.businessRoles(), actorUid)
                .map(view -> ResponseEntity.ok(ApiResponse.ok(view)))
                .orElseGet(() -> ResponseEntity.status(404).body(ApiResponse.error(404, "用户不存在：" + id)));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<ApiResponse<Void>> delete(@PathVariable long id) {
        if (!userAdminService.delete(id, currentUid())) {
            return ResponseEntity.status(404).body(ApiResponse.error(404, "用户不存在：" + id));
        }
        return ResponseEntity.ok(ApiResponse.ok());
    }

    @PutMapping("/{id}/password")
    public ResponseEntity<ApiResponse<AppUserAdminService.UserView>> resetPassword(
            @PathVariable long id, @RequestBody @Valid PasswordResetRequest request) {
        long actorUid = currentUid();
        return userAdminService.resetPassword(id, request.password(), actorUid)
                .map(view -> ResponseEntity.ok(ApiResponse.ok(view)))
                .orElseGet(() -> ResponseEntity.status(404).body(ApiResponse.error(404, "用户不存在：" + id)));
    }

    private static long currentUid() {
        UserPrincipal principal = UserContext.get();
        return principal == null ? -1L : principal.uid();
    }
}
