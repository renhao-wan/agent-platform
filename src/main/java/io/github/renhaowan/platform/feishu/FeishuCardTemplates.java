package io.github.renhaowan.platform.feishu;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 飞书卡片 JSON 2.0 模板。 */
public final class FeishuCardTemplates {

    public static final String ANSWER_ELEMENT_ID = "answer_1";
    public static final String PROCESS_ELEMENT_ID = "process_1";
    public static final String PROCESS_TEXT_ELEMENT_ID = "process_text_1";
    public static final String CONFIRM_MSG_ELEMENT_ID = "confirm_msg";
    public static final String CONFIRM_EXPIRED_TEXT = "⏰ 已超时，本次确认已失效，请重新发起请求";
    public static final String INITIAL_ANSWER = "⏳ 正在思考…";
    public static final String EMPTY_ANSWER = "（本轮没有文本回复）";
    public static final String ANSWER_CONTINUED_MARKER = "\n…（后续内容另发）";

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private FeishuCardTemplates() {
    }

    /** 流式正文卡片：只有一个正文区 markdown 元素，开启 streaming_mode；初始显示「正在思考…」占位。 */
    public static String streamingCard() {
        Map<String, Object> card = new LinkedHashMap<>();
        card.put("schema", "2.0");
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("streaming_mode", true);
        config.put("update_multi", true);
        config.put("summary", Map.of("content", "AI 助手正在回复"));
        Map<String, Object> freq = new LinkedHashMap<>();
        freq.put("default", 70);
        freq.put("android", 70);
        freq.put("ios", 70);
        freq.put("pc", 70);
        Map<String, Object> step = new LinkedHashMap<>();
        step.put("default", 1);
        step.put("android", 1);
        step.put("ios", 1);
        step.put("pc", 1);
        Map<String, Object> streamingConfig = new LinkedHashMap<>();
        streamingConfig.put("print_frequency_ms", freq);
        streamingConfig.put("print_step", step);
        streamingConfig.put("print_strategy", "fast");
        config.put("streaming_config", streamingConfig);
        card.put("config", config);
        card.put("body", Map.of("elements", List.of(
                markdownElement(ANSWER_ELEMENT_ID, INITIAL_ANSWER))));
        return toJson(card);
    }

    /** 收尾折叠态卡片：过程文本收进默认折叠的面板，正文区只保留最终回答。 */
    public static String foldedCard(String processText, String answerText) {
        Map<String, Object> card = new LinkedHashMap<>();
        card.put("schema", "2.0");
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("update_multi", true);
        card.put("config", config);
        card.put("body", Map.of("elements", List.of(
                processPanel(processText),
                markdownElement(ANSWER_ELEMENT_ID, answerText))));
        return toJson(card);
    }

    private static Map<String, Object> processPanel(String content) {
        Map<String, Object> panel = new LinkedHashMap<>();
        panel.put("tag", "collapsible_panel");
        panel.put("element_id", PROCESS_ELEMENT_ID);
        panel.put("expanded", false);
        Map<String, Object> title = new LinkedHashMap<>();
        title.put("tag", "plain_text");
        title.put("content", "过程");
        Map<String, Object> header = new LinkedHashMap<>();
        header.put("title", title);
        header.put("vertical_align", "center");
        panel.put("header", header);
        panel.put("elements", List.of(markdownElement(PROCESS_TEXT_ELEMENT_ID, content)));
        return panel;
    }

    /**
     * 敏感操作确认卡片：独立于流式正文卡（流式模式开启期间点击回调后卡片无法立即更新）。
     * 按钮通过 behaviors[].type=callback 回传 token 与批准/拒绝意图。
     */
    public static String confirmCard(String token, String message) {
        String text = message == null || message.isBlank() ? "即将执行敏感操作，请确认" : message;
        Map<String, Object> card = new LinkedHashMap<>();
        card.put("schema", "2.0");
        Map<String, Object> header = new LinkedHashMap<>();
        header.put("template", "orange");
        header.put("title", Map.of("tag", "plain_text", "content", "敏感操作确认"));
        card.put("header", header);
        card.put("body", Map.of("elements", List.of(
                markdownElement(CONFIRM_MSG_ELEMENT_ID, text),
                button("confirm_approve", "确认执行", "primary", token, true),
                button("confirm_reject", "取消", "default", token, false))));
        return toJson(card);
    }

    /** 一次性链接引导卡片：说明文字 + 「打开绑定页」链接按钮（open_url，不产生回调）。 */
    public static String linkCard(String text, String url) {
        Map<String, Object> behavior = new LinkedHashMap<>();
        behavior.put("type", "open_url");
        behavior.put("default_url", url);
        Map<String, Object> button = new LinkedHashMap<>();
        button.put("tag", "button");
        button.put("text", Map.of("tag", "plain_text", "content", "打开绑定页"));
        button.put("type", "primary");
        button.put("behaviors", List.of(behavior));
        Map<String, Object> card = new LinkedHashMap<>();
        card.put("schema", "2.0");
        card.put("body", Map.of("elements", List.of(
                Map.of("tag", "markdown", "content", text),
                button)));
        return toJson(card);
    }

    private static Map<String, Object> markdownElement(String elementId, String content) {
        Map<String, Object> element = new LinkedHashMap<>();
        element.put("tag", "markdown");
        element.put("element_id", elementId);
        element.put("content", content);
        return element;
    }

    private static Map<String, Object> button(String elementId, String label, String type,
                                               String token, boolean approved) {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("action", "feishu_confirm");
        value.put("token", token);
        value.put("approved", approved);
        Map<String, Object> behavior = new LinkedHashMap<>();
        behavior.put("type", "callback");
        behavior.put("value", value);
        Map<String, Object> button = new LinkedHashMap<>();
        button.put("tag", "button");
        button.put("element_id", elementId);
        button.put("text", Map.of("tag", "plain_text", "content", label));
        button.put("type", type);
        button.put("behaviors", List.of(behavior));
        return button;
    }

    private static String toJson(Object value) {
        try {
            return MAPPER.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("构建飞书卡片 JSON 失败", e);
        }
    }
}
