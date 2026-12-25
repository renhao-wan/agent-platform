package io.github.renhaowan.platform.agent.loop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import io.github.renhaowan.platform.agent.AgentProperties;
import io.github.renhaowan.platform.agent.auth.UserPrincipal;
import io.github.renhaowan.platform.agent.confirm.ConfirmManager;
import io.github.renhaowan.platform.agent.confirm.impl.ConfirmManagerImpl;
import io.github.renhaowan.platform.agent.context.impl.ContextTrimmerImpl;
import io.github.renhaowan.platform.agent.memory.AgentSessionService;
import io.github.renhaowan.platform.agent.memory.entity.ChatMessage;
import io.github.renhaowan.platform.agent.memory.impl.HistoryRecallTool;
import io.github.renhaowan.platform.agent.memory.mapper.CheckpointMapper;
import io.github.renhaowan.platform.agent.memory.mapper.ChatMessageMapper;
import io.github.renhaowan.platform.agent.memory.TokenRecorder;
import io.github.renhaowan.platform.agent.sse.AgentEventEmitter;
import io.github.renhaowan.platform.agent.tool.DynamicToolRegistry;
import io.github.renhaowan.platform.agent.tool.ToolCatalogService;
import io.github.renhaowan.platform.agent.tool.ToolGateway;
import io.github.renhaowan.platform.agent.tool.ToolSelectionService;
import io.github.renhaowan.platform.agent.tool.builtin.BuiltinTool;
import io.github.renhaowan.platform.agent.tool.builtin.impl.BuiltinToolRegistryImpl;
import io.github.renhaowan.platform.agent.tool.impl.DefaultToolCatalogService;
import io.github.renhaowan.platform.agent.tool.impl.DefaultToolSelectionService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;

@ExtendWith(MockitoExtension.class)
class AgentRunnerTest {

    @Mock
    private Planner planner;

    @Mock
    private DynamicToolRegistry toolRegistry;

    @Mock
    private ToolGateway toolGateway;

    @Mock
    private ChatMessageMapper chatMessageMapper;

    @Mock
    private CheckpointMapper checkpointMapper;

    @Mock
    private AgentSessionService sessionService;

    @Mock
    private TokenRecorder tokenRecorder;

    @Mock
    private AgentEventEmitter events;

    private final UserPrincipal staff = UserPrincipal.businessOnly(1L, "STAFF", Set.of(), Set.of());
    private final ConfirmManager confirmManager = new ConfirmManagerImpl();
    private final AgentProperties properties = new AgentProperties();
    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();

    private AgentRunner runner() {
        return runner(List.of());
    }

    private AgentRunner runner(List<BuiltinTool> builtins) {
        BuiltinToolRegistryImpl builtinRegistry = new BuiltinToolRegistryImpl(builtins);
        ToolCatalogService catalog = new DefaultToolCatalogService(toolRegistry, builtinRegistry);
        ToolSelectionService selection = new DefaultToolSelectionService(catalog);
        return new AgentRunner(planner, selection, catalog, toolGateway, builtinRegistry,
                sessionService, new ContextTrimmerImpl(6000), confirmManager, tokenRecorder,
                properties, meterRegistry);
    }

    private ChatResponse toolCallResponse(String id, String name, String args) {
        AssistantMessage message = AssistantMessage.builder()
                .content("")
                .toolCalls(List.of(new AssistantMessage.ToolCall(id, "function", name, args)))
                .build();
        return new ChatResponse(List.of(new Generation(message)));
    }

    private ChatResponse answerResponse(String text) {
        return new ChatResponse(List.of(new Generation(AssistantMessage.builder().content(text).build())));
    }

    @Test
    void toolCallThenAnswerProducesFullEventSequence() {
        when(sessionService.loadHistory("s1")).thenReturn(List.of());
        when(planner.decide(anyList(), any(), any()))
                .thenReturn(toolCallResponse("c1", "search_rooms", "{\"date\":\"2026-10-01\"}"),
                        answerResponse("已为你找到 3 间可用会议室"));
        when(toolRegistry.requireConfirm(eq("search_rooms"))).thenReturn(false);
        when(toolRegistry.descriptors()).thenReturn(List.of());
        when(toolGateway.callToolWithStatus(eq("search_rooms"), anyString(), any()))
                .thenReturn(new ToolGateway.ToolOutcome(false, false, "{\"rooms\":3}"));

        runner().run("s1", "帮我订周三下午的会议室", events, staff);

        verify(events).plan(List.of("search_rooms"));
        verify(events).toolCall(eq("search_rooms"), contains("2026-10-01"));
        verify(events).toolResult(eq("search_rooms"), contains("rooms"), eq(false), eq(false));
        verify(events).answer("已为你找到 3 间可用会议室");
        verify(events).done(anyInt(), anyLong(), anyInt(), anyInt());
        verify(sessionService).appendMessage(eq("s1"), eq(ChatMessage.ROLE_USER), anyString(), eq((String) null), eq((String) null));
        verify(sessionService).appendMessage(eq("s1"), eq(ChatMessage.ROLE_TOOL), contains("rooms"), eq("search_rooms"), any());
        verify(sessionService).appendMessage(eq("s1"), eq(ChatMessage.ROLE_ASSISTANT), anyString(), eq((String) null), eq((String) null));
        verify(tokenRecorder, times(2)).record(eq("s1"), eq("console"), eq("decide"), anyString(), any(), any());
    }

