package io.github.renhaowan.platform.feishu;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.renhaowan.platform.agent.auth.ApiClientService;
import io.github.renhaowan.platform.agent.auth.IdentityBindService;
import io.github.renhaowan.platform.agent.auth.RbacService;
import io.github.renhaowan.platform.agent.auth.UserIdentityService;
import io.github.renhaowan.platform.agent.auth.UserPrincipal;
import io.github.renhaowan.platform.agent.chat.ChatTurnService;
import io.github.renhaowan.platform.common.TraceContext;
import io.github.renhaowan.platform.feishu.entity.FeishuConversation;
import io.github.renhaowan.platform.gateway.usertoken.UserTokenService;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotatedTypeMetadata;

class FeishuMessageHandlerTest {

    private final FeishuApi api = mock(FeishuApi.class);
    private final UserIdentityService identityService = mock(UserIdentityService.class);
    private final RbacService rbacService = mock(RbacService.class);
    private final FeishuConversationService conversationService = mock(FeishuConversationService.class);
    private final FeishuCardService cardService = mock(FeishuCardService.class);
    private final ChatTurnService chatTurnService = mock(ChatTurnService.class);
    private final FeishuCardSession cardSession = mock(FeishuCardSession.class);
    private final UserTokenService userTokenService = mock(UserTokenService.class);
    private final IdentityBindService identityBindService = mock(IdentityBindService.class);
    private final ApiClientService apiClientService = mock(ApiClientService.class);
    private FeishuMessageHandler handler;

    @BeforeEach
    void setUp() {
        FeishuProperties properties = new FeishuProperties();
        when(apiClientService.findEnabled("feishu"))
                .thenReturn(Optional.of(new io.github.renhaowan.platform.agent.auth.entity.ApiClient()));
        handler = new FeishuMessageHandler(api,
                new FeishuEventDeduplicator(properties),
                new FeishuUserRateLimiter(properties),
                identityService, rbacService,
                conversationService, cardService, chatTurnService, new ObjectMapper(), userTokenService,
                identityBindService, apiClientService);
    }

    private FeishuMessageEvent event(String messageType, String content) {
        return new FeishuMessageEvent("evt-1", "msg-1", "user", "ou_user", "oc_chat",
                "p2p", messageType, content);
    }

    private void bindStaff() {
        when(identityService.findUserId("feishu", "ou_user")).thenReturn(Optional.of(2L));
        when(rbacService.loadPrincipal(2L)).thenReturn(
                Optional.of(UserPrincipal.businessOnly(2L, "STAFF", Set.of(), Set.of())));
    }

    private FeishuConversation conversation() {
        FeishuConversation row = new FeishuConversation();
        row.setOpenId("ou_user");
        row.setChatId("oc_chat");
        row.setUserId(2L);
        row.setSessionKey("session-1");
        return row;
    }

    @Test
    void disabledFeishuCallerIsRejectedWithServiceUnavailableText() {
        when(apiClientService.findEnabled("feishu")).thenReturn(Optional.empty());

        handler.handle(event("text", "{\"text\":\"你好\"}"));

        verify(api).sendText("oc_chat", "服务暂不可用，请稍后再试");
        verify(cardService, never()).openStreamingSession(anyString(), anyString(), anyString());
        verify(chatTurnService, never()).submit(any(), any(), any(), any(), any());
        assertThat(TraceContext.currentTraceId()).isNull();
    }

    @Test
    void boundUserStartsConversationAsFeishuClient() {
        bindStaff();
        when(conversationService.findOrCreate(2L, "ou_user", "oc_chat")).thenReturn(conversation());
        when(cardService.openStreamingSession(eq("oc_chat"), eq("ou_user"), anyString())).thenReturn(cardSession);

        handler.handle(event("text", "{\"text\":\" 明天下午有哪些会议室 \"}"));

        ArgumentCaptor<UserPrincipal> principalCaptor = ArgumentCaptor.forClass(UserPrincipal.class);
        verify(chatTurnService).submit(principalCaptor.capture(), eq("session-1"), eq("明天下午有哪些会议室"),
                eq(cardSession), any(Runnable.class));
        assertThat(principalCaptor.getValue().uid()).isEqualTo(2L);
        assertThat(principalCaptor.getValue().clientId()).isEqualTo("feishu");
        verify(api, never()).sendText(any(), any());
        // traceId 不泄漏到线程外
        assertThat(TraceContext.currentTraceId()).isNull();
    }

