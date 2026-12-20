package io.github.renhaowan.platform.feishu;

import java.util.Collection;

/**
 * 飞书卡片的事件消费者：流式正文卡片（plan/状态区 + 正文区）与独立确认卡片。
 * 实现类 {@link FeishuStreamingCardSession} 由 {@link FeishuCardService} 创建。
 */
public interface FeishuCardSession extends io.github.renhaowan.platform.agent.event.AgentEventListener {

    /** 对话结束（正常 done 或异常路径）时收尾：强制同步最终态并关闭流式模式；幂等。 */
    void finish();

    /** 本轮对话的 traceId（排障用）。 */
    String traceId();

    /** 本轮会话中发出的确认 token（收尾时清理）。 */
    Collection<String> confirmTokens();
}
