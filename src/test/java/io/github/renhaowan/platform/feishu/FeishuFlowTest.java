package io.github.renhaowan.platform.feishu;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.renhaowan.platform.agent.auth.ApiClientService;
import io.github.renhaowan.platform.agent.auth.IdentityBindService;
import io.github.renhaowan.platform.agent.auth.RbacService;
import io.github.renhaowan.platform.agent.auth.UserIdentityService;
import io.github.renhaowan.platform.agent.auth.UserPrincipal;
import io.github.renhaowan.platform.agent.chat.ChatTurnService;
import io.github.renhaowan.platform.agent.confirm.impl.ConfirmManagerImpl;
import io.github.renhaowan.platform.agent.event.AgentEventListener;
import io.github.renhaowan.platform.agent.loop.AgentRunner;
import io.github.renhaowan.platform.agent.memory.AgentSessionService;
import io.github.renhaowan.platform.agent.sse.SessionLockRegistry;
import io.github.renhaowan.platform.feishu.entity.FeishuConversation;
import io.github.renhaowan.platform.feishu.mapper.FeishuConversationMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * 飞书编排链路端到端（除真实飞书 HTTP 与 LLM 外全用真实组件）：
 * 入站消息 → FeishuMessageHandler → 真实 FeishuConversationService 建会话（client=feishu）
 * → 真实 FeishuCardService 流式卡片 → 真实 ChatTurnService → 假 AgentRunner 发事件
 * → 假 FeishuApi 收到 plan/工具/最终答案并关闭流式。
 */
class FeishuFlowTest {

    private static final class RecordingApi implements FeishuApi {
        final List<String> createdCards = new CopyOnWriteArrayList<>();
        final List<String> sentCards = new CopyOnWriteArrayList<>();
        final List<Update> updates = new CopyOnWriteArrayList<>();
        final List<Integer> closeSequences = new CopyOnWriteArrayList<>();
        final AtomicInteger seq = new AtomicInteger();

        record Update(String elementId, String content, int sequence) {
        }

        @Override
        public String createCard(String cardJson) {
            createdCards.add(cardJson);
            return "card-" + createdCards.size();
        }

        @Override
        public String sendCard(String chatId, String cardId) {
            sentCards.add(cardId);
            return "msg-" + cardId;
        }

        @Override
        public String sendText(String chatId, String text) {
            return "text";
        }

        @Override
        public void updateCardElement(String cardId, String elementId, String content, int sequence) {
            updates.add(new Update(elementId, content, sequence));
        }

        @Override
        public void closeCardStreaming(String cardId, int sequence) {
            closeSequences.add(sequence);
        }

        @Override
        public void updateCard(String cardId, String cardJson, int sequence) {
        }
    }

    private FeishuCardService cardService;
    private ChatTurnService chatTurnService;

    @AfterEach
    void tearDown() {
        if (cardService != null) {
            cardService.shutdown();
        }
        if (chatTurnService != null) {
            chatTurnService.shutdown();
        }
    }

