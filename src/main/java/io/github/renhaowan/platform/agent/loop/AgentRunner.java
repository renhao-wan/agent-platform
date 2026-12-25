package io.github.renhaowan.platform.agent.loop;

import io.github.renhaowan.platform.agent.AgentProperties;
import io.github.renhaowan.platform.agent.auth.UserPrincipal;
import io.github.renhaowan.platform.agent.confirm.ConfirmManager;
import io.github.renhaowan.platform.agent.context.ContextTrimmer;
import io.github.renhaowan.platform.agent.event.AgentEventListener;
import io.github.renhaowan.platform.agent.memory.AgentSessionService;
import io.github.renhaowan.platform.agent.memory.entity.ChatMessage;
import io.github.renhaowan.platform.agent.memory.TokenRecorder;
import io.github.renhaowan.platform.agent.tool.ToolCatalogService;
import io.github.renhaowan.platform.agent.tool.ToolGateway;
import io.github.renhaowan.platform.agent.tool.ToolOrigin;
import io.github.renhaowan.platform.agent.tool.ToolSelectionService;
import io.github.renhaowan.platform.agent.tool.builtin.BuiltinToolContext;
import io.github.renhaowan.platform.agent.tool.builtin.BuiltinToolRegistry;
import io.github.renhaowan.platform.agent.tool.builtin.BuiltinToolResult;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.stereotype.Service;

/**
 * ReAct 显式循环（规划 → 工具执行 → 观察 → 反思 → 回答）。
 * 与 OpenAiPlanner 的隐式执行相反，这里每一步都被显式驱动：
 * SSE 分阶段事件、敏感操作确认挂起、步数上限、轨迹落库全部发生在循环内。
 */
@RequiredArgsConstructor
@Service
public class AgentRunner {

    private static final String SYSTEM_PROMPT = loadPrompt();
    /** 工具参数按审计用途落库，超长截断，避免大请求体撑爆消息表。 */
    private static final int MAX_TOOL_ARGUMENTS_CHARS = 2000;

    private final Planner planner;
    private final ToolSelectionService toolSelectionService;
    private final ToolCatalogService toolCatalog;
    private final ToolGateway toolGateway;
    private final BuiltinToolRegistry builtinToolRegistry;
    private final AgentSessionService sessionService;
    private final ContextTrimmer contextTrimmer;
    private final ConfirmManager confirmManager;
    private final TokenRecorder tokenRecorder;
    private final AgentProperties properties;
    private final MeterRegistry meterRegistry;

    /**
     * ReAct 主循环（全项目核心流程）：
     * <ol>
     *   <li>载入历史（裁剪后）-> 追加本轮用户输入；</li>
     *   <li>每轮 Planner.decide 拿模型决策：无 toolCalls 即回答并结束；
     *       有 toolCalls 则逐个执行——敏感工具先经 ConfirmManager 挂起等用户确认；</li>
     *   <li>工具执行经 ToolGateway 进程内调用工具层（工具层再转发到业务系统）；
     *       执行结果与"用户拒绝"都作为观察回填，模型据此决定下一步；</li>
     *   <li>ToolResponseMessage 必须与带 toolCalls 的 AssistantMessage 成对回填，
     *       否则模型无法看到执行结果（Spring AI 的消息配对约定）。</li>
     * </ol>
     * 失败语义：工具报错/用户拒绝/步数超限都不抛异常——或转述或熔断，对话永不因单点失败中断。
     *
     * @param principal 当前会话用户身份（uid/role）——ThreadLocal 不跨线程池，
     *                  由 ChatController 在 HTTP 线程显式取出传入，驱动执行点鉴权
     */
    public void run(String sessionKey, String userText, AgentEventListener events, UserPrincipal principal) {
        long turnStartedAt = System.nanoTime();
        String turnResult = "error";
        try {
            turnResult = runLoop(sessionKey, userText, events, principal);
        } finally {
            meterRegistry.counter("platform.chat.turns", "result", turnResult).increment();
            meterRegistry.timer("platform.chat.duration", "result", turnResult)
                    .record(Duration.ofNanos(System.nanoTime() - turnStartedAt));
        }
    }

