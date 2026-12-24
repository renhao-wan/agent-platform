package io.github.renhaowan.platform.feishu;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;

/**
 * 一张流式正文卡片的会话状态机：
 * <ul>
 *   <li>plan/tool_call/tool_result/confirm_request/error/done 写入状态区，answer 写入正文区；</li>
 *   <li>事件高频到达时按 {@code card-flush-interval-ms} 合并刷新（单卡操作上限 10 次/秒）；</li>
 *   <li>每次 CardKit 调用 sequence 严格递增（在 apiLock 内分配，保证同卡操作串行）；</li>
 *   <li>结束后强制同步最终态并 PATCH 关闭 streaming_mode；创建失败时降级为发纯文本。</li>
 * </ul>
 * 所有事件回调都不向调用方抛异常：卡片失败不能中断 Agent 循环。
 */
@Slf4j
class FeishuStreamingCardSession implements FeishuCardSession {

    private final FeishuCardService service;
    private final FeishuApi api;
    private final FeishuProperties properties;
    private final ScheduledExecutorService scheduler;
    private final String chatId;
    private final String openId;
    private final String traceId;

    /** 状态锁：只保护内存状态，绝不跨锁做网络 IO。 */
    private final Object stateLock = new Object();
    /** API 锁：保证同一张卡的 CardKit 调用串行、sequence 严格递增。 */
    private final Object apiLock = new Object();

    private final Deque<String> statusLines = new ArrayDeque<>();
    private int omittedStatusLines;
    private final StringBuilder answer = new StringBuilder();
    private final Set<String> confirmTokens = new LinkedHashSet<>();

    private String cardId;
    private boolean opened;
    private boolean flushScheduled;
    private boolean finishRequested;
    private boolean finalized;
    private boolean fallbackSent;
    private long version;
    private long sentVersion;

    /** 以下字段只在 apiLock 内读写。 */
    private int sequence;
    private boolean streamingClosed;
    private String lastSentStatus = FeishuCardTemplates.INITIAL_STATUS;
    private String lastSentAnswer = FeishuCardTemplates.INITIAL_ANSWER;

    FeishuStreamingCardSession(FeishuCardService service, String chatId, String openId, String traceId) {
        this.service = service;
        this.api = service.api();
        this.properties = service.properties();
        this.scheduler = service.scheduler();
        this.chatId = chatId;
        this.openId = openId;
        this.traceId = traceId;
        this.statusLines.add(FeishuCardTemplates.INITIAL_STATUS);
    }

    /** 创建卡片实体并发送首条卡片消息；失败时后续走纯文本降级。 */
    void open() {
        String createdId;
        try {
            createdId = api.createCard(FeishuCardTemplates.streamingCard());
            api.sendCard(chatId, createdId);
            log.info("飞书流式卡片已发送 traceId={}", traceId);
        } catch (Exception e) {
            createdId = null;
            log.warn("飞书流式卡片创建/发送失败，降级为文本回复 traceId={}：{}", traceId, e.getMessage());
        }
        synchronized (stateLock) {
            this.cardId = createdId;
            this.opened = true;
        }
    }

    @Override
    public String traceId() {
        return traceId;
    }

    @Override
    public Collection<String> confirmTokens() {
        synchronized (stateLock) {
            return new ArrayList<>(confirmTokens);
        }
    }

    @Override
    public void session(String sessionKey) {
        // 会话 key 不需要展示在卡片里
    }

    @Override
    public void plan(List<String> steps) {
        if (steps != null && !steps.isEmpty()) {
            appendStatus("**计划**：" + String.join(" → ", steps));
        }
    }

    @Override
    public void toolCall(String tool, String argumentsJson) {
        String args = FeishuTexts.oneLine(argumentsJson, 120);
        appendStatus("- 调用工具 `" + safe(tool) + "`" + (args.isBlank() ? "" : " " + args));
    }

    @Override
    public void toolResult(String tool, String summary) {
        appendStatus("  - 结果：" + FeishuTexts.oneLine(summary, 160));
    }

    @Override
    public void confirmRequest(String token, String message) {
        synchronized (stateLock) {
            confirmTokens.add(token);
        }
        service.sendConfirmCard(token, openId, chatId, message);
        appendStatus("⏳ 等待确认：" + FeishuTexts.oneLine(message, 120));
    }