    @Test
    void feishuMessageFlowsThroughSharedChatTurnServiceIntoStreamingCard() throws Exception {
        FeishuProperties properties = new FeishuProperties();
        properties.setCardFlushIntervalMs(20);
        RecordingApi api = new RecordingApi();
        cardService = new FeishuCardService(api, properties, new ConfirmManagerImpl(), new ObjectMapper());

        AgentRunner agentRunner = mock(AgentRunner.class);
        AgentSessionService sessionService = mock(AgentSessionService.class);
        when(sessionService.createSession(2L, "feishu")).thenReturn("session-feishu-1");
        when(sessionService.ownsSession("session-feishu-1", 2L)).thenReturn(true);
        ApiClientService apiClientService = mock(ApiClientService.class);
        when(apiClientService.findEnabled("feishu"))
                .thenReturn(Optional.of(new io.github.renhaowan.platform.agent.auth.entity.ApiClient()));
        chatTurnService = new ChatTurnService(agentRunner, sessionService, new SessionLockRegistry(),
                apiClientService, new SimpleMeterRegistry());

        FeishuConversationMapper conversationMapper = mock(FeishuConversationMapper.class);
        when(conversationMapper.selectOne(any(QueryWrapper.class))).thenReturn(null);
        FeishuConversationService conversationService = new FeishuConversationService(conversationMapper, sessionService);

        UserIdentityService identityService = mock(UserIdentityService.class);
        when(identityService.findUserId("feishu", "ou_user")).thenReturn(Optional.of(2L));
        RbacService rbacService = mock(RbacService.class);
        when(rbacService.loadPrincipal(2L)).thenReturn(Optional.of(
                UserPrincipal.businessOnly(2L, "STAFF", Set.of(), Set.of())));

        doAnswer(invocation -> {
            AgentEventListener events = invocation.getArgument(2);
            events.session("session-feishu-1");
            events.plan(List.of("search_rooms", "book_room"));
            events.toolCall("search_rooms", "{\"date\":\"2026-12-21\"}");
            events.toolResult("search_rooms", "{\"rooms\":[{\"id\":1,\"capacity\":6}]}");
            events.answer("已预订容量最小的会议室 B305");
            events.done(2, 800, 100, 30);
            return null;
        }).when(agentRunner).run(eq("session-feishu-1"), eq("明天下午有哪些会议室"), any(AgentEventListener.class), any());

        FeishuMessageHandler handler = new FeishuMessageHandler(api,
                new FeishuEventDeduplicator(properties),
                new FeishuUserRateLimiter(properties),
                identityService, rbacService,
                conversationService, cardService, chatTurnService, new ObjectMapper(),
                mock(io.github.renhaowan.platform.gateway.usertoken.UserTokenService.class),
                mock(IdentityBindService.class), apiClientService);
        handler.handle(new FeishuMessageEvent("evt-1", "msg-1", "user", "ou_user", "oc_chat",
                "p2p", "text", "{\"text\":\"明天下午有哪些会议室\"}"));

        long deadline = System.currentTimeMillis() + 5000;
        while (api.closeSequences.isEmpty() && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
        }
        assertThat(api.closeSequences).hasSize(1);
        assertThat(api.createdCards).hasSize(1);
        assertThat(api.createdCards.get(0)).contains("\"streaming_mode\":true");

        ArgumentCaptor<UserPrincipal> principalCaptor = ArgumentCaptor.forClass(UserPrincipal.class);
        verify(agentRunner).run(eq("session-feishu-1"), eq("明天下午有哪些会议室"),
                any(AgentEventListener.class), principalCaptor.capture());
        assertThat(principalCaptor.getValue().clientId()).isEqualTo("feishu");
        verify(sessionService).createSession(2L, "feishu");
        verify(sessionService).ownsSession("session-feishu-1", 2L);

        // 映射已落库（insert 被调用过一次）
        ArgumentCaptor<FeishuConversation> convCaptor = ArgumentCaptor.forClass(FeishuConversation.class);
        verify(conversationMapper).insert(convCaptor.capture());
        FeishuConversation saved = convCaptor.getValue();
        assertThat(saved.getSessionKey()).isEqualTo("session-feishu-1");
        assertThat(saved.getOpenId()).isEqualTo("ou_user");

        RecordingApi.Update finalAnswer = api.updates.stream()
                .filter(u -> FeishuCardTemplates.ANSWER_ELEMENT_ID.equals(u.elementId()))
                .reduce((a, b) -> b).orElseThrow();
        assertThat(finalAnswer.content()).isEqualTo("已预订容量最小的会议室 B305");

        List<Integer> seqs = api.updates.stream().map(RecordingApi.Update::sequence).toList();
        int last = 0;
        for (int seq : seqs) {
            assertThat(seq).isGreaterThan(last);
            last = seq;
        }
        assertThat(api.closeSequences.get(0)).isGreaterThan(last);
    }
}
