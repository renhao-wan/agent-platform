package io.github.renhaowan.platform.feishu;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.renhaowan.platform.agent.confirm.ConfirmManager;
import io.github.renhaowan.platform.agent.confirm.impl.ConfirmManagerImpl;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class FeishuStreamingCardServiceTest {

    private static final class FakeFeishuApi implements FeishuApi {
        final List<String> createdCards = new CopyOnWriteArrayList<>();
        final List<String> sentCards = new CopyOnWriteArrayList<>();
        final List<String> sentTexts = new CopyOnWriteArrayList<>();
        final List<Update> updates = new CopyOnWriteArrayList<>();
        final List<Integer> closeSequences = new CopyOnWriteArrayList<>();
        final List<Integer> allSequences = new CopyOnWriteArrayList<>();
        final List<String> updatedCards = new CopyOnWriteArrayList<>();
        final List<Integer> updatedCardSequences = new CopyOnWriteArrayList<>();
        final AtomicInteger cardSeq = new AtomicInteger();
        volatile boolean failCreate;
        volatile String failElementId;
        volatile boolean failCardUpdate;

        record Update(String cardId, String elementId, String content, int sequence) {
        }

        @Override
        public String createCard(String cardJson) {
            if (failCreate) {
                throw new FeishuApiException("create failed");
            }
            createdCards.add(cardJson);
            return "card-" + cardSeq.incrementAndGet();
        }

        @Override
        public String sendCard(String chatId, String cardId) {
            sentCards.add(chatId + ":" + cardId);
            return "msg-" + cardId;
        }

        @Override
        public String sendText(String chatId, String text) {
            sentTexts.add(chatId + ":" + text);
            return "text-msg";
        }

        @Override
        public void updateCardElement(String cardId, String elementId, String content, int sequence) {
            if (elementId.equals(failElementId)) {
                throw new FeishuApiException("update failed: " + elementId);
            }
            updates.add(new Update(cardId, elementId, content, sequence));
            allSequences.add(sequence);
        }

        @Override
        public void closeCardStreaming(String cardId, int sequence) {
            closeSequences.add(sequence);
            allSequences.add(sequence);
        }

        @Override
        public void updateCard(String cardId, String cardJson, int sequence) {
            if (failCardUpdate) {
                throw new FeishuApiException("update card failed");
            }
            updatedCards.add(cardJson);
            updatedCardSequences.add(sequence);
            allSequences.add(sequence);
        }
    }

    private FakeFeishuApi api;
    private FeishuCardService service;

    private FeishuCardService createService(ConfirmManager confirmManager, FeishuProperties properties) {
        api = new FakeFeishuApi();
        service = new FeishuCardService(api, properties, confirmManager, new ObjectMapper());
        return service;
    }

    private FeishuProperties fastProperties() {
        FeishuProperties properties = new FeishuProperties();
        properties.setCardFlushIntervalMs(30);
        return properties;
    }

    @AfterEach
    void tearDown() {
        if (service != null) {
            service.shutdown();
        }
    }

    private static void await(BooleanSupplier condition, long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(20);
        }
        assertThat(condition.getAsBoolean()).as("condition within " + timeoutMs + "ms").isTrue();
    }

    @Test
    void answerElementUpdateFailureFallsBackToTextAfterClosingCard() throws Exception {
        createService(new ConfirmManagerImpl(), fastProperties());
        api.failElementId = FeishuCardTemplates.ANSWER_ELEMENT_ID;
        FeishuCardSession session = service.openStreamingSession("oc_chat", "ou_user", "trace-fallback");

        session.answer("完整答案内容");
        session.finish();

        await(() -> !api.closeSequences.isEmpty() && !api.sentTexts.isEmpty(), 2000);
        assertThat(api.sentTexts).anyMatch(t -> t.contains("完整答案内容"));
    }

    @Test
    void confirmCardSendFailureReleasesPendingConfirmAndNotifiesUser() throws Exception {
        ConfirmManagerImpl confirmManager = new ConfirmManagerImpl();
        createService(confirmManager, fastProperties());
        api.failCreate = true;

        service.sendConfirmCard("tok-1", "ou_user", "oc_chat", "确认执行");

        await(() -> api.sentTexts.size() == 1, 2000);
        assertThat(api.sentTexts.get(0)).contains("确认卡片发送失败");
        assertThat(service.handleConfirmClick("ou_user", "tok-1", true).toastType()).isEqualTo("warning");
    }

    @Test
    void eventsAreMergedIntoStreamingCardThenFinalStateSyncedAndClosed() throws Exception {
        createService(new ConfirmManagerImpl(), fastProperties());
        FeishuCardSession session = service.openStreamingSession("oc_chat", "ou_user", "trace-1");

        session.session("s-1");
        session.plan(List.of("search_rooms", "book_room"));
        session.toolCall("search_rooms", "{\"date\":\"2026-12-21\"}");
        session.toolResult("search_rooms", "{\"rooms\":[{\"id\":1}]}");
        session.answerDelta("初版");
        // 高频更新合并：不等刷新连续推送增量
        for (int i = 0; i < 20; i++) {
            session.answerDelta("片段");
        }
        String finalAnswer = "初版" + "片段".repeat(20);
        session.answer(finalAnswer);
        session.done(2, 1234, 100, 20);

        await(() -> !api.closeSequences.isEmpty(), 3000);

        assertThat(api.createdCards).hasSize(1);
        assertThat(api.createdCards.get(0)).contains("\"streaming_mode\":true");
        assertThat(api.sentCards).containsExactly("oc_chat:card-1");
        assertThat(api.closeSequences).hasSize(1);
        assertThat(session.traceId()).isEqualTo("trace-1");
        // 合并刷新：正文更新次数远小于事件次数
        long answerUpdates = api.updates.stream()
                .filter(u -> FeishuCardTemplates.ANSWER_ELEMENT_ID.equals(u.elementId())).count();
        assertThat(answerUpdates).isLessThan(10);

        // 最终态必须落在卡片里（只有正文区，没有状态区）
        FakeFeishuApi.Update lastAnswer = api.updates.stream()
                .filter(u -> FeishuCardTemplates.ANSWER_ELEMENT_ID.equals(u.elementId()))
                .reduce((a, b) -> b).orElseThrow();
        assertThat(lastAnswer.content()).isEqualTo(finalAnswer);
        assertThat(api.updates).allMatch(u -> FeishuCardTemplates.ANSWER_ELEMENT_ID.equals(u.elementId()));

        // 同一张卡的所有操作 sequence 严格递增，关闭流式的 sequence 最大
        for (int i = 1; i < api.allSequences.size(); i++) {
            assertThat(api.allSequences.get(i)).isGreaterThan(api.allSequences.get(i - 1));
        }
        assertThat(api.closeSequences.get(0))
                .isEqualTo(api.allSequences.get(api.allSequences.size() - 1));
    }

    @Test
    void streamedDeltasReachCardBeforeFinalAnswer() throws Exception {
        createService(new ConfirmManagerImpl(), fastProperties());
        FeishuCardSession session = service.openStreamingSession("oc_chat", "ou_user", "trace-delta");

        session.answerDelta("第一段");
        session.answerDelta("第二段");
        await(() -> api.updates.stream().anyMatch(u -> "第一段第二段".equals(u.content())), 2000);

        session.answer("第一段第二段");
        session.done();
        await(() -> !api.closeSequences.isEmpty(), 3000);
    }

    @Test
    void processTextRoundIsFoldedIntoPanelBeforeFinalAnswer() throws Exception {
        createService(new ConfirmManagerImpl(), fastProperties());
        FeishuCardSession session = service.openStreamingSession("oc_chat", "ou_user", "trace-process");

        session.answerDelta("我先查一下");
        session.toolCall("search_rooms", "{}");
        session.toolResult("search_rooms", "{}");
        session.answerDelta("查到了");
        session.answer("查到了");
        session.done(2, 800, 100, 20);

        await(() -> !api.updatedCards.isEmpty(), 3000);
        assertThat(api.closeSequences).hasSize(1);
        assertThat(api.updatedCards).hasSize(1);
        String folded = api.updatedCards.get(0);
        assertThat(folded).contains("\"tag\":\"collapsible_panel\"")
                .contains("\"element_id\":\"process_1\"")
                .contains("\"expanded\":false")
                .contains("我先查一下")
                .contains("\"element_id\":\"answer_1\"")
                .contains("查到了");
        // 关闭流式之后才做折叠重绘，sequence 仍严格递增
        assertThat(api.updatedCardSequences.get(0)).isGreaterThan(api.closeSequences.get(0));
        for (int i = 1; i < api.allSequences.size(); i++) {
            assertThat(api.allSequences.get(i)).isGreaterThan(api.allSequences.get(i - 1));
        }
    }

    @Test
    void foldCardFailureKeepsFinalAnswerOnCard() throws Exception {
        createService(new ConfirmManagerImpl(), fastProperties());
        api.failCardUpdate = true;
        FeishuCardSession session = service.openStreamingSession("oc_chat", "ou_user", "trace-fold-fail");

        session.answerDelta("我先查一下");
        session.toolCall("search_rooms", "{}");
        session.answerDelta("查到了");
        session.answer("查到了");
        session.done();

        await(() -> !api.closeSequences.isEmpty(), 3000);
        // 折叠重绘失败不影响收尾：卡片正文已同步为最终回答
        FakeFeishuApi.Update lastAnswer = api.updates.stream()
                .filter(u -> FeishuCardTemplates.ANSWER_ELEMENT_ID.equals(u.elementId()))
                .reduce((a, b) -> b).orElseThrow();
        assertThat(lastAnswer.content()).isEqualTo("查到了");
        assertThat(api.sentTexts).isEmpty();
    }

    @Test
    void finalSyncStillClosesStreamingWhenOneElementUpdateFails() throws Exception {
        createService(new ConfirmManagerImpl(), fastProperties());
        api.failElementId = FeishuCardTemplates.ANSWER_ELEMENT_ID;
        FeishuCardSession session = service.openStreamingSession("oc_chat", "ou_user", "trace-7");

        session.answer("最终答案");
        session.done(1, 200, 10, 5);

        await(() -> !api.closeSequences.isEmpty(), 3000);
        assertThat(api.closeSequences).hasSize(1);
        assertThat(api.updates).isEmpty();
    }

    @Test
    void oversizedAnswerShowsHeadInCardAndSendsRemainderInChunks() throws Exception {
        FeishuProperties properties = fastProperties();
        properties.setAnswerMaxBytes(120);
        properties.setAnswerChunkMaxBytes(100);
        createService(new ConfirmManagerImpl(), properties);
        FeishuCardSession session = service.openStreamingSession("oc_chat", "ou_user", "trace-2");
        String full = "中文答案".repeat(200);

        session.answer(full);
        session.done();

        await(() -> !api.closeSequences.isEmpty() && !api.sentTexts.isEmpty(), 3000);
        FakeFeishuApi.Update lastAnswer = api.updates.stream()
                .filter(u -> FeishuCardTemplates.ANSWER_ELEMENT_ID.equals(u.elementId()))
                .reduce((a, b) -> b).orElseThrow();
        assertThat(lastAnswer.content()).endsWith(FeishuCardTemplates.ANSWER_CONTINUED_MARKER);
        assertThat(lastAnswer.content().getBytes(java.nio.charset.StandardCharsets.UTF_8).length)
                .isLessThanOrEqualTo(120);

        String shown = lastAnswer.content();
        String prefix = shown.substring(0, shown.length() - FeishuCardTemplates.ANSWER_CONTINUED_MARKER.length());
        StringBuilder sent = new StringBuilder();
        for (String entry : api.sentTexts) {
            String chunk = entry.substring(entry.indexOf(':') + 1);
            assertThat(chunk.getBytes(java.nio.charset.StandardCharsets.UTF_8).length).isLessThanOrEqualTo(100);
            sent.append(chunk);
        }
        assertThat(prefix + sent).isEqualTo(full);
    }

    @Test
    void cardCreationFailureFallsBackToPlainTextReply() throws Exception {
        createService(new ConfirmManagerImpl(), fastProperties());
        api.failCreate = true;
        FeishuCardSession session = service.openStreamingSession("oc_chat", "ou_user", "trace-3");

        session.answer("兜底文本答案");
        session.done();

        await(() -> !api.sentTexts.isEmpty(), 3000);
        assertThat(api.sentTexts).hasSize(1);
        assertThat(api.sentTexts.get(0)).contains("兜底文本答案");
        assertThat(api.closeSequences).isEmpty();
    }

    @Test
    void errorEventIsShownInAnswerAreaWhenNoAnswer() throws Exception {
        createService(new ConfirmManagerImpl(), fastProperties());
        FeishuCardSession session = service.openStreamingSession("oc_chat", "ou_user", "trace-4");

        session.error("系统繁忙，请稍后重试");
        session.done();

        await(() -> !api.closeSequences.isEmpty(), 3000);
        FakeFeishuApi.Update lastAnswer = api.updates.stream()
                .filter(u -> FeishuCardTemplates.ANSWER_ELEMENT_ID.equals(u.elementId()))
                .reduce((a, b) -> b).orElseThrow();
        assertThat(lastAnswer.content()).contains("系统繁忙");
    }

    @Test
    void confirmRequestSendsIndependentCardAndOnlyInitiatorCanApprove() throws Exception {
        ConfirmManager confirmManager = new ConfirmManagerImpl();
        createService(confirmManager, fastProperties());
        FeishuCardSession session = service.openStreamingSession("oc_chat", "ou_user", "trace-5");
        String token = confirmManager.request("s-1", 2L, "cancel_booking", "{\"id\":42}");

        session.confirmRequest(token, "即将执行敏感操作：cancel_booking，请确认");

        // 初始卡 + 独立确认卡（不共用流式正文卡）
        await(() -> api.sentCards.size() >= 2, 3000);
        assertThat(api.createdCards).hasSize(2);
        assertThat(api.createdCards.get(1)).contains("敏感操作确认").contains(token).contains("callback");
        assertThat(api.sentCards.get(0)).endsWith(":card-1");
        assertThat(api.sentCards.get(1)).endsWith(":card-2");

        // 非发起人点击：拒绝且不恢复挂起
        FeishuCardService.ConfirmClickResult other = service.handleConfirmClick("ou_other", token, true);
        assertThat(other.toastType()).isEqualTo("error");
        assertThat(other.message()).contains("无权操作");
        assertThat(confirmManager.pendingOf(token)).isNotNull();

        // 发起人点击确认：恢复挂起，等待中的循环拿到 true
        java.util.concurrent.CompletableFuture<Boolean> waiting = java.util.concurrent.CompletableFuture.supplyAsync(
                () -> confirmManager.await(token, 2));
        Thread.sleep(100);
        FeishuCardService.ConfirmClickResult mine = service.handleConfirmClick("ou_user", token, true);
        assertThat(mine.toastType()).isEqualTo("success");
        assertThat(waiting.get(2, TimeUnit.SECONDS)).isTrue();
        assertThat(confirmManager.pendingOf(token)).isNull();

        // 再次点击同一 token：已失效，提示重新发起
        FeishuCardService.ConfirmClickResult again = service.handleConfirmClick("ou_user", token, true);
        assertThat(again.message()).isEqualTo("已超时，请重新发起");

        session.finish();
        await(() -> !api.closeSequences.isEmpty(), 3000);
    }

    @Test
    void cardShowsThinkingPlaceholderUntilAnswerReplacesIt() throws Exception {
        createService(new ConfirmManagerImpl(), fastProperties());
        FeishuCardSession session = service.openStreamingSession("oc_chat", "ou_user", "trace-done");

        session.answer("答案");
        session.done(3, 1576, 100, 20);

        await(() -> !api.closeSequences.isEmpty(), 3000);
        assertThat(api.createdCards.get(0)).contains(FeishuCardTemplates.INITIAL_ANSWER);
        FakeFeishuApi.Update lastAnswer = api.updates.stream()
                .filter(u -> FeishuCardTemplates.ANSWER_ELEMENT_ID.equals(u.elementId()))
                .reduce((a, b) -> b).orElseThrow();
        assertThat(lastAnswer.content()).isEqualTo("答案");
        assertThat(api.updates).allMatch(u -> FeishuCardTemplates.ANSWER_ELEMENT_ID.equals(u.elementId()));
    }

    @Test
    void linkCardFallsBackToPlainTextWhenCreationFails() {
        createService(new ConfirmManagerImpl(), fastProperties());
        api.failCreate = true;

        service.sendLinkCard("oc_chat", "请打开以下链接", "https://ai.example.com/bind-account?code=x");

        assertThat(api.sentTexts).hasSize(1);
        assertThat(api.sentTexts.get(0)).contains("https://ai.example.com/bind-account?code=x");
    }

    @Test
    void timeoutUpdatesConfirmCardMessage() throws Exception {
        FeishuProperties properties = fastProperties();
        properties.setConfirmTimeoutNoticeDelayMs(60);
        ConfirmManagerImpl confirmManager = new ConfirmManagerImpl();
        createService(confirmManager, properties);
        FeishuCardSession session = service.openStreamingSession("oc_chat", "ou_user", "trace-timeout");
        String token = confirmManager.request("s-1", 2L, "cancel_booking", "{\"id\":42}");
        session.confirmRequest(token, "即将执行敏感操作：cancel_booking，请确认");
        await(() -> api.sentCards.size() >= 2, 3000);

        // 模拟 Agent 循环等待超时（ConfirmManager 清理挂起项）
        assertThat(confirmManager.await(token, 0)).isFalse();

        await(() -> api.updates.stream().anyMatch(u ->
                "card-2".equals(u.cardId())
                        && FeishuCardTemplates.CONFIRM_MSG_ELEMENT_ID.equals(u.elementId())), 3000);
        FakeFeishuApi.Update notice = api.updates.stream()
                .filter(u -> "card-2".equals(u.cardId())
                        && FeishuCardTemplates.CONFIRM_MSG_ELEMENT_ID.equals(u.elementId()))
                .findFirst().orElseThrow();
        assertThat(notice.content()).contains("已超时");

        session.finish();
        await(() -> !api.closeSequences.isEmpty(), 3000);
    }

    @Test
    void clickAfterConfirmTimeoutReturnsExpiredToast() throws Exception {
        ConfirmManager confirmManager = new ConfirmManagerImpl();
        createService(confirmManager, fastProperties());
        FeishuCardSession session = service.openStreamingSession("oc_chat", "ou_user", "trace-6");
        String token = confirmManager.request("s-1", 2L, "cancel_booking", "{\"id\":42}");
        session.confirmRequest(token, "即将执行敏感操作：cancel_booking，请确认");
        await(() -> api.sentCards.size() >= 2, 3000);

        // 模拟等待超时：await(0) 触发 TimeoutException 并清理 pending
        assertThat(confirmManager.await(token, 0)).isFalse();

        FeishuCardService.ConfirmClickResult result = service.handleConfirmClick("ou_user", token, true);
        assertThat(result.toastType()).isEqualTo("warning");
        assertThat(result.message()).isEqualTo("已超时，请重新发起");

        session.finish();
        await(() -> !api.closeSequences.isEmpty(), 3000);
    }
}