    @Test
    void cardIsFinishedWhenSubmittingTurnFails() {
        bindStaff();
        when(conversationService.findOrCreate(2L, "ou_user", "oc_chat")).thenReturn(conversation());
        when(cardService.openStreamingSession(eq("oc_chat"), eq("ou_user"), anyString())).thenReturn(cardSession);
        when(chatTurnService.submit(any(), any(), any(), any(), any())).thenThrow(new RuntimeException("boom"));

        handler.handle(event("text", "{\"text\":\"你好\"}"));

        verify(cardSession).finish();
        assertThat(TraceContext.currentTraceId()).isNull();
    }

    @Test
    void duplicateEventDoesNotStartSecondConversation() {
        bindStaff();
        when(conversationService.findOrCreate(2L, "ou_user", "oc_chat")).thenReturn(conversation());
        when(cardService.openStreamingSession(anyString(), anyString(), anyString())).thenReturn(cardSession);

        handler.handle(event("text", "{\"text\":\"你好\"}"));
        handler.handle(event("text", "{\"text\":\"你好\"}"));

        verify(chatTurnService).submit(any(), any(), any(), any(), any());
    }

    @Test
    void unboundUserGetsBindingHint() {
        when(identityService.findUserId("feishu", "ou_user")).thenReturn(Optional.empty());
        when(identityBindService.issueBindLink("feishu", "ou_user")).thenReturn(Optional.empty());

        handler.handle(event("text", "{\"text\":\"你好\"}"));

        verify(api).sendText("oc_chat", "你的飞书账号尚未绑定平台用户，请联系管理员绑定后再试。");
        verify(chatTurnService, never()).submit(any(), any(), any(), any(), any());
    }

    @Test
    void unboundUserGetsSelfBindLink() {
        when(identityService.findUserId("feishu", "ou_user")).thenReturn(Optional.empty());
        when(identityBindService.issueBindLink("feishu", "ou_user"))
                .thenReturn(Optional.of("https://ai.example.com/bind-account?code=abc"));

        handler.handle(event("text", "{\"text\":\"你好\"}"));

        verify(api).sendText(eq("oc_chat"), org.mockito.ArgumentMatchers.contains(
                "https://ai.example.com/bind-account?code=abc"));
        verify(chatTurnService, never()).submit(any(), any(), any(), any(), any());
    }

    @Test
    void disabledPlatformUserGetsHint() {
        when(identityService.findUserId("feishu", "ou_user")).thenReturn(Optional.of(2L));
        when(rbacService.loadPrincipal(2L)).thenReturn(Optional.empty());

        handler.handle(event("text", "{\"text\":\"你好\"}"));

        verify(api).sendText("oc_chat", "你的平台账号已停用或不存在，请联系管理员。");
        verify(chatTurnService, never()).submit(any(), any(), any(), any(), any());
    }

    @Test
    void nonTextAndEmptyMessagesAreRejectedWithHint() {
        bindStaff();

        handler.handle(event("image", "{\"image_key\":\"img\"}"));
        verify(api).sendText("oc_chat", "目前只支持文本消息，请直接发送文字。");

        handler.handle(new FeishuMessageEvent("evt-2", "msg-2", "user", "ou_user", "oc_chat",
                "p2p", "text", "{\"text\":\"   \"}"));
        verify(api).sendText("oc_chat", "消息不能为空。");

        verify(chatTurnService, never()).submit(any(), any(), any(), any(), any());
    }

    @Test
    void groupMessageIsRejectedAsUnsupported() {
        handler.handle(new FeishuMessageEvent("evt-1", "msg-1", "user", "ou_user", "oc_group",
                "group", "text", "{\"text\":\"你好\"}"));

        verify(api).sendText("oc_group", "目前只支持与机器人私聊使用，请在私聊窗口发送消息。");
        verify(identityService, never()).findUserId(any(), any());
    }

    @Test
    void botMessageIsIgnored() {
        handler.handle(new FeishuMessageEvent("evt-1", "msg-1", "app", "ou_bot", "oc_chat",
                "p2p", "text", "{\"text\":\"你好\"}"));

        verify(identityService, never()).findUserId(any(), any());
        verify(api, never()).sendText(any(), any());
    }