    /** @return 本轮结束原因，用作指标标签：answer / empty_output / max_steps / client_closed（异常抛出时记 error） */
    private String runLoop(String sessionKey, String userText, AgentEventListener events, UserPrincipal principal) {
        List<Message> history = new ArrayList<>();
        history.add(new SystemMessage(resolveSystemPrompt()));
        for (ChatMessage message : sessionService.loadHistory(sessionKey)) {
            history.add(toSpringMessage(message));
        }
        history.add(new UserMessage(userText));
        sessionService.appendMessage(sessionKey, ChatMessage.ROLE_USER, userText, null, null);

        ContextTrimmer.TrimResult trim = contextTrimmer.trim(history);
        history = new ArrayList<>(trim.messages());
        if (trim.trimmed() && trim.summary() != null) {
            sessionService.saveCheckpoint(sessionKey, trim.summary());
        }

        // 工具选择暂统一全量下发；后续选择策略只替换工具选择服务，不影响循环与执行边界
        List<ToolCallback> tools = toolSelectionService.select(userText);

        long startedAt = System.nanoTime();
        int steps = 0;
        int promptTokens = 0;
        int completionTokens = 0;
        String model = planner.modelName();
        if (model == null || model.isBlank()) {
            model = "unknown";
        }

        for (int step = 0; step < properties.getMaxSteps(); step++) {
            // 连接已断开时不再继续调用模型：结果已无人接收，继续跑只会占住 loop 线程
            if (events.isClosed()) {
                return "client_closed";
            }
            long llmStartedAt = System.nanoTime();
            ChatResponse response;
            try {
                response = planner.decide(history, tools, events::answerDelta);
            } catch (RuntimeException e) {
                recordLlmCall(model, "failure", System.nanoTime() - llmStartedAt);
                throw e;
            }
            recordLlmCall(model, "success", System.nanoTime() - llmStartedAt);
            steps++;
            var usage = response.getMetadata() == null ? null : response.getMetadata().getUsage();
            int prompt = usage == null ? 0 : usage.getPromptTokens();
            int completion = usage == null ? 0 : usage.getCompletionTokens();
            promptTokens += prompt;
            completionTokens += completion;
            tokenRecorder.record(sessionKey, principal == null ? null : principal.clientId(),
                    "decide", model, prompt, completion);

            AssistantMessage output = response.getResult() == null ? null : response.getResult().getOutput();
            if (output == null) {
                events.error("model returned empty response");
                events.done(steps, elapsedMs(startedAt), promptTokens, completionTokens);
                return "empty_output";
            }

            if (!output.hasToolCalls()) {
                String answer = output.getText() == null ? "" : output.getText();
                events.answer(answer);
                sessionService.appendMessage(sessionKey, ChatMessage.ROLE_ASSISTANT, answer, null, null);
                events.done(steps, elapsedMs(startedAt), promptTokens, completionTokens);
                return "answer";
            }

            List<AssistantMessage.ToolCall> calls = output.getToolCalls();
            if (step == 0) {
                events.plan(calls.stream().map(AssistantMessage.ToolCall::name).toList());
            }
            history.add(output);

            List<ToolResponseMessage.ToolResponse> responses = new ArrayList<>();
            for (AssistantMessage.ToolCall call : calls) {
                responses.add(executeToolCall(sessionKey, call, events, principal));
            }
            history.add(ToolResponseMessage.builder().responses(responses).build());
        }

        events.error("已达最大推理步数 " + properties.getMaxSteps() + "，对话终止");
        events.done(steps, elapsedMs(startedAt), promptTokens, completionTokens);
        return "max_steps";
    }

