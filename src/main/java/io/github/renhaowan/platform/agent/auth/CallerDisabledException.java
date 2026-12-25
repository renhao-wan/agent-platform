package io.github.renhaowan.platform.agent.auth;

/**
 * 调用方已停用（或不存在）：其对话入口不再受理新对话与确认操作，统一对外返回 503 服务暂不可用。
 * 它不影响登录、管理接口与角色权限——那些不校验调用方启停状态。
 */
public class CallerDisabledException extends RuntimeException {

    public CallerDisabledException(String clientId) {
        super("调用方已停用或不存在：" + clientId);
    }
}
