package io.github.renhaowan.platform.agent.auth;

import io.github.renhaowan.platform.common.ApiResponse;
import io.github.renhaowan.platform.common.PageQuery;
import io.github.renhaowan.platform.common.PageResult;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.util.List;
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
 * 角色与权限管理（管理端）：角色 CRUD、角色权限矩阵、权限目录、审计日志。
 * <p>权限码目录 = 平台内置（PlatformPermission）+ 业务契约/工具治理声明 + 已失效残留。
 */
@RestController
@RequestMapping("/admin/rbac")
@RequiresPermission("admin:rbac")
@RequiredArgsConstructor
public class RbacAdminController {

    public record PermissionsBody(Set<String> permissions) {
    }

    public record RoleCreateRequest(@NotBlank(message = "角色编码不能为空") String code,
                                    @NotBlank(message = "角色名称不能为空") String name,
                                    String description) {
    }

    public record RoleUpdateRequest(@NotBlank(message = "角色名称不能为空") String name,
                                    String description) {
    }

    private final RbacService rbacService;
    private final RbacAuditService auditService;

    @GetMapping("/roles")
    @RequiresPermission({"admin:rbac", "admin:users"})
    public ApiResponse<List<RbacService.RoleView>> roles() {
        return ApiResponse.ok(rbacService.listRoles());
    }

    @PostMapping("/roles")
    public ResponseEntity<ApiResponse<RbacService.RoleView>> createRole(
            @RequestBody @Valid RoleCreateRequest request) {
        try {
            return ResponseEntity.ok(ApiResponse.ok(rbacService.createRole(
                    new RbacService.RoleCommand(request.code(), request.name(), request.description()))));
        } catch (IllegalArgumentException e) {
            return error(e);
        }
    }

    @PutMapping("/roles/{code}")
    public ResponseEntity<ApiResponse<RbacService.RoleView>> updateRole(@PathVariable String code,
            @RequestBody @Valid RoleUpdateRequest request) {
        try {
            return ResponseEntity.ok(ApiResponse.ok(rbacService.updateRole(code,
                    new RbacService.RoleUpdateCommand(request.name(), request.description()))));
        } catch (IllegalArgumentException e) {
            return error(e);
        }
    }

    @DeleteMapping("/roles/{code}")
    public ResponseEntity<ApiResponse<Void>> deleteRole(@PathVariable String code) {
        try {
            rbacService.deleteRole(code);
            return ResponseEntity.ok(ApiResponse.ok());
        } catch (IllegalArgumentException e) {
            return error(e);
        }
    }

    @PutMapping("/roles/{code}/permissions")
    public ResponseEntity<ApiResponse<Void>> updatePermissions(@PathVariable String code,
                                                               @RequestBody PermissionsBody body) {
        try {
            rbacService.replacePermissions(code, body == null ? null : body.permissions());
        } catch (IllegalArgumentException e) {
            return error(e);
        }
        return ResponseEntity.ok(ApiResponse.ok());
    }

    @GetMapping("/permissions")
    public ApiResponse<RbacService.PermissionCatalogView> permissions() {
        return ApiResponse.ok(rbacService.permissionCatalog());
    }

    @GetMapping("/audit")
    @RequiresPermission("admin:audit")
    public ApiResponse<PageResult<RbacAuditService.AuditView>> audit(
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return ApiResponse.ok(auditService.page(PageQuery.of(page, size)));
    }

    private static <T> ResponseEntity<ApiResponse<T>> error(IllegalArgumentException e) {
        int status = e.getMessage() != null && e.getMessage().startsWith("角色不存在") ? 404 : 400;
        return ResponseEntity.status(status).body(ApiResponse.error(status, e.getMessage()));
    }
}
