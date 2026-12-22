package io.github.renhaowan.platform.agent.tool.impl;

import io.github.renhaowan.platform.agent.tool.DynamicToolRegistry;
import io.github.renhaowan.platform.agent.tool.ToolGateway;
import io.github.renhaowan.platform.gateway.registry.ToolCatalogChangedEvent;
import io.github.renhaowan.platform.gateway.registry.entity.ToolDefinition;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/** DynamicToolRegistry 接口实现：工具清单整份缓存。 */
@Slf4j
@RequiredArgsConstructor
@Service
public class DynamicToolRegistryImpl implements DynamicToolRegistry {

    private static final long REFRESH_INTERVAL_MS = 5 * 60_000L;

    /** 刷新失败后的退避时间：数据库不可用时不每轮对话都串行重试，旧清单继续服务。 */
    private static final long RETRY_BACKOFF_MS = 30_000L;

    private final ToolGateway toolGateway;

    /** 清单与身份无关（角色差异在执行点判定），一份缓存即可。 */
    private volatile Bucket bucket = new Bucket(List.of(), Map.of(), 0L);

    @Override
    public List<ToolCallback> callbacks() {
        Bucket current = bucket;
        if (System.currentTimeMillis() >= current.nextAttemptAt()) {
            current = refresh(false);
        }
        return List.copyOf(current.callbacks());
    }

    @Override
    public boolean requireConfirm(String toolName) {
        // 只读已有缓存不触发刷新：AgentRunner 总是先 callbacks() 再进入循环，敏感标记与清单同源
        return bucket.confirmFlags().getOrDefault(toolName, false);
    }

    /** 契约对账/管理端治理变更提交后立即换清单；无事务的发布方（定时对账、配置种子）仍走 fallback。 */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onCatalogChanged(ToolCatalogChangedEvent event) {
        log.info("工具目录已由来源 {} 更新，立即刷新清单", event.sourceKey());
        refresh(true);
    }

    /**
     * 重拉清单并整体替换该桶（先构建后切换，失败保留旧数据——查库失败不影响在跑对话）。
     * <p>
     * 成功：5 分钟后才允许再次刷新；失败：沿用旧清单并退避 30 秒，避免数据库故障期间
     * 每次 callbacks() 都进入 synchronized 重试、把 agent-loop 线程池拖满。
     */
    private synchronized Bucket refresh(boolean force) {
        Bucket previous = bucket;
        long now = System.currentTimeMillis();
        if (!force && now < previous.nextAttemptAt()) {
            return previous;
        }
        try {
            List<ToolCallback> rebuilt = new ArrayList<>();
            Map<String, Boolean> flags = new ConcurrentHashMap<>();
            for (ToolDefinition tool : toolGateway.listTools()) {
                String name = tool.getName();
                boolean requireConfirm = tool.effectiveRequireConfirm();
                rebuilt.add(new GatewayToolCallback(tool));
                flags.put(name, requireConfirm);
            }
            log.info("tool registry refreshed: {} tools", rebuilt.size());
            Bucket refreshed = new Bucket(rebuilt, flags, now + REFRESH_INTERVAL_MS);
            bucket = refreshed;
            return refreshed;
        } catch (Exception e) {
            log.warn("tool registry refresh failed, keep previous and back off: {}", e.getMessage());
            Bucket backedOff = new Bucket(previous.callbacks(), previous.confirmFlags(), now + RETRY_BACKOFF_MS);
            bucket = backedOff;
            return backedOff;
        }
    }

    /** 缓存桶：回调清单 + 敏感标记 + 下次允许刷新的时间。 */
    private record Bucket(List<ToolCallback> callbacks, Map<String, Boolean> confirmFlags, long nextAttemptAt) {
    }

    /** schema 广告位；执行走 AgentRunner 手动通道，本类的 call() 永不执行工具。 */
    static class GatewayToolCallback implements ToolCallback {

        private final ToolDefinition tool;

        GatewayToolCallback(ToolDefinition tool) {
            this.tool = tool;
        }

        @Override
        public org.springframework.ai.tool.definition.ToolDefinition getToolDefinition() {
            return org.springframework.ai.tool.definition.ToolDefinition.builder()
                    .name(tool.getName())
                    .description(describe(tool))
                    .inputSchema(tool.getInputSchema() == null ? "{}" : tool.getInputSchema())
                    .build();
        }

        /**
         * 权限要求写进描述：模型据此知道"这个能力存在、但当前身份不够"，可先告知用户而非盲目尝试。
         */
        private static String describe(ToolDefinition tool) {
            String description = tool.getDescription() == null ? "" : tool.getDescription();
            String requiredPermission = tool.effectiveRequiredPermission();
            if (requiredPermission == null || requiredPermission.isBlank()) {
                return description;
            }
            return description + "（此操作需要 " + requiredPermission + " 权限）";
        }

        @Override
        public String call(String toolInput) {
            // 隐式执行在本项目被显式关闭（internalToolExecutionEnabled(false)），本方法不应被调用。
            // 这里不能委托网关：网关契约要求带用户身份，而 ToolCallback 没有身份参数；
            // 静默以 null 身份执行会绕过闸门 2。抛错比越权安全。
            throw new UnsupportedOperationException(
                    "tool execution is handled by AgentRunner; ToolCallback.call() must not be invoked");
        }
    }
}
