package io.github.renhaowan.platform.feishu;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

class FeishuCardTemplatesTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void streamingCardIsJson20WithTwoMarkdownElements() throws Exception {
        JsonNode card = mapper.readTree(FeishuCardTemplates.streamingCard());

        assertThat(card.path("schema").asText()).isEqualTo("2.0");
        assertThat(card.path("config").path("streaming_mode").asBoolean()).isTrue();
        assertThat(card.path("config").path("streaming_config").path("print_strategy").asText())
                .isEqualTo("fast");
        JsonNode elements = card.path("body").path("elements");
        assertThat(elements).hasSize(2);
        assertThat(elements.get(0).path("tag").asText()).isEqualTo("markdown");
        assertThat(elements.get(0).path("element_id").asText()).isEqualTo(FeishuCardTemplates.STATUS_ELEMENT_ID);
        assertThat(elements.get(1).path("element_id").asText()).isEqualTo(FeishuCardTemplates.ANSWER_ELEMENT_ID);
    }

    @Test
    void linkCardHasMarkdownAndOpenUrlButton() throws Exception {
        JsonNode card = mapper.readTree(FeishuCardTemplates.linkCard(
                "请在浏览器打开以下链接", "https://ai.example.com/bind-token?code=abc"));

        assertThat(card.path("schema").asText()).isEqualTo("2.0");
        JsonNode elements = card.path("body").path("elements");
        assertThat(elements.get(0).path("tag").asText()).isEqualTo("markdown");
        JsonNode button = elements.get(1);
        assertThat(button.path("tag").asText()).isEqualTo("button");
        assertThat(button.path("behaviors").get(0).path("type").asText()).isEqualTo("open_url");
        assertThat(button.path("behaviors").get(0).path("default_url").asText())
                .isEqualTo("https://ai.example.com/bind-token?code=abc");
    }

    @Test
    void confirmCardHasIndependentCallbackButtons() throws Exception {
        JsonNode card = mapper.readTree(FeishuCardTemplates.confirmCard("tok-1", "即将执行：cancel_booking"));

        assertThat(card.path("schema").asText()).isEqualTo("2.0");
        assertThat(card.path("header").path("title").path("content").asText()).isEqualTo("敏感操作确认");
        JsonNode elements = card.path("body").path("elements");
        assertThat(elements.get(0).path("content").asText()).contains("cancel_booking");
        assertThat(elements.get(0).path("element_id").asText())
                .isEqualTo(FeishuCardTemplates.CONFIRM_MSG_ELEMENT_ID);

        JsonNode approve = elements.get(1);
        assertThat(approve.path("tag").asText()).isEqualTo("button");
        assertThat(approve.path("behaviors").get(0).path("type").asText()).isEqualTo("callback");
        JsonNode value = approve.path("behaviors").get(0).path("value");
        assertThat(value.path("token").asText()).isEqualTo("tok-1");
        assertThat(value.path("approved").asBoolean()).isTrue();

        JsonNode reject = elements.get(2);
        assertThat(reject.path("behaviors").get(0).path("value").path("approved").asBoolean()).isFalse();
    }
}
