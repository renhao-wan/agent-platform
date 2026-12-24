package io.github.renhaowan.platform.feishu;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.renhaowan.platform.agent.confirm.ConfirmManager;
import jakarta.annotation.PreDestroy;
import java.util.Collection;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Conditional;
import org.springframework.stereotype.Component;

/**
 * 飞书卡片服务：流式正文卡片的创建/刷新调度，独立确认卡片的发送与点击校验。
 * <p>
 * 确认点击校验放在内存里的 pendingConfirms（confirmToken → 发起人 open_id + chat_id），
 * 不查库、不调外部接口，保证 card.action.trigger 回调在 3 秒内应答。
 */
@Slf4j
@Component
@Conditional(FeishuConfiguredCondition.class)
public class FeishuCardService {

    public record ConfirmClickResult(String toastType, String message) {
    }

    private static final class PendingConfirm {
        final String openId;
        final String chatId;
        final String message;
        volatile String cardId;
        final AtomicInteger sequence = new AtomicInteger();

        PendingConfirm(String openId, String chatId, String message) {
            this.openId = openId;
            this.chatId = chatId;
            this.message = message;
        }
    }

    private final FeishuApi api;
    private final FeishuProperties properties;
    private final ConfirmManager confirmManager;
    private final ObjectMapper mapper;
    private final ScheduledExecutorService scheduler;
    private final Map<String, PendingConfirm> pendingConfirms = new ConcurrentHashMap<>();

    public FeishuCardService(FeishuApi api, FeishuProperties properties,
                             ConfirmManager confirmManager, ObjectMapper mapper) {
        this.api = api;
        this.properties = properties;
        this.confirmManager = confirmManager;
        this.mapper = mapper;
        AtomicInteger seq = new AtomicInteger();
        this.scheduler = Executors.newScheduledThreadPool(2, r -> {
            Thread thread = new Thread(r, "feishu-card-" + seq.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        });
    }

    FeishuApi api() {
        return api;
    }

    FeishuProperties properties() {
        return properties;
    }

    ObjectMapper mapper() {
        return mapper;
    }

    ScheduledExecutorService scheduler() {
        return scheduler;
    }

    /** 创建流式正文卡片会话：建卡片实体并发出首条卡片消息（失败降级为结束时发文本）。 */
    public FeishuCardSession openStreamingSession(String chatId, String openId, String traceId) {
        FeishuStreamingCardSession session = new FeishuStreamingCardSession(this, chatId, openId, traceId);
        session.open();
        return session;
    }

    /** 记录确认发起人并发送一张独立的确认卡片（不阻塞调用线程）。 */
    void sendConfirmCard(String token, String openId, String chatId, String message) {
        PendingConfirm pending = new PendingConfirm(openId, chatId, message);
        pendingConfirms.put(token, pending);
        try {
            scheduler.execute(() -> {
                try {
                    String cardId = api.createCard(FeishuCardTemplates.confirmCard(token, message));
                    pending.cardId = cardId;
                    api.sendCard(chatId, cardId);
                    scheduleConfirmTimeoutNotice(token, pending);
                } catch (Exception e) {
                    log.warn("发送飞书确认卡片失败 chatId={}：{}", chatId, e.getMessage());
                    handleConfirmSendFailure(token, chatId);
                }
            });
        } catch (RejectedExecutionException e) {
            log.warn("发送飞书确认卡片被拒绝（服务关闭中）chatId={}", chatId);
            handleConfirmSendFailure(token, chatId);
        }
    }

    /** 确认超时后把确认卡片文案改成已超时（仅当挂起项仍在且未被点击时更新）。 */
    private void scheduleConfirmTimeoutNotice(String token, PendingConfirm pending) {
        try {
            long delay = Math.max(0L, properties.getConfirmTimeoutNoticeDelayMs());
            scheduler.schedule(() -> expireConfirmCard(token, pending), delay, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException e) {
            log.debug("调度确认超时卡片更新被拒绝（服务关闭中）");
        }
    }

    private void expireConfirmCard(String token, PendingConfirm pending) {
        if (pending.cardId == null || !pendingConfirms.remove(token, pending)
                || confirmManager.pendingOf(token) != null) {
            return;
        }
        try {
            api.updateCardElement(pending.cardId, FeishuCardTemplates.CONFIRM_MSG_ELEMENT_ID,
                    FeishuCardTemplates.CONFIRM_EXPIRED_TEXT, pending.sequence.incrementAndGet());
        } catch (Exception e) {
            log.warn("更新飞书确认卡片超时文案失败：{}", e.getMessage());
        }
    }

    /** 确认卡发送失败：撤销待确认登记、立即解除挂起并文本告知用户，不让用户空等到超时。 */
    private void handleConfirmSendFailure(String token, String chatId) {
        pendingConfirms.remove(token);
        confirmManager.complete(token, false);
        try {
            api.sendText(chatId, "确认卡片发送失败，请重新发送你的请求");
        } catch (Exception e) {
            log.warn("发送确认失败提示也失败 chatId={}：{}", chatId, e.getMessage());
        }
    }

    /** 发送一次性链接引导卡片；创建失败降级为纯文本（文字 + 链接）。 */
    public void sendLinkCard(String chatId, String text, String url) {
        try {
            String cardId = api.createCard(FeishuCardTemplates.linkCard(text, url));
            api.sendCard(chatId, cardId);
        } catch (Exception e) {
            log.warn("发送飞书链接卡片失败 chatId={}，降级为文本：{}", chatId, e.getMessage());
            try {
                api.sendText(chatId, text + "\n" + url);
            } catch (Exception fallbackError) {
                log.warn("发送飞书链接文本失败 chatId={}：{}", chatId, fallbackError.getMessage());
            }
        }
    }

    void forgetConfirms(Collection<String> tokens) {
        if (tokens != null) {
            tokens.forEach(pendingConfirms::remove);
        }
    }

    /**
     * 处理卡片的确认/拒绝点击。校验顺序：是否仍待确认（超时）→ 点击者是否发起人 → 恢复挂起的循环。
     * 超时（ConfirmManager 已清理）与重复点击统一提示重新发起。
     */
    public ConfirmClickResult handleConfirmClick(String operatorOpenId, String token, boolean approved) {
        if (token == null || token.isBlank()) {
            return new ConfirmClickResult("warning", "无效的确认操作，请重新发起");
        }
        PendingConfirm pending = pendingConfirms.get(token);
        if (pending == null) {
            return new ConfirmClickResult("warning", "已超时，请重新发起");
        }
        if (pending.openId == null || !pending.openId.equals(operatorOpenId)) {
            return new ConfirmClickResult("error", "无权操作：只有发起人可以确认");
        }
        if (confirmManager.pendingOf(token) == null) {
            pendingConfirms.remove(token);
            return new ConfirmClickResult("warning", "已超时，请重新发起");
        }
        boolean completed = confirmManager.complete(token, approved);
        pendingConfirms.remove(token);
        if (!completed) {
            return new ConfirmClickResult("warning", "已超时，请重新发起");
        }
        return approved
                ? new ConfirmClickResult("success", "已确认，继续执行")
                : new ConfirmClickResult("info", "已拒绝，操作已取消");
    }

    @PreDestroy
    public void shutdown() {
        scheduler.shutdownNow();
    }
}
