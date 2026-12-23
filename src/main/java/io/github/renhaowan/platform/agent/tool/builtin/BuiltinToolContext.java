package io.github.renhaowan.platform.agent.tool.builtin;

import io.github.renhaowan.platform.agent.auth.UserPrincipal;

/**
 * 内置工具的本次执行上下文：由 AgentRunner 显式传入当前会话与当前用户。
 * 内置工具不得从参数里接收用户标识或任意会话标识，避免跨用户查询。
 */
public record BuiltinToolContext(String sessionKey, UserPrincipal principal) {
}
