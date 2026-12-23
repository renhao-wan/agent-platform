package io.github.renhaowan.platform.agent.memory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.renhaowan.platform.agent.memory.entity.ChatMessage;
import io.github.renhaowan.platform.agent.memory.entity.ChatSession;
import io.github.renhaowan.platform.agent.memory.entity.LlmUsage;
import io.github.renhaowan.platform.agent.memory.impl.AgentSessionServiceImpl;
import io.github.renhaowan.platform.agent.memory.mapper.ChatMessageMapper;
import io.github.renhaowan.platform.agent.memory.mapper.ChatSessionMapper;
import io.github.renhaowan.platform.agent.memory.mapper.CheckpointMapper;
import io.github.renhaowan.platform.agent.memory.mapper.LlmUsageMapper;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/** 会话列表与归属校验：标题取首条用户消息、空会话兜底、归属规则。 */
@ExtendWith(MockitoExtension.class)
class AgentSessionServiceImplTest {

    @Mock
    private ChatSessionMapper sessionMapper;
    @Mock
    private ChatMessageMapper messageMapper;
    @Mock
    private CheckpointMapper checkpointMapper;
    @Mock
    private LlmUsageMapper usageMapper;

    @InjectMocks
    private AgentSessionServiceImpl service;

    @Test
    void listSessionsBuildsTitleFromFirstUserMessage() {
        when(sessionMapper.selectList(any())).thenReturn(List.of(
                session("sk-new", 7L, LocalDateTime.of(2026, 10, 20, 10, 0)),
                session("sk-old", 7L, LocalDateTime.of(2026, 10, 19, 9, 0))));
        when(messageMapper.selectList(any())).thenReturn(List.of(
                message("sk-new", ChatMessage.ROLE_USER, "帮我订明天下午的会议室"),
                message("sk-old", ChatMessage.ROLE_USER, "查一下我的报销单"),
                message("sk-old", ChatMessage.ROLE_USER, "再看一下第二笔")));

        List<AgentSessionService.SessionSummary> sessions = service.listSessions(7L, "console");

        assertThat(sessions).extracting(AgentSessionService.SessionSummary::sessionKey)
                .containsExactly("sk-new", "sk-old");
        assertThat(sessions).extracting(AgentSessionService.SessionSummary::title)
                .containsExactly("帮我订明天下午的会议室", "查一下我的报销单");
    }

    @Test
    void listSessionsPrefersCustomTitle() {
        ChatSession renamed = session("sk-renamed", 7L, LocalDateTime.of(2026, 10, 20, 10, 0));
        renamed.setTitle("我的排查记录");
        when(sessionMapper.selectList(any())).thenReturn(List.of(renamed));
        when(messageMapper.selectList(any())).thenReturn(List.of(
                message("sk-renamed", ChatMessage.ROLE_USER, "帮我查一下报销单")));

        assertThat(service.listSessions(7L, "console"))
                .extracting(AgentSessionService.SessionSummary::title)
                .containsExactly("我的排查记录");
    }

    @Test
    void listSessionsFallsBackToNewChatWhenNoUserMessage() {
        when(sessionMapper.selectList(any())).thenReturn(List.of(
                session("sk-empty", 7L, LocalDateTime.of(2026, 10, 20, 10, 0))));
        when(messageMapper.selectList(any())).thenReturn(List.of());

        assertThat(service.listSessions(7L, "console"))
                .extracting(AgentSessionService.SessionSummary::title)
                .containsExactly("新对话");
    }

    @Test
    void listSessionsTruncatesLongTitle() {
        String longText = "帮我查一下上周提交的那几笔还没有审批通过的报销单分别是哪些";
        when(sessionMapper.selectList(any())).thenReturn(List.of(
                session("sk-long", 7L, LocalDateTime.of(2026, 10, 20, 10, 0))));
        when(messageMapper.selectList(any())).thenReturn(List.of(
                message("sk-long", ChatMessage.ROLE_USER, longText)));

        String title = service.listSessions(7L, "console").get(0).title();

        assertThat(title).hasSize(25).endsWith("…");
        assertThat(longText).startsWith(title.substring(0, 24));
    }

    @Test
    void listSessionsDoesNotTouchStorageForAnonymousUser() {
        assertThat(service.listSessions(null, "console")).isEmpty();
        verifyNoInteractions(sessionMapper, messageMapper);
    }

    @Test
    void createSessionBindsUserAndCaller() {
        String key = service.createSession(7L, "feishu");

        ArgumentCaptor<ChatSession> captor = ArgumentCaptor.forClass(ChatSession.class);
        verify(sessionMapper).insert(captor.capture());
        assertThat(captor.getValue().getUserId()).isEqualTo(7L);
        assertThat(captor.getValue().getClientId()).isEqualTo("feishu");
        assertThat(key).isNotBlank();
    }