    @Test
    void recallToolRunsLocallyAndNeverTouchesBusinessSystems() {
        when(sessionService.loadHistory("s1")).thenReturn(List.of());
        when(planner.decide(anyList(), any(), any()))
                .thenReturn(toolCallResponse("c1", "platform__recall_history", "{\"keyword\":\"B305\"}"),
                        answerResponse("你之前查过 B305，当时还有空位"));
        when(toolRegistry.descriptors()).thenReturn(List.of());
        ChatMessage hit = new ChatMessage();
        hit.setId(7L);
        hit.setRole(ChatMessage.ROLE_USER);
        hit.setContent("查一下现在 B305 的状态");
        hit.setCreatedAt(java.time.LocalDateTime.of(2026, 10, 1, 10, 0));
        when(chatMessageMapper.selectList(any(QueryWrapper.class))).thenReturn(List.of(hit));

        runner(List.of(new HistoryRecallTool(chatMessageMapper, checkpointMapper)))
                .run("s1", "我刚才是不是看过 B305", events, staff);

        // 内置工具本地执行：工具层零调用；统一工具目录下内置工具与其他工具一起下发给模型
        verify(toolGateway, never()).callToolWithStatus(anyString(), anyString(), any());
        verify(planner, atLeast(1)).decide(anyList(), argThat(tools -> tools.stream()
                .anyMatch(t -> HistoryRecallTool.TOOL_NAME.equals(t.getToolDefinition().name()))), any());
        verify(events).toolCall(eq("platform__recall_history"), contains("B305"));
        verify(sessionService).appendMessage(eq("s1"), eq(ChatMessage.ROLE_TOOL),
                contains("B305"), eq("platform__recall_history"), any());
        verify(events).answer("你之前查过 B305，当时还有空位");
    }

    @Test
    void unifiedCatalogExposesBuiltinToolAlongsideBusinessTools() {
        when(sessionService.loadHistory("s1")).thenReturn(List.of());
        when(planner.decide(anyList(), any(), any())).thenReturn(answerResponse("好的"));
        when(toolRegistry.descriptors()).thenReturn(List.of());

        runner(List.of(new HistoryRecallTool(chatMessageMapper, checkpointMapper)))
                .run("s1", "帮我订一间会议室", events, staff);

        verify(planner).decide(anyList(), argThat(tools -> tools.stream()
                .anyMatch(t -> HistoryRecallTool.TOOL_NAME.equals(t.getToolDefinition().name()))), any());
        verify(events).answer("好的");
    }

    @Test
    void sensitiveToolWaitsForUserApprovalThenExecutes() throws Exception {
        properties.setConfirmTimeoutSeconds(5);
        when(sessionService.loadHistory("s1")).thenReturn(List.of());
        when(planner.decide(anyList(), any(), any()))
                .thenReturn(toolCallResponse("c1", "cancel_booking", "{\"id\":42}"),
                        answerResponse("已取消"));
        when(toolRegistry.requireConfirm(eq("cancel_booking"))).thenReturn(true);
        when(toolRegistry.descriptors()).thenReturn(List.of());
        when(toolGateway.callToolWithStatus(eq("cancel_booking"), anyString(), any()))
                .thenReturn(new ToolGateway.ToolOutcome(false, false, "{\"status\":\"CANCELLED\"}"));

        // confirm_request 事件发出后，异步线程模拟用户点击"同意"
        org.mockito.Mockito.doAnswer(invocation -> {
            String token = invocation.getArgument(0);
            new Thread(() -> {
                try {
                    Thread.sleep(200);
                    confirmManager.complete(token, true);
                } catch (InterruptedException ignored) {
                }
            }).start();
            return null;
        }).when(events).confirmRequest(anyString(), anyString());

        runner().run("s1", "取消刚才那个预订", events, staff);

        verify(toolGateway).callToolWithStatus(eq("cancel_booking"), contains("42"), any());
        verify(events).answer("已取消");
        verify(events).done(anyInt(), anyLong(), anyInt(), anyInt());
    }