    private void appendStatus(String line) {
        synchronized (stateLock) {
            // 只有占位文案时先移除，避免「正在思考」一直留在最终状态里
            if (statusLines.size() == 1
                    && FeishuCardTemplates.INITIAL_STATUS.equals(statusLines.peekFirst())) {
                statusLines.removeFirst();
            }
            int limit = Math.max(1, properties.getStatusRecentLines());
            if (statusLines.size() >= limit) {
                statusLines.removeFirst();
                omittedStatusLines++;
            }
            statusLines.addLast(line);
            version++;
        }
        scheduleFlushIfDirty();
    }

    @Override
    public void answer(String content) {
        synchronized (stateLock) {
            answer.setLength(0);
            if (content != null) {
                answer.append(content);
            }
            version++;
        }
        scheduleFlushIfDirty();
    }

    @Override
    public void error(String message) {
        String line = "⚠️ " + (message == null || message.isBlank() ? "发生未知错误" : message);
        synchronized (stateLock) {
            if (answer.length() > 0) {
                answer.append("\n\n");
            }
            answer.append(line);
            version++;
        }
        scheduleFlushIfDirty();
    }

    @Override
    public void done() {
        finish();
    }

    @Override
    public void done(int steps, long elapsedMs, int promptTokens, int completionTokens) {
        // 完成后只展示正文：不追加统计行，占位状态在收尾渲染时清空
        finish();
    }

    @Override
    public boolean isClosed() {
        // 卡片发送失败不中断循环
        return false;
    }

