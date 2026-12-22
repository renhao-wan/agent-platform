package io.github.renhaowan.platform.agent.confirm;

import java.util.function.BooleanSupplier;

/**
 * 敏感操作人工确认：AgentRunner 在工具执行前挂起（CompletableFuture），
 * 前端携带 confirmToken 调 POST /api/v1/confirm 恢复；超时视为拒绝。
 * M2 为单实例内存实现（重启丢失待确认项，视为拒绝，语义安全）；多实例化时迁移到共享存储。
 */
public interface ConfirmManager {

    record PendingCall(long userId, String sessionKey, String toolName, String argumentsJson) {
    }

    String request(String sessionKey, long userId, String toolName, String argumentsJson);

    Boolean await(String token, int timeoutSeconds);

    /**
     * 等待确认结果；closed 为 true（客户端连接已断开）时立即按拒绝返回并清理挂起项，
     * 避免循环线程在没人能点确认的情况下空等到超时。
     */
    default Boolean await(String token, int timeoutSeconds, BooleanSupplier closed) {
        return await(token, timeoutSeconds);
    }

    boolean complete(String token, boolean approved);

    PendingCall pendingOf(String token);
}