    @Test
    void conditionRequiresCredentialsAndEnabledSwitch() {
        ConditionContext context = mock(ConditionContext.class);
        Environment env = mock(Environment.class);
        when(context.getEnvironment()).thenReturn(env);
        when(env.getProperty("platform.feishu.enabled", Boolean.class, Boolean.TRUE)).thenReturn(true);
        when(env.getProperty("platform.feishu.app-id", "")).thenReturn("cli_x");
        when(env.getProperty("platform.feishu.app-secret", "")).thenReturn("");
        assertThat(new FeishuConfiguredCondition().matches(context, mock(AnnotatedTypeMetadata.class))).isFalse();

        when(env.getProperty("platform.feishu.app-secret", "")).thenReturn("secret");
        assertThat(new FeishuConfiguredCondition().matches(context, mock(AnnotatedTypeMetadata.class))).isTrue();

        when(env.getProperty("platform.feishu.enabled", Boolean.class, Boolean.TRUE)).thenReturn(false);
        assertThat(new FeishuConfiguredCondition().matches(context, mock(AnnotatedTypeMetadata.class))).isFalse();
    }

    @Test
    void sameUserMessagesOverFivePerSecondAreDroppedWithOneNotice() {
        when(identityService.findUserId("feishu", "ou_user")).thenReturn(Optional.empty());
        when(identityBindService.issueBindLink("feishu", "ou_user")).thenReturn(Optional.empty());

        for (int i = 0; i < 7; i++) {
            handler.handle(new FeishuMessageEvent("evt-" + i, "msg-" + i, "user", "ou_user", "oc_chat",
                    "p2p", "text", "{\"text\":\"你好\"}"));
        }

        // 5 条未绑定提示 + 1 条限流提示（第 7 条仍在冷却内不重复提示）
        verify(api, org.mockito.Mockito.times(6)).sendText(anyString(), anyString());
        verify(api).sendText(eq("oc_chat"), org.mockito.ArgumentMatchers.contains("发送得太快"));
    }

    @Test
    void bindCommandSendsOneTimeLinkWithoutStartingConversation() {
        bindStaff();
        when(userTokenService.issueBindLink(null, 2L))
                .thenReturn("http://platform.local/bind-token?code=abc");

        handler.handle(event("text", "{\"text\":\"/bind\"}"));

        verify(cardService).sendLinkCard(eq("oc_chat"), anyString(),
                eq("http://platform.local/bind-token?code=abc"));
        verify(conversationService, never()).findOrCreate(org.mockito.ArgumentMatchers.anyLong(),
                anyString(), anyString());
        verify(chatTurnService, never()).submit(any(), any(), any(), any(), any());
        verify(cardService, never()).openStreamingSession(anyString(), anyString(), anyString());
    }

    @Test
    void bindCommandAcceptsSourceAndChineseTrigger() {
        bindStaff();
        when(userTokenService.issueBindLink("iot", 2L))
                .thenReturn("http://platform.local/bind-token?code=xyz");

        handler.handle(event("text", "{\"text\":\"绑定令牌 iot\"}"));

        verify(userTokenService).issueBindLink("iot", 2L);
        verify(cardService).sendLinkCard(eq("oc_chat"), anyString(),
                eq("http://platform.local/bind-token?code=xyz"));
        verify(chatTurnService, never()).submit(any(), any(), any(), any(), any());
    }

    @Test
    void bindCommandAcceptsFullWidthSpace() {
        bindStaff();
        when(userTokenService.issueBindLink("meeting-booking", 2L))
                .thenReturn("http://platform.local/bind-token?code=fw");

        handler.handle(event("text", "{\"text\":\"/bind\u3000meeting-booking\"}"));

        verify(userTokenService).issueBindLink("meeting-booking", 2L);
        verify(cardService).sendLinkCard(eq("oc_chat"), anyString(),
                eq("http://platform.local/bind-token?code=fw"));
        verify(chatTurnService, never()).submit(any(), any(), any(), any(), any());
    }

    @Test
    void bindCommandFailureRepliesWithSafeReason() {
        bindStaff();
        when(userTokenService.issueBindLink(null, 2L))
                .thenThrow(new IllegalArgumentException("当前没有启用个人令牌模式的业务系统"));

        handler.handle(event("text", "{\"text\":\"/bind\"}"));

        verify(api).sendText("oc_chat", "当前没有启用个人令牌模式的业务系统");
        verify(chatTurnService, never()).submit(any(), any(), any(), any(), any());
    }
}