    @Test
    void listSessionsFiltersByCaller() {
        when(sessionMapper.selectList(any())).thenReturn(List.of());

        service.listSessions(7L, "feishu");

        ArgumentCaptor<com.baomidou.mybatisplus.core.conditions.query.QueryWrapper> captor =
                ArgumentCaptor.forClass(com.baomidou.mybatisplus.core.conditions.query.QueryWrapper.class);
        verify(sessionMapper).selectList(captor.capture());
        assertThat(captor.getValue().getSqlSegment()).contains("client_id");
    }

    @Test
    void usageTrendFillsZeroDaysAndAggregatesByDate() {
        LocalDate today = LocalDate.now();
        when(usageMapper.selectList(any())).thenReturn(List.of(
                usageAt(today.minusDays(1), 100, 20),
                usageAt(today.minusDays(1), 50, 10),
                usageAt(today.minusDays(5), 200, 0),
                usageAt(today.minusDays(20), 999, 1)));

        AgentSessionService.UsageTrend trend = service.usageTrendOfClient("console", 7);

        assertThat(trend.days()).isEqualTo(7);
        assertThat(trend.points()).hasSize(7);
        assertThat(trend.points().get(6).date()).isEqualTo(today.toString());
        assertThat(trend.points().get(6).calls()).isZero();
        AgentSessionService.UsageDailyPoint yesterday = trend.points().get(5);
        assertThat(yesterday.calls()).isEqualTo(2);
        assertThat(yesterday.promptTokens()).isEqualTo(150);
        assertThat(yesterday.completionTokens()).isEqualTo(30);
        assertThat(yesterday.totalTokens()).isEqualTo(180);
        assertThat(trend.points().get(1).totalTokens()).isEqualTo(200);
        org.mockito.ArgumentCaptor<com.baomidou.mybatisplus.core.conditions.query.QueryWrapper> captor =
                org.mockito.ArgumentCaptor.forClass(com.baomidou.mybatisplus.core.conditions.query.QueryWrapper.class);
        verify(usageMapper).selectList(captor.capture());
        assertThat(captor.getValue().getSqlSegment()).contains("client_id").contains("created_at");
    }

    @Test
    void platformUsageTrendAggregatesAllClientsWithoutClientFilter() {
        LocalDate today = LocalDate.now();
        when(usageMapper.selectList(any())).thenReturn(List.of(
                usageAt(today, 100, 20),
                usageAt(today, 50, 10)));

        AgentSessionService.UsageTrend trend = service.platformUsageTrend(7);

        assertThat(trend.points()).hasSize(7);
        AgentSessionService.UsageDailyPoint todayPoint = trend.points().get(6);
        assertThat(todayPoint.calls()).isEqualTo(2);
        assertThat(todayPoint.totalTokens()).isEqualTo(180);
        org.mockito.ArgumentCaptor<com.baomidou.mybatisplus.core.conditions.query.QueryWrapper> captor =
                org.mockito.ArgumentCaptor.forClass(com.baomidou.mybatisplus.core.conditions.query.QueryWrapper.class);
        verify(usageMapper).selectList(captor.capture());
        assertThat(captor.getValue().getSqlSegment()).contains("created_at").doesNotContain("client_id");
    }

    @Test
    void usageTrendWindowIsClampedToOneThroughThirtyDays() {
        when(usageMapper.selectList(any())).thenReturn(List.of());

        assertThat(service.usageTrendOfClient("console", 0).points()).hasSize(1);
        assertThat(service.usageTrendOfClient("console", 99).points()).hasSize(30);
    }

    @Test
    void listClientSessionsIncludeDisplayTitle() {
        ChatSession withCustomTitle = session("sk-custom", 7L, LocalDateTime.of(2026, 10, 20, 10, 0));
        withCustomTitle.setClientId("console");
        withCustomTitle.setTitle("我的排查记录");
        ChatSession derived = session("sk-derived", 7L, LocalDateTime.of(2026, 10, 19, 10, 0));
        derived.setClientId("console");
        when(sessionMapper.selectList(any())).thenReturn(List.of(withCustomTitle, derived));
        when(messageMapper.selectList(any())).thenReturn(List.of(
                message("sk-derived", ChatMessage.ROLE_USER, "帮我查报销单")));

        assertThat(service.listSessionsByClient("console"))
                .extracting(AgentSessionService.ClientSessionView::title)
                .containsExactly("我的排查记录", "帮我查报销单");
    }

