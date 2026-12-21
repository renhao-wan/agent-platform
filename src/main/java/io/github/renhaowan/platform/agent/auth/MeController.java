package io.github.renhaowan.platform.agent.auth;

import java.util.Set;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** 当前登录用户的角色与权限：登录即可访问，供管理后台在路由切换时刷新权限快照。 */
@RestController
public class MeController {

    public record MeView(long uid, String username, Set<String> roles, Set<String> permissions) {
    }

    @GetMapping("/api/v1/me")
    public MeView me() {
        UserPrincipal principal = UserContext.get();
        return new MeView(principal.uid(), principal.username(),
                principal.roles(), principal.permissions());
    }
}
