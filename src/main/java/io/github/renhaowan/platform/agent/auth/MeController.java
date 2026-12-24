package io.github.renhaowan.platform.agent.auth;

import io.github.renhaowan.platform.common.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 当前登录用户的角色与权限（登录即可访问，供管理后台在路由切换时刷新权限快照），
 * 以及本人修改密码。
 */
@RequiredArgsConstructor
@RestController
public class MeController {

    public record MeView(long uid, String username,
                         Set<String> platformRoles, Set<String> businessRoles,
                         Set<String> platformPermissions, Set<String> businessPermissions) {
    }

    public record ChangePasswordRequest(
            @NotBlank(message = "原密码不能为空") String oldPassword,
            @NotBlank(message = "新密码不能为空")
            @Size(min = 8, max = 128, message = "密码长度需在 8-128 字符之间") String newPassword) {
    }

    private final PasswordService passwordService;

    @GetMapping("/api/v1/me")
    public MeView me() {
        UserPrincipal principal = UserContext.get();
        return new MeView(principal.uid(), principal.username(),
                principal.platformRoles(), principal.businessRoles(),
                principal.platformPermissions(), principal.businessPermissions());
    }

    @PutMapping("/api/v1/me/password")
    public ApiResponse<Void> changePassword(@RequestBody @Valid ChangePasswordRequest request) {
        UserPrincipal principal = UserContext.get();
        passwordService.changeOwnPassword(principal.uid(), request.oldPassword(), request.newPassword());
        return ApiResponse.ok();
    }
}
