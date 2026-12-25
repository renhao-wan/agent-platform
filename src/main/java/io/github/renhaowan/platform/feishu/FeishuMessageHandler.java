package io.github.renhaowan.platform.feishu;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.renhaowan.platform.agent.auth.ApiClientService;
import io.github.renhaowan.platform.agent.auth.IdentityBindService;
import io.github.renhaowan.platform.agent.auth.RbacService;
import io.github.renhaowan.platform.agent.auth.UserIdentityService;
import io.github.renhaowan.platform.agent.auth.UserPrincipal;
import io.github.renhaowan.platform.agent.chat.ChatTurnService;
import io.github.renhaowan.platform.common.TraceContext;
import io.github.renhaowan.platform.gateway.usertoken.UserTokenService;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Conditional;
import org.springframework.stereotype.Component;

/**
 * 飞书私聊消息接入：幂等去重 → 入站身份查 user_identity → 复用平台会话（client=feishu）
 * → 创建流式卡片 → 交给统一对话调度 {@link ChatTurnService}（与 SSE 共用主循环与闸门）。
 */
@Slf4j
@Component
@Conditional(FeishuConfiguredCondition.class)
public class FeishuMessageHandler {

    private final FeishuApi api;
    private final UserIdentityService userIdentityService;
    private final RbacService rbacService;
    private final FeishuConversationService conversationService;
    private final FeishuCardService cardService;
    private final ChatTurnService chatTurnService;
    private final ObjectMapper mapper;
    private final FeishuEventDeduplicator deduplicator;
    private final FeishuUserRateLimiter rateLimiter;
    private final UserTokenService userTokenService;
    private final IdentityBindService identityBindService;
    private final ApiClientService apiClientService;

    public FeishuMessageHandler(FeishuApi api,
                                FeishuEventDeduplicator deduplicator,
                                FeishuUserRateLimiter rateLimiter,
                                UserIdentityService userIdentityService,
                                RbacService rbacService,
                                FeishuConversationService conversationService,
                                FeishuCardService cardService,
                                ChatTurnService chatTurnService,
                                ObjectMapper mapper,
                                UserTokenService userTokenService,
                                IdentityBindService identityBindService,
                                ApiClientService apiClientService) {
        this.apiClientService = apiClientService;
        this.api = api;
        this.userIdentityService = userIdentityService;
        this.rbacService = rbacService;
        this.conversationService = conversationService;
        this.cardService = cardService;
        this.chatTurnService = chatTurnService;
        this.mapper = mapper;
        this.deduplicator = deduplicator;
        this.rateLimiter = rateLimiter;
        this.userTokenService = userTokenService;
        this.identityBindService = identityBindService;
    }

    public void handle(FeishuMessageEvent event) {
        if (!admitted(event)) {
            return;
        }
        String traceId = TraceContext.newTraceId();
        TraceContext.set(traceId);
        FeishuCardSession card = null;
        try {
            if (apiClientService.findEnabled(FeishuConstants.CLIENT_ID).isEmpty()) {
                // 入口停用：不建会话、不开卡片、不调用模型；只回复一句服务不可用
                log.info("飞书调用方已停用，忽略消息 traceId={} messageId={}", traceId, event.messageId());
                sendTextSafe(event.chatId(), "服务暂不可用，请稍后再试");
                return;
            }
            Optional<TurnRequest> prepared = prepareTurn(event);
            if (prepared.isEmpty()) {
                return;
            }
            TurnRequest turn = prepared.get();
            card = cardService.openStreamingSession(event.chatId(), event.openId(), traceId);
            chatTurnService.submit(turn.principal(), turn.sessionKey(), turn.text(), card, card::finish);
        } catch (Exception e) {
            log.error("处理飞书消息失败 traceId={}：{}", traceId, e.getMessage(), e);
            handleFailure(event.chatId(), traceId, card);
        } finally {
            TraceContext.clear();
        }
    }

    private record TurnRequest(UserPrincipal principal, String sessionKey, String text) {
    }

    /** 入站准入门槛：消息形状、机器人自发忽略、事件幂等与同用户限流。 */
    private boolean admitted(FeishuMessageEvent event) {
        if (event == null || isBlank(event.openId()) || isBlank(event.chatId())) {
            return false;
        }
        // 机器人自己发的消息不处理，避免自回复循环
        if (event.senderType() != null && !"user".equals(event.senderType())) {
            return false;
        }
        if (!deduplicator.firstSeen(event.eventId(), event.messageId())) {
            log.debug("飞书事件重复投递，已忽略 eventId={} messageId={}", event.eventId(), event.messageId());
            return false;
        }
        long now = System.currentTimeMillis();
        if (!rateLimiter.allow(event.openId(), now)) {
            log.warn("飞书用户消息超出限流，已丢弃 messageId={}", event.messageId());
            if (rateLimiter.allowNotice(event.openId(), now)) {
                sendTextSafe(event.chatId(), "你发送得太快了，刚才的消息未被处理，请稍后再发");
            }
            return false;
        }
        return true;
    }