    private void scheduleFlushIfDirty() {
        synchronized (stateLock) {
            if (!opened || finishRequested || cardId == null || flushScheduled || version == sentVersion) {
                return;
            }
            flushScheduled = true;
        }
        try {
            long delay = Math.max(0L, properties.getCardFlushIntervalMs());
            scheduler.schedule(this::runScheduledFlush, delay, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException e) {
            synchronized (stateLock) {
                flushScheduled = false;
            }
        }
    }

    private void runScheduledFlush() {
        synchronized (stateLock) {
            flushScheduled = false;
            if (finishRequested) {
                return;
            }
        }
        flushMerged();
    }

    /** 合并刷新：只发送相对上次已发送快照有变化的元素。 */
    private void flushMerged() {
        synchronized (apiLock) {
            if (streamingClosed) {
                return;
            }
            String cid;
            long capturedVersion;
            String statusText;
            String answerText;
            synchronized (stateLock) {
                if (cardId == null || version == sentVersion) {
                    return;
                }
                cid = cardId;
                capturedVersion = version;
                statusText = renderStatusLocked();
                answerText = renderAnswerLocked();
            }
            try {
                if (!statusText.equals(lastSentStatus)) {
                    api.updateCardElement(cid, FeishuCardTemplates.STATUS_ELEMENT_ID, statusText, ++sequence);
                    lastSentStatus = statusText;
                }
                if (!answerText.equals(lastSentAnswer)) {
                    api.updateCardElement(cid, FeishuCardTemplates.ANSWER_ELEMENT_ID, answerText, ++sequence);
                    lastSentAnswer = answerText;
                }
                synchronized (stateLock) {
                    sentVersion = Math.max(sentVersion, capturedVersion);
                }
            } catch (Exception e) {
                // 失败时保留 dirty 状态，后续事件/收尾还会重试；不打断 Agent 循环
                log.warn("更新飞书卡片失败 traceId={}：{}", traceId, e.getMessage());
            }
        }
        scheduleFlushIfDirty();
    }

    @Override
    public void finish() {
        synchronized (stateLock) {
            if (finishRequested) {
                return;
            }
            finishRequested = true;
        }
        try {
            scheduler.execute(this::finalizeCard);
        } catch (RejectedExecutionException e) {
            finalizeCard();
        }
    }

    private void finalizeCard() {
        String cid;
        String statusText;
        String fullAnswerText;
        List<String> tokens;
        synchronized (stateLock) {
            if (finalized) {
                return;
            }
            finalized = true;
            cid = cardId;
            statusText = renderStatusLocked();
            fullAnswerText = answer.toString();
            tokens = new ArrayList<>(confirmTokens);
        }
        service.forgetConfirms(tokens);

        if (cid == null) {
            sendFallbackTexts(fullAnswerText.isBlank() ? statusText : fullAnswerText);
            return;
        }
        boolean hasAnswer = !fullAnswerText.isBlank();
        String answerText;
        String answerRemainder = "";
        if (!hasAnswer) {
            answerText = FeishuCardTemplates.EMPTY_ANSWER;
        } else {
            FeishuTexts.Split split = FeishuTexts.splitUtf8(fullAnswerText,
                    properties.getAnswerMaxBytes(), FeishuCardTemplates.ANSWER_CONTINUED_MARKER);
            answerText = split.shown();
            answerRemainder = split.remainder();
        }
        boolean answerSynced = true;
        synchronized (apiLock) {
            if (streamingClosed) {
                return;
            }
            // 状态区更新失败只记日志；答案区更新失败先重试一次，仍失败则在关流后补发文本，避免用户永远看不到完整回答
            updateElementBestEffort(cid, FeishuCardTemplates.STATUS_ELEMENT_ID, statusText);
            answerSynced = updateAnswerWithRetry(cid, answerText);
            try {
                api.closeCardStreaming(cid, ++sequence);
                streamingClosed = true;
            } catch (Exception e) {
                log.warn("关闭飞书卡片流式失败 traceId={}：{}", traceId, e.getMessage());
            }
        }
        if (!answerSynced) {
            log.warn("收尾更新答案区失败，改发文本兜底 traceId={}", traceId);
            sendFallbackTexts(hasAnswer ? fullAnswerText : statusText);
            return;
        }
        if (!answerRemainder.isBlank()) {
            sendTextChunks(answerRemainder);
        }
    }

    /** 收尾阶段的元素更新：失败只记日志；sequence 照常递增，后续调用仍严格递增。 */
    private void updateElementBestEffort(String cardId, String elementId, String content) {
        try {
            api.updateCardElement(cardId, elementId, content, ++sequence);
        } catch (Exception e) {
            log.warn("收尾更新飞书卡片元素 {} 失败 traceId={}：{}", elementId, traceId, e.getMessage());
        }
    }

    private boolean updateAnswerWithRetry(String cardId, String content) {
        for (int attempt = 1; attempt <= 2; attempt++) {
            try {
                api.updateCardElement(cardId, FeishuCardTemplates.ANSWER_ELEMENT_ID, content, ++sequence);
                return true;
            } catch (Exception e) {
                log.warn("收尾更新飞书卡片答案失败 attempt={} traceId={}：{}", attempt, traceId, e.getMessage());
            }
        }
        return false;
    }

    private void sendFallbackTexts(String text) {
        synchronized (stateLock) {
            if (fallbackSent) {
                return;
            }
            fallbackSent = true;
        }
        for (String chunk : FeishuTexts.chunksUtf8(text, properties.getAnswerChunkMaxBytes())) {
            try {
                api.sendText(chatId, chunk);
            } catch (Exception e) {
                log.warn("飞书文本降级回复失败 traceId={}：{}", traceId, e.getMessage());
                return;
            }
        }
    }

    private void sendTextChunks(String remainder) {
        for (String chunk : FeishuTexts.chunksUtf8(remainder, properties.getAnswerChunkMaxBytes())) {
            try {
                api.sendText(chatId, chunk);
            } catch (Exception e) {
                log.warn("补发长回答剩余内容失败 traceId={}：{}", traceId, e.getMessage());
                return;
            }
        }
    }

    private String renderStatusLocked() {
        // 收尾时如果只有「正在思考」占位（没有工具/计划进度），清空状态区，只留正文
        if (finishRequested && omittedStatusLines == 0 && statusLines.size() == 1
                && FeishuCardTemplates.INITIAL_STATUS.equals(statusLines.peekFirst())) {
            return "";
        }
        StringBuilder text = new StringBuilder();
        if (omittedStatusLines > 0) {
            text.append("…更早 ").append(omittedStatusLines).append(" 条已省略\n");
        }
        text.append(String.join("\n", statusLines));
        return FeishuTexts.truncateUtf8FromHead(text.toString(), properties.getStatusMaxBytes());
    }

    private String renderAnswerLocked() {
        String text = answer.toString();
        if (text.isBlank()) {
            return FeishuCardTemplates.INITIAL_ANSWER;
        }
        return FeishuTexts.splitUtf8(text, properties.getAnswerMaxBytes(),
                FeishuCardTemplates.ANSWER_CONTINUED_MARKER).shown();
    }

    private static String safe(String value) {
        return value == null ? "unknown" : value;
    }
}