    @Test
    void usageOfClientSumsByCaller() {
        when(usageMapper.selectList(any())).thenReturn(List.of(usage(100, 20), usage(50, 10)));

        AgentSessionService.UsageSummary usage = service.usageOfClient("feishu");

        assertThat(usage.totalTokens()).isEqualTo(180);
        assertThat(usage.calls()).isEqualTo(2);
    }

    @Test
    void ownsSessionAllowsOnlyOwner() {
        when(sessionMapper.selectOne(any())).thenReturn(session("sk-mine", 7L, null));

        assertThat(service.ownsSession("sk-mine", 7L)).isTrue();
        assertThat(service.ownsSession("sk-mine", 8L)).isFalse();
    }

    @Test
    void ownsSessionRejectsLegacyRowWithoutOwner() {
        when(sessionMapper.selectOne(any())).thenReturn(session("sk-legacy", null, null));

        // 无归属的行无法证明属于谁，按 deny by default 处理
        assertThat(service.ownsSession("sk-legacy", 99L)).isFalse();
    }

    @Test
    void ownsSessionRejectsUnknownSessionKey() {
        when(sessionMapper.selectOne(any())).thenReturn(null);

        // 查无会话不等于"可以续聊"：否则任意自造 key 都能写入孤儿消息
        assertThat(service.ownsSession("sk-missing", 7L)).isFalse();
    }

    @Test
    void loadHistoryTakesMostRecentMessagesInChronologicalOrder() {
        when(messageMapper.selectList(any())).thenReturn(List.of(
                messageWithId(3L, "最新"), messageWithId(2L, "中间"), messageWithId(1L, "最早")));

        List<ChatMessage> history = service.loadHistory("sk-mine");

        // 取最近 N 条（倒序查库）后必须反转回时间正序
        assertThat(history).extracting(ChatMessage::getContent)
                .containsExactly("最早", "中间", "最新");
        ArgumentCaptor<com.baomidou.mybatisplus.core.conditions.query.QueryWrapper> captor =
                ArgumentCaptor.forClass(com.baomidou.mybatisplus.core.conditions.query.QueryWrapper.class);
        verify(messageMapper).selectList(captor.capture());
        assertThat(captor.getValue().getSqlSegment()).contains("ORDER BY id DESC").contains("LIMIT 200");
    }

    @Test
    void renameSessionTrimsAndUpdatesTitle() {
        ChatSession session = session("sk-mine", 7L, LocalDateTime.of(2026, 10, 20, 10, 0));
        when(sessionMapper.selectOne(any())).thenReturn(session);

        Optional<AgentSessionService.SessionSummary> summary = service.renameSession("sk-mine", 7L, "  查招新方向  ");

        assertThat(summary).isPresent();
        assertThat(summary.get().title()).isEqualTo("查招新方向");
        assertThat(session.getTitle()).isEqualTo("查招新方向");
        verify(sessionMapper).updateById(session);
    }