    /** 校验会话类型、身份、文本与绑定指令；需要进入对话循环时返回本轮请求。 */
    private Optional<TurnRequest> prepareTurn(FeishuMessageEvent event) {
        if (event.chatType() != null && !"p2p".equals(event.chatType())) {
            return reject(event.chatId(), "目前只支持与机器人私聊使用，请在私聊窗口发送消息。");
        }
        Optional<Long> boundUid = userIdentityService.findUserId(FeishuConstants.PROVIDER, event.openId());
        if (boundUid.isEmpty()) {
            return reject(event.chatId(), unboundHint(event.openId()));
        }
        UserPrincipal principal = rbacService.loadPrincipal(boundUid.get())
                .map(loaded -> loaded.withClientId(FeishuConstants.CLIENT_ID))
                .orElse(null);
        if (principal == null) {
            return reject(event.chatId(), "你的平台账号已停用或不存在，请联系管理员。");
        }
        String text = extractText(event);
        if (text == null) {
            return reject(event.chatId(), "目前只支持文本消息，请直接发送文字。");
        }
        if (text.isBlank()) {
            return reject(event.chatId(), "消息不能为空。");
        }
        if (isBindCommand(text)) {
            // 平台绑定指令，不进入对话循环也不写入会话历史（避免绑定链接/令牌相关内容进模型上下文）
            handleBindCommand(event.chatId(), principal.uid(), bindCommandSource(text));
            return Optional.empty();
        }
        var conversation = conversationService.findOrCreate(
                principal.uid(), event.openId(), event.chatId());
        return Optional.of(new TurnRequest(principal, conversation.getSessionKey(), text));
    }

    private Optional<TurnRequest> reject(String chatId, String message) {
        sendTextSafe(chatId, message);
        return Optional.empty();
    }

    /** 未绑定提示：能生成一次性链接时给自助绑定引导，未配置公开根地址则回退联系管理员。 */
    private String unboundHint(String openId) {
        return identityBindService.issueBindLink(FeishuConstants.PROVIDER, openId)
                .map(link -> "你的飞书账号尚未绑定平台账号。请在浏览器打开以下一次性链接并登录平台账号完成绑定"
                        + "（10 分钟内有效，请勿转发）：\n" + link)
                .orElse("你的飞书账号尚未绑定平台用户，请联系管理员绑定后再试。");
    }

    private void handleFailure(String chatId, String traceId, FeishuCardSession card) {
        if (card != null) {
            // 卡片已发出但没有进入对话循环：写入错误状态并收尾，避免永远停在「正在思考…」
            try {
                card.error("处理消息时出现异常，请稍后重试");
            } catch (Exception errorEventFailure) {
                log.warn("写入飞书卡片错误状态失败 traceId={}：{}", traceId, errorEventFailure.getMessage());
            }
            try {
                card.finish();
            } catch (Exception finishError) {
                log.warn("异常路径收尾飞书卡片失败 traceId={}：{}", traceId, finishError.getMessage());
            }
        } else {
            sendTextSafe(chatId, "处理消息时出现异常，请稍后重试");
        }
    }

    /** 仅支持 text 消息，返回去掉首尾空白后的文本；非文本返回 null。 */
    private String extractText(FeishuMessageEvent event) {
        if (!"text".equals(event.messageType())) {
            return null;
        }
        try {
            JsonNode node = mapper.readTree(event.contentJson() == null ? "" : event.contentJson());
            String text = node.path("text").asText("");
            return text.strip();
        } catch (Exception e) {
            log.warn("解析飞书文本消息失败 messageId={}：{}", event.messageId(), e.getMessage());
            return null;
        }
    }

    private static boolean isBindCommand(String text) {
        String normalized = normalizeCommandText(text);
        return "/bind".equals(normalized) || normalized.startsWith("/bind ")
                || "绑定令牌".equals(normalized) || normalized.startsWith("绑定令牌 ");
    }

    private static String bindCommandSource(String text) {
        String normalized = normalizeCommandText(text);
        String rest;
        if (normalized.startsWith("/bind ")) {
            rest = normalized.substring("/bind ".length()).strip();
        } else if (normalized.startsWith("绑定令牌 ")) {
            rest = normalized.substring("绑定令牌 ".length()).strip();
        } else {
            rest = "";
        }
        return rest.isEmpty() ? null : rest;
    }

    /** 统一空白形态（含全角空格与制表符），再按命令词切分，避免中文输入法下指令不识别。 */
    private static String normalizeCommandText(String text) {
        if (text == null) {
            return "";
        }
        return text.replaceAll("[\\s\\u3000]+", " ").strip();
    }

    private void handleBindCommand(String chatId, Long userId, String sourceKey) {
        try {
            String link = userTokenService.issueBindLink(sourceKey, userId);
            cardService.sendLinkCard(chatId,
                    "请在浏览器打开以下一次性链接绑定个人令牌（链接请勿转发）：", link);
        } catch (IllegalArgumentException e) {
            sendTextSafe(chatId, e.getMessage());
        } catch (Exception e) {
            log.warn("生成个人令牌绑定链接失败：{}", e.getClass().getSimpleName());
            sendTextSafe(chatId, "生成绑定链接失败，请稍后重试。");
        }
    }

    private void sendTextSafe(String chatId, String text) {
        try {
            api.sendText(chatId, text);
        } catch (Exception e) {
            log.warn("发送飞书提示消息失败 chatId={}：{}", chatId, e.getMessage());
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