    @Test
    void userRejectedSensitiveToolSkipsExecution() throws Exception {
        properties.setConfirmTimeoutSeconds(5);
        when(sessionService.loadHistory("s1")).thenReturn(List.of());
        when(planner.decide(anyList(), any(), any()))
                .thenReturn(toolCallResponse("c1", "cancel_booking", "{\"id\":42}"),
                        answerResponse("好的，未取消"));
        when(toolRegistry.requireConfirm(eq("cancel_booking"))).thenReturn(true);
        when(toolRegistry.descriptors()).thenReturn(List.of());

        org.mockito.Mockito.doAnswer(invocation -> {
            String token = invocation.getArgument(0);
            new Thread(() -> {
                try {
                    Thread.sleep(200);
                    confirmManager.complete(token, false);
                } catch (InterruptedException ignored) {
                }
            }).start();
            return null;
        }).when(events).confirmRequest(anyString(), anyString());

        runner().run("s1", "算了别取消", events, staff);

        verify(toolGateway, never()).callToolWithStatus(anyString(), anyString(), any());
        verify(events).toolCall(eq("cancel_booking"), contains("42"));
        verify(events).toolResult(eq("cancel_booking"), contains("拒绝"), eq(true), eq(false));
        verify(sessionService).appendMessage(eq("s1"), eq(ChatMessage.ROLE_TOOL),
                contains("拒绝"), eq("cancel_booking"), any());
        verify(events).answer("好的，未取消");
    }

    @Test
    void connectionClosedDuringConfirmCancelsWaitAndSkipsTool() {
        properties.setConfirmTimeoutSeconds(10);
        when(sessionService.loadHistory("s1")).thenReturn(List.of());
        when(planner.decide(anyList(), any(), any()))
                .thenReturn(toolCallResponse("c1", "cancel_booking", "{\"id\":42}"));
        when(toolRegistry.requireConfirm(eq("cancel_booking"))).thenReturn(true);
        when(toolRegistry.descriptors()).thenReturn(List.of());
        when(toolGateway.denial(eq("cancel_booking"), any())).thenReturn(java.util.Optional.empty());
        java.util.concurrent.atomic.AtomicBoolean closed = new java.util.concurrent.atomic.AtomicBoolean(false);
        when(events.isClosed()).thenAnswer(invocation -> closed.get());
        org.mockito.Mockito.doAnswer(invocation -> {
            closed.set(true);
            return null;
        }).when(events).confirmRequest(anyString(), anyString());

        long startedAt = System.nanoTime();
        runner().run("s1", "取消刚才那个预订", events, staff);
        long elapsedMs = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt);

