package io.github.renhaowan.platform.agent.auth;

import io.github.renhaowan.platform.common.ApiResponse;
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
import org.springframework.web.bind.annotation.RestController;

/**
 * 业务角色与工具权限（管理后台）：业务角色 CRUD、角色-工具权限矩阵、
 * 由工具生效权限动态汇总的业务权限目录。
 */
@RestController
@RequestMapping("/admin/business-roles")
@RequiresPermission("admin:tool-permissions")
@RequiredArgsConstructor
public class BusinessRoleAdminController {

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

    @GetMapping("/roles")
    public ApiResponse<List<RbacService.RoleView>> roles() {
        return ApiResponse.ok(rbacService.listBusinessRoles());
    }

    @PostMapping("/roles")
    public ResponseEntity<ApiResponse<RbacService.RoleView>> createRole(
            @RequestBody @Valid RoleCreateRequest request) {
        try {
            return ResponseEntity.ok(ApiResponse.ok(rbacService.createBusinessRole(
                    new RbacService.RoleCommand(request.code(), request.name(), request.description()))));
        } catch (IllegalArgumentException e) {
            return error(e);
        }
    }

    @PutMapping("/roles/{code}")
    public ResponseEntity<ApiResponse<RbacService.RoleView>> updateRole(@PathVariable String code,
            @RequestBody @Valid RoleUpdateRequest request) {
        try {
            return ResponseEntity.ok(ApiResponse.ok(rbacService.updateBusinessRole(code,
                    new RbacService.RoleUpdateCommand(request.name(), request.description()))));
        } catch (IllegalArgumentException e) {
            return error(e);
        }
    }

    @DeleteMapping("/roles/{code}")
    public ResponseEntity<ApiResponse<Void>> deleteRole(@PathVariable String code) {
        try {
            rbacService.deleteBusinessRole(code);
            return ResponseEntity.ok(ApiResponse.ok());
        } catch (IllegalArgumentException e) {
            return error(e);
        }
    }

    @PutMapping("/roles/{code}/permissions")
    public ResponseEntity<ApiResponse<Void>> updatePermissions(@PathVariable String code,
                                                               @RequestBody PermissionsBody body) {
        try {
            rbacService.replaceBusinessPermissions(code, body == null ? null : body.permissions());
        } catch (IllegalArgumentException e) {
            return error(e);
        }
        return ResponseEntity.ok(ApiResponse.ok());
    }

    @GetMapping("/permissions")
    public ApiResponse<RbacService.PermissionCatalogView> permissions() {
        return ApiResponse.ok(rbacService.businessPermissionCatalog());
    }

    private static <T> ResponseEntity<ApiResponse<T>> error(IllegalArgumentException e) {
        int status = e.getMessage() != null && e.getMessage().startsWith("角色不存在") ? 404 : 400;
        return ResponseEntity.status(status).body(ApiResponse.error(status, e.getMessage()));
    }
}
