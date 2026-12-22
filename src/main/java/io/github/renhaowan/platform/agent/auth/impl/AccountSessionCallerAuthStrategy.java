package io.github.renhaowan.platform.agent.auth.impl;

import io.github.renhaowan.platform.agent.auth.ApiClientService;
import io.github.renhaowan.platform.agent.auth.CallerAuthStrategy;
import org.springframework.stereotype.Component;

/** 管理后台入口的认证方式：管理员使用平台账号登录，认证发生在登录接口。 */
@Component
public class AccountSessionCallerAuthStrategy implements CallerAuthStrategy {

    @Override
    public String authType() {
        return ApiClientService.AUTH_ACCOUNT_SESSION;
    }

    @Override
    public String label() {
        return "平台账号登录";
    }

    @Override
    public boolean secretCredential() {
        return false;
    }

    @Override
    public boolean manuallyToggleable() {
        return false;
    }
}