        assertThat(elapsedMs).isLessThan(2000L);
        verify(toolGateway, never()).callToolWithStatus(anyString(), anyString(), any());
        verify(events).toolResult(eq("cancel_booking"), contains("拒绝"), eq(true), eq(false));
        verify(events, never()).answer(anyString());
        verify(events, never()).done(anyInt(), anyLong(), anyInt(), anyInt());
        assertThat(meterRegistry.counter("platform.chat.turns", "result", "client_closed").count())
                .isEqualTo(1.0);
    }

    @Test
    void roleDenialSkipsConfirmAndNeverExecutes() {
        when(sessionService.loadHistory("s1")).thenReturn(List.of());
        when(planner.decide(anyList(), any(), any()))
                .thenReturn(toolCallResponse("c1", "cancel_booking", "{\"id\":42}"),
                        answerResponse("这个操作需要管理员权限"));
        when(toolRegistry.requireConfirm(eq("cancel_booking"))).thenReturn(true);
        when(toolRegistry.descriptors()).thenReturn(List.of());
        when(toolGateway.denial(eq("cancel_booking"), any()))
                .thenReturn(java.util.Optional.of("工具执行失败：权限不足：需要 booking:cancel 权限"));

        runner().run("s1", "取消刚才那个预订", events, staff);

        // 无权限时不该让用户点一次注定失败的确认，也不该真的执行
        verify(events, never()).confirmRequest(anyString(), anyString());
        verify(toolGateway, never()).callToolWithStatus(anyString(), anyString(), any());
        verify(events).toolResult(eq("cancel_booking"), contains("权限不足"), eq(true), eq(true));
        verify(sessionService).appendMessage(eq("s1"), eq(ChatMessage.ROLE_TOOL),
                contains("权限不足"), eq("cancel_booking"), any());
        verify(events).answer("这个操作需要管理员权限");
    }

    @Test
    void exceedsMaxStepsTerminatesWithError() {
        properties.setMaxSteps(3);
        when(sessionService.loadHistory("s1")).thenReturn(List.of());
        AtomicInteger counter = new AtomicInteger();
        when(planner.decide(anyList(), any(), any()))
                .thenAnswer(inv -> toolCallResponse("c" + counter.incrementAndGet(), "search_rooms", "{}"));
        when(toolRegistry.requireConfirm(anyString())).thenReturn(false);
        when(toolRegistry.descriptors()).thenReturn(List.of());
        when(toolGateway.callToolWithStatus(anyString(), anyString(), any()))
                .thenReturn(new ToolGateway.ToolOutcome(false, false, "{}"));

        runner().run("s1", "随便查查", events, staff);

        verify(events).error(contains("最大推理步数"));
        verify(events).done(anyInt(), anyLong(), anyInt(), anyInt());
        verify(toolGateway, times(3)).callToolWithStatus(anyString(), anyString(), any());
    }

    @Test
    void recordsTurnAndLlmSuccessMetrics() {
        when(sessionService.loadHistory("s1")).thenReturn(List.of());
        when(planner.decide(anyList(), any(), any())).thenReturn(answerResponse("好的"));
        when(toolRegistry.descriptors()).thenReturn(List.of());

        runner().run("s1", "你好", events, staff);

        assertThat(meterRegistry.counter("platform.chat.turns", "result", "answer").count()).isEqualTo(1.0);
        assertThat(meterRegistry.counter("platform.llm.calls", "model", "unknown", "result", "success").count())
                .isEqualTo(1.0);
        assertThat(meterRegistry.find("platform.chat.duration").tag("result", "answer").timer()).isNotNull();
        assertThat(meterRegistry.find("platform.llm.duration").tag("model", "unknown").timer()).isNotNull();
    }

    @Test
    void streamingDeltasAreForwardedThenAnswerIsFinalized() {
        when(sessionService.loadHistory("s1")).thenReturn(List.of());
        when(planner.decide(anyList(), any(), any()))
                .thenAnswer(inv -> {
                    Consumer<String> delta = inv.getArgument(2);
                    delta.accept("你好");
                    delta.accept("，世界");
                    return answerResponse("你好，世界");
                });
        when(toolRegistry.descriptors()).thenReturn(List.of());

        runner().run("s1", "你好", events, staff);

        InOrder order = inOrder(events);
        order.verify(events).answerDelta("你好");
        order.verify(events).answerDelta("，世界");
        order.verify(events).answer("你好，世界");
        order.verify(events).done(anyInt(), anyLong(), anyInt(), anyInt());
    }

    @Test
    void processTextBeforeToolCallIsStreamedThenFinalAnswerFollows() {
        when(sessionService.loadHistory("s1")).thenReturn(List.of());
        when(planner.decide(anyList(), any(), any()))
                .thenAnswer(inv -> {
                    Consumer<String> delta = inv.getArgument(2);
                    delta.accept("我先查一下");
                    return toolCallResponse("c1", "search_rooms", "{}");
                })
                .thenAnswer(inv -> {
                    Consumer<String> delta = inv.getArgument(2);
                    delta.accept("查到了");
                    return answerResponse("查到了");
                });
        when(toolRegistry.requireConfirm(eq("search_rooms"))).thenReturn(false);
        when(toolRegistry.descriptors()).thenReturn(List.of());
        when(toolGateway.callToolWithStatus(eq("search_rooms"), anyString(), any()))
                .thenReturn(new ToolGateway.ToolOutcome(false, false, "{\"rooms\":3}"));

        runner().run("s1", "查一下会议室", events, staff);

        InOrder order = inOrder(events);
        order.verify(events).answerDelta("我先查一下");
        order.verify(events).plan(List.of("search_rooms"));
        order.verify(events).toolCall(eq("search_rooms"), anyString());
        order.verify(events).toolResult(eq("search_rooms"), anyString(), eq(false), eq(false));
        order.verify(events).answerDelta("查到了");
        order.verify(events).answer("查到了");
        order.verify(events).done(anyInt(), anyLong(), anyInt(), anyInt());
    }

    @Test
    void llmFailureIsCountedAndPropagated() {
        when(sessionService.loadHistory("s1")).thenReturn(List.of());
        when(planner.decide(anyList(), any(), any())).thenThrow(new IllegalStateException("401 unauthorized"));
        when(toolRegistry.descriptors()).thenReturn(List.of());

        assertThatThrownBy(() -> runner().run("s1", "你好", events, staff))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("401");

        assertThat(meterRegistry.counter("platform.llm.calls", "model", "unknown", "result", "failure").count())
                .isEqualTo(1.0);
        assertThat(meterRegistry.counter("platform.chat.turns", "result", "error").count()).isEqualTo(1.0);
    }
}