    @Test
    void renameSessionRejectsBlankOrTooLongTitle() {
        assertThatThrownBy(() -> service.renameSession("sk-mine", 7L, "   "))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.renameSession("sk-mine", 7L, "a".repeat(61)))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(sessionMapper);
    }

    @Test
    void renameSessionRefusesForeignAndMissingSession() {
        when(sessionMapper.selectOne(any())).thenReturn(session("sk-other", 8L, null));

        assertThat(service.renameSession("sk-other", 7L, "改名")).isEmpty();
        verify(sessionMapper, org.mockito.Mockito.never()).updateById(any(ChatSession.class));
    }

    @Test
    void deleteSessionRemovesMessagesCheckpointAndSession() {
        when(sessionMapper.selectOne(any())).thenReturn(session("sk-mine", 7L, null));

        assertThat(service.deleteSession("sk-mine", 7L)).isTrue();

        verify(messageMapper).delete(any(com.baomidou.mybatisplus.core.conditions.query.QueryWrapper.class));
        verify(checkpointMapper).delete(any(com.baomidou.mybatisplus.core.conditions.query.QueryWrapper.class));
        verify(sessionMapper).delete(any(com.baomidou.mybatisplus.core.conditions.query.QueryWrapper.class));
    }

    @Test
    void deleteSessionRefusesForeignSession() {
        when(sessionMapper.selectOne(any())).thenReturn(session("sk-other", 8L, null));

        assertThat(service.deleteSession("sk-other", 7L)).isFalse();
        verifyNoInteractions(messageMapper, checkpointMapper);
    }

    @Test
    void deleteSessionReturnsFalseWhenMissing() {
        when(sessionMapper.selectOne(any())).thenReturn(null);

        assertThat(service.deleteSession("sk-missing", 7L)).isFalse();
        verifyNoInteractions(messageMapper, checkpointMapper);
    }

    @Test
    void usageOfSumsPromptAndCompletionTokens() {
        when(usageMapper.selectList(any())).thenReturn(List.of(
                usage(120, 30), usage(200, 80)));

        AgentSessionService.UsageSummary usage = service.usageOf("sk-mine");

        assertThat(usage.promptTokens()).isEqualTo(320);
        assertThat(usage.completionTokens()).isEqualTo(110);
        assertThat(usage.totalTokens()).isEqualTo(430);
        assertThat(usage.calls()).isEqualTo(2);
    }

    @Test
    void usageOfEmptySessionReturnsZeros() {
        when(usageMapper.selectList(any())).thenReturn(List.of());

        assertThat(service.usageOf("sk-empty"))
                .isEqualTo(new AgentSessionService.UsageSummary(0, 0, 0, 0));
    }

    @Test
    void usageOfUserAggregatesSessionsOwnedByUserSinceCutoff() {
        when(sessionMapper.selectList(any())).thenReturn(List.of(
                session("sk-a", 7L, LocalDateTime.of(2026, 10, 20, 10, 0)),
                session("sk-b", 7L, LocalDateTime.of(2026, 10, 19, 9, 0))));
        when(usageMapper.selectList(any())).thenReturn(List.of(usage(100, 20), usage(50, 10)));

        AgentSessionService.UsageSummary usage =
                service.usageOfUser(7L, LocalDateTime.of(2026, 10, 20, 0, 0));

        assertThat(usage).isEqualTo(new AgentSessionService.UsageSummary(150, 30, 180, 2));
        ArgumentCaptor<com.baomidou.mybatisplus.core.conditions.query.QueryWrapper> captor =
                ArgumentCaptor.forClass(com.baomidou.mybatisplus.core.conditions.query.QueryWrapper.class);
        verify(usageMapper).selectList(captor.capture());
        assertThat(captor.getValue().getSqlSegment()).contains("session_key").contains("created_at");
    }

    @Test
    void usageOfUserWithoutSessionsReturnsZeros() {
        when(sessionMapper.selectList(any())).thenReturn(List.of());

        assertThat(service.usageOfUser(7L, LocalDateTime.now()))
                .isEqualTo(new AgentSessionService.UsageSummary(0, 0, 0, 0));
        verifyNoInteractions(usageMapper);
    }

    @Test
    void appendMessagePersistsToolNameAndArguments() {
        service.appendMessage("sk-mine", ChatMessage.ROLE_TOOL, "{\"code\":0}",
                "cancel_booking", "{\"bookingId\":3}");

        ArgumentCaptor<ChatMessage> captor = ArgumentCaptor.forClass(ChatMessage.class);
        verify(messageMapper).insert(captor.capture());
        assertThat(captor.getValue().getToolName()).isEqualTo("cancel_booking");
        assertThat(captor.getValue().getToolArguments()).isEqualTo("{\"bookingId\":3}");
    }

    @Test
    void appendMessageRecordsCurrentTraceId() {
        io.github.renhaowan.platform.common.TraceContext.set("0123456789abcdef");
        try {
            service.appendMessage("sk-mine", ChatMessage.ROLE_USER, "帮我订会议室", null, null);

            ArgumentCaptor<ChatMessage> captor = ArgumentCaptor.forClass(ChatMessage.class);
            verify(messageMapper).insert(captor.capture());
            assertThat(captor.getValue().getTraceId()).isEqualTo("0123456789abcdef");
        } finally {
            io.github.renhaowan.platform.common.TraceContext.clear();
        }
    }

    private LlmUsage usageAt(LocalDate date, int prompt, int completion) {
        LlmUsage usage = usage(prompt, completion);
        usage.setClientId("console");
        usage.setCreatedAt(date.atTime(10, 0));
        return usage;
    }

    private LlmUsage usage(int prompt, int completion) {
        LlmUsage usage = new LlmUsage();
        usage.setPromptTokens(prompt);
        usage.setCompletionTokens(completion);
        return usage;
    }

    private ChatSession session(String key, Long userId, LocalDateTime createdAt) {
        ChatSession session = new ChatSession();
        session.setSessionKey(key);
        session.setUserId(userId);
        session.setCreatedAt(createdAt);
        return session;
    }

    private ChatMessage message(String key, String role, String content) {
        ChatMessage message = new ChatMessage();
        message.setSessionKey(key);
        message.setRole(role);
        message.setContent(content);
        return message;
    }

    private ChatMessage messageWithId(long id, String content) {
        ChatMessage message = message("sk-mine", ChatMessage.ROLE_USER, content);
        message.setId(id);
        return message;
    }
}
