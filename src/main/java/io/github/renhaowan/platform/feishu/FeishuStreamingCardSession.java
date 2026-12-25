package io.github.renhaowan.platform.feishu;

import java.util.ArrayList;
import java.util.Collection;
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
 *   <li>卡片只有一个正文区：初始显示「正在思考…」占位，answer 到达后替换占位并流式输出；
 *       plan/tool_call/tool_result/确认等待等过程信息不上卡片（确认另有独立确认卡片）；</li>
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

    private final StringBuilder answer = new StringBuilder();
    /** 当前模型轮的增量累积：answer() 定稿时按全文替换，toolCall() 时收束为过程文本。 */
    private final StringBuilder round = new StringBuilder();
    /** 已完成过程轮的文本（toolCall 收束时归档）；收尾时放进折叠面板。 */
    private final StringBuilder process = new StringBuilder();
    /** answer() 定稿的最终回答；未定稿（错误收尾等）为 null，收尾不做折叠重绘。 */
    private String finalAnswer;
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
    private String lastSentAnswer = FeishuCardTemplates.INITIAL_ANSWER;

    FeishuStreamingCardSession(FeishuCardService service, String chatId, String openId, String traceId) {
        this.service = service;
        this.api = service.api();
        this.properties = service.properties();
        this.scheduler = service.scheduler();
        this.chatId = chatId;
        this.openId = openId;
        this.traceId = traceId;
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
        // 卡片只展示正文，计划不展示
    }

    @Override
    public void toolCall(String tool, String argumentsJson) {
        // 卡片只展示正文；进入工具调用意味着本轮文本是过程说明，收束成独立段落
        synchronized (stateLock) {
            appendRoundBreakLocked();
        }
        scheduleFlushIfDirty();
    }

    @Override
    public void toolResult(String tool, String summary) {
        // 卡片只展示正文，工具结果摘要不展示
    }

    @Override
    public void confirmRequest(String token, String message) {
        synchronized (stateLock) {
            confirmTokens.add(token);
        }
        service.sendConfirmCard(token, openId, chatId, message);
    }

    @Override
    public void answerDelta(String delta) {
        if (delta == null || delta.isEmpty()) {
            return;
        }
        synchronized (stateLock) {
            answer.append(delta);
            round.append(delta);
            version++;
        }
        scheduleFlushIfDirty();
    }

    @Override
    public void answer(String content) {
        String text = content == null ? "" : content;
        synchronized (stateLock) {
            // 本轮增量已实时上过卡：定稿时用完整文本替换本轮累积
            answer.setLength(answer.length() - round.length());
            answer.append(text);
            round.setLength(0);
            finalAnswer = text;
            version++;
        }
        scheduleFlushIfDirty();
    }

    @Override
    public void error(String message) {
        String line = "⚠️ " + (message == null || message.isBlank() ? "发生未知错误" : message);
        synchronized (stateLock) {
            round.setLength(0);
            if (answer.length() > 0) {
                answer.append("\n\n");
            }
            answer.append(line);
            version++;
        }
        scheduleFlushIfDirty();
    }

    private void appendRoundBreakLocked() {
        if (round.length() > 0) {
            if (process.length() > 0) {
                process.append("\n\n");
            }
            process.append(round);
            round.setLength(0);
            answer.append("\n\n");
            version++;
        }
    }

    @Override
    public void done() {
        finish();
    }

    @Override
    public void done(int steps, long elapsedMs, int promptTokens, int completionTokens) {
        // 完成后只展示正文：不追加统计行，占位文案在渲染正文时被替换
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

    /** 合并刷新：只发送相对上次已发送快照有变化的正文。 */
    private void flushMerged() {
        synchronized (apiLock) {
            if (streamingClosed) {
                return;
            }
            String cid;
            long capturedVersion;
            String answerText;
            synchronized (stateLock) {
                if (cardId == null || version == sentVersion) {
                    return;
                }
                cid = cardId;
                capturedVersion = version;
                answerText = renderAnswerLocked();
            }
            try {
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
        String fullAnswerText;
        String finalText;
        String processText;
        List<String> tokens;
        synchronized (stateLock) {
            if (finalized) {
                return;
            }
            finalized = true;
            cid = cardId;
            fullAnswerText = answer.toString();
            finalText = finalAnswer;
            processText = process.toString().trim();
            tokens = new ArrayList<>(confirmTokens);
        }
        service.forgetConfirms(tokens);

        if (cid == null) {
            sendFallbackTexts(fullAnswerText.isBlank() ? FeishuCardTemplates.EMPTY_ANSWER : fullAnswerText);
            return;
        }
        // 有过程轮且最终回答已定稿：收尾把过程收进折叠面板，正文区只保留最终回答
        boolean foldProcess = finalText != null && !processText.isBlank();
        String bodyText = foldProcess ? finalText : fullAnswerText;
        boolean hasAnswer = !bodyText.isBlank();
        String answerText;
        String answerRemainder = "";
        if (!hasAnswer) {
            answerText = FeishuCardTemplates.EMPTY_ANSWER;
        } else {
            FeishuTexts.Split split = FeishuTexts.splitUtf8(bodyText,
                    properties.getAnswerMaxBytes(), FeishuCardTemplates.ANSWER_CONTINUED_MARKER);
            answerText = split.shown();
            answerRemainder = split.remainder();
        }
        boolean answerSynced = true;
        synchronized (apiLock) {
            if (streamingClosed) {
                return;
            }
            // 答案区更新先重试一次，仍失败则在关流后补发文本，避免用户永远看不到完整回答
            answerSynced = updateAnswerWithRetry(cid, answerText);
            try {
                api.closeCardStreaming(cid, ++sequence);
                streamingClosed = true;
            } catch (Exception e) {
                log.warn("关闭飞书卡片流式失败 traceId={}：{}", traceId, e.getMessage());
            }
            if (answerSynced && foldProcess) {
                try {
                    String processShown = FeishuTexts.truncateUtf8(processText, properties.getProcessMaxBytes());
                    api.updateCard(cid,
                            FeishuCardTemplates.foldedCard(processShown, answerText), ++sequence);
                } catch (Exception e) {
                    // 重绘失败只损失折叠效果（卡片仍是最终回答），不降级也不打断流程
                    log.warn("收尾折叠过程卡片失败 traceId={}：{}", traceId, e.getMessage());
                }
            }
        }
        if (!answerSynced) {
            log.warn("收尾更新答案区失败，改发文本兜底 traceId={}", traceId);
            sendFallbackTexts(fullAnswerText.isBlank() ? FeishuCardTemplates.EMPTY_ANSWER : fullAnswerText);
            return;
        }
        if (!answerRemainder.isBlank()) {
            sendTextChunks(answerRemainder);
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

    private String renderAnswerLocked() {
        String text = answer.toString();
        if (text.isBlank()) {
            return FeishuCardTemplates.INITIAL_ANSWER;
        }
        return FeishuTexts.splitUtf8(text, properties.getAnswerMaxBytes(),
                FeishuCardTemplates.ANSWER_CONTINUED_MARKER).shown();
    }
}
