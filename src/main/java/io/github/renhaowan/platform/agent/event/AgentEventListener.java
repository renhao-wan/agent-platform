package io.github.renhaowan.platform.agent.event;

import java.util.List;

/**
 * 一次对话的事件消费者接口：ReAct 循环只面向它发事件，不关心下游是 SSE（控制台）
 * 还是飞书流式卡片。控制台 {@code AgentEventEmitter} 与飞书适配器都实现本接口，
 * 因此两个入口共用同一个循环与调度，不需要进程内自环 HTTP。
 */
public interface AgentEventListener {

    void session(String sessionKey);

    void plan(List<String> steps);

    void toolCall(String tool, String argumentsJson);

    void toolResult(String tool, String summary);

    /** 带结构化状态的工具结果：isError=失败，denied=权限不足被拒。默认委托旧方法，飞书等消费者可忽略。 */
    default void toolResult(String tool, String summary, boolean isError, boolean denied) {
        toolResult(tool, summary);
    }

    /** 敏感操作确认请求：消费者负责展示确认入口，并把结果提交给 ConfirmManager。 */
    void confirmRequest(String token, String message);

    /** 模型正文增量（流式输出）：同一轮可多次到达；最终回答以 {@link #answer(String)} 定稿为准。 */
    void answerDelta(String delta);

    void answer(String content);

    void error(String message);

    void done();

    void done(int steps, long elapsedMs, int promptTokens, int completionTokens);

    /** 下游是否已断开（浏览器关闭 SSE 等）；为 true 时循环尽早结束，不再继续调用模型。 */
    boolean isClosed();
}