    /**
     * 执行单个工具调用并回填观察：权限预判 → 敏感确认 → 本地历史工具或网关转发。
     * 所有分支都先发 toolCall 再发 toolResult，保持前端可观察轨迹一致。
     */
    private ToolResponseMessage.ToolResponse executeToolCall(String sessionKey,
                                                             AssistantMessage.ToolCall call,
                                                             AgentEventListener events,
                                                             UserPrincipal principal) {
        String argumentsJson = call.arguments() == null ? "{}" : call.arguments();
        boolean requireConfirm = toolCatalog.requireConfirm(call.name());
        // 先做只读角色预判：无权限用户不该先点一次注定失败的确认。
        // 预判只决定"是否弹确认"，真正的边界仍是执行点的闸门 2。
        String denial = requireConfirm ? toolGateway.denial(call.name(), principal).orElse(null) : null;

        String resultText;
        if (denial != null) {
            events.toolCall(call.name(), argumentsJson);
            resultText = denial;
            events.toolResult(call.name(), summarize(resultText), true, true);
        } else if (requireConfirm && !awaitApproval(sessionKey, call, events, principal)) {
            // 与权限不足分支保持同样的可观察轨迹：前端不应跳过"已拒绝"这一步
            events.toolCall(call.name(), argumentsJson);
            resultText = "用户拒绝了该操作";
            events.toolResult(call.name(), summarize(resultText), true, false);
        } else if (toolCatalog.find(call.name()).map(d -> d.origin() == ToolOrigin.BUILTIN).orElse(false)) {
            // 平台内置工具本地执行：不进网关、无确认/角色闸门（只读平台自身且限定当前用户/会话）
            events.toolCall(call.name(), argumentsJson);
            BuiltinToolResult result = builtinToolRegistry.execute(call.name(),
                    new BuiltinToolContext(sessionKey, principal), call.arguments());
            resultText = result.text();
            events.toolResult(call.name(), summarize(resultText), result.isError(), false);
        } else {
            events.toolCall(call.name(), argumentsJson);
            // 用户身份随调用下穿工具层：闸门 2（执行点鉴权）在那里校验 required_permission
            ToolGateway.ToolOutcome outcome =
                    toolGateway.callToolWithStatus(call.name(), call.arguments(), principal);
            resultText = outcome.text();
            events.toolResult(call.name(), summarize(resultText), outcome.isError(), outcome.denied());
        }
        sessionService.appendMessage(sessionKey, ChatMessage.ROLE_TOOL, resultText, call.name(),
                truncateArguments(call.arguments()));
        return new ToolResponseMessage.ToolResponse(call.id(), call.name(), resultText);
    }

    private boolean awaitApproval(String sessionKey, AssistantMessage.ToolCall call,
                                  AgentEventListener events, UserPrincipal principal) {
        if (events.isClosed()) {
            // 连接已断开：没人能点确认，按拒绝处理，避免线程空等超时
            return false;
        }
        String token = confirmManager.request(sessionKey, principal.uid(),
                call.name(), call.arguments());
        events.confirmRequest(token, "即将执行敏感操作：" + call.name() + "，请确认");
        return Boolean.TRUE.equals(confirmManager.await(token,
                properties.getConfirmTimeoutSeconds(), events::isClosed));
    }

    private void recordLlmCall(String model, String result, long elapsedNanos) {
        meterRegistry.counter("platform.llm.calls", "model", model, "result", result).increment();
        meterRegistry.timer("platform.llm.duration", "model", model, "result", result)
                .record(Duration.ofNanos(elapsedNanos));
    }

    private static long elapsedMs(long startedAt) {
        return (System.nanoTime() - startedAt) / 1_000_000;
    }

    private static String truncateArguments(String arguments) {
        if (arguments == null || arguments.length() <= MAX_TOOL_ARGUMENTS_CHARS) {
            return arguments;
        }
        return arguments.substring(0, MAX_TOOL_ARGUMENTS_CHARS) + "…[truncated]";
    }

    private String resolveSystemPrompt() {
        java.time.LocalDate today = java.time.LocalDate.now();
        String weekday = switch (today.getDayOfWeek()) {
            case MONDAY -> "一";
            case TUESDAY -> "二";
            case WEDNESDAY -> "三";
            case THURSDAY -> "四";
            case FRIDAY -> "五";
            case SATURDAY -> "六";
            case SUNDAY -> "日";
        };
        return SYSTEM_PROMPT
                .replace("{{CURRENT_DATE}}", today.toString())
                .replace("{{CURRENT_WEEKDAY}}", weekday);
    }

    private String summarize(String resultText) {
        String flat = resultText.replaceAll("\\s+", " ").trim();
        return flat.length() <= 120 ? flat : flat.substring(0, 120) + "…";
    }

    private Message toSpringMessage(ChatMessage message) {
        return switch (message.getRole()) {
            case ChatMessage.ROLE_USER -> new UserMessage(message.getContent());
            case ChatMessage.ROLE_ASSISTANT -> new AssistantMessage(message.getContent());
            default -> new SystemMessage("工具 " + message.getToolName() + " 结果：" + message.getContent());
        };
    }

    private static String loadPrompt() {
        try {
            return new String(AgentRunner.class.getResourceAsStream("/prompts/system.md")
                    .readAllBytes(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException("system prompt missing", e);
        }
    }
}
