package io.github.renhaowan.platform.agent.auth;

import io.github.renhaowan.platform.common.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 入站身份自助绑定公开接口（决策 22）：凭飞书下发的一次性绑定码访问，不走平台 JWT。 */
@Anonymous
@RequiredArgsConstructor
@RestController
@RequestMapping("/api/v1/identity-bind")
public class IdentityBindController {

    public record BindAccountRequest(@NotBlank(message = "用户名不能为空") String username,
                                     @NotBlank(message = "密码不能为空") String password) {
    }

    private final IdentityBindService identityBindService;

    @GetMapping("/{code}")
    public ApiResponse<IdentityBindService.BindCodeView> inspect(@PathVariable String code) {
        return ApiResponse.ok(identityBindService.inspect(code));
    }

    @PostMapping("/{code}")
    public ApiResponse<IdentityBindService.BindResult> bind(
            @PathVariable String code, @RequestBody @Valid BindAccountRequest request) {
        return ApiResponse.ok(identityBindService.bind(code, request.username(), request.password()));
    }
}
