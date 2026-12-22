package io.github.renhaowan.platform.agent.auth.impl;

import io.github.renhaowan.platform.agent.auth.ApiClientService;
import io.github.renhaowan.platform.agent.auth.CallerAuthStrategy;
import org.springframework.stereotype.Component;

/** 飞书机器人入口的认证方式：由官方 SDK 长连接事件验签确认来源。 */
@Component
public class FeishuEventCallerAuthStrategy implements CallerAuthStrategy {

    @Override
    public String authType() {
        return ApiClientService.AUTH_FEISHU_EVENT;
    }

    @Override
    public String label() {
        return "飞书事件验签";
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
