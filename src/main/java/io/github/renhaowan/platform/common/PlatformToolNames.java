package io.github.renhaowan.platform.common;

import java.util.Set;

/**
 * 平台内置工具名：全部位于 {@code platform__} 命名空间，由 AgentRunner 本地执行，
 * 不经过业务契约注册。业务工具名同样带来源命名空间，不会与内置工具重名。
 */
public final class PlatformToolNames {

    public static final String NAMESPACE = "platform";

    public static final String RECALL_HISTORY = "platform__recall_history";
    public static final String GET_MY_CAPABILITIES = "platform__get_my_capabilities";
    public static final String LIST_MY_SYSTEMS = "platform__list_my_systems";
    public static final String GET_MY_TOKEN_USAGE = "platform__get_my_token_usage";

    public static final Set<String> RESERVED = Set.of(
            RECALL_HISTORY, GET_MY_CAPABILITIES, LIST_MY_SYSTEMS, GET_MY_TOKEN_USAGE);

    private PlatformToolNames() {
    }
}
