package io.github.renhaowan.platform.feishu;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.patchRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.putRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * LarkFeishuApi 走真实官方 SDK（WireMock 模拟飞书 Open API）：
 * 验证 token 自动获取、CardKit 建卡/更新/关流式、IM 发卡片消息的路径与请求体。
 */
class LarkFeishuApiTest {

    private WireMockServer feishu;
    private LarkFeishuApi api;
    private final ObjectMapper mapper = new ObjectMapper();

    @BeforeEach
    void start() {
        feishu = new WireMockServer(options().dynamicPort());
        feishu.start();
        FeishuProperties properties = new FeishuProperties();
        properties.setAppId("cli_test_" + System.nanoTime());
        properties.setAppSecret("secret_test");
        properties.setOpenBaseUrl("http://localhost:" + feishu.port());
        api = new LarkFeishuApi(properties, mapper);
        feishu.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(
                        urlPathEqualTo("/open-apis/auth/v3/tenant_access_token/internal"))
                .willReturn(okJson("{\"code\":0,\"msg\":\"ok\",\"tenant_access_token\":\"t-test\",\"expire\":7200}")));
    }

    @AfterEach
    void stop() {
        feishu.stop();
    }

    private static ResponseDefinitionBuilder okJson(String body) {
        return aResponse().withStatus(200).withHeader("Content-Type", "application/json").withBody(body);
    }

    @Test
    void cardKitAndMessageCallsUseExpectedEndpointsAndPayloads() throws Exception {
        feishu.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(
                        urlPathEqualTo("/open-apis/cardkit/v1/cards"))
                .willReturn(okJson("{\"code\":0,\"msg\":\"success\",\"data\":{\"card_id\":\"card_123\"}}")));
        feishu.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(
                        urlPathEqualTo("/open-apis/im/v1/messages"))
                .willReturn(okJson("{\"code\":0,\"msg\":\"success\",\"data\":{\"message_id\":\"om_1\"}}")));
        feishu.stubFor(com.github.tomakehurst.wiremock.client.WireMock.put(
                        urlPathEqualTo("/open-apis/cardkit/v1/cards/card_123/elements/status_1/content"))
                .willReturn(okJson("{\"code\":0,\"msg\":\"success\",\"data\":{}}")));
        feishu.stubFor(com.github.tomakehurst.wiremock.client.WireMock.patch(
                        urlPathEqualTo("/open-apis/cardkit/v1/cards/card_123/settings"))
                .willReturn(okJson("{\"code\":0,\"msg\":\"success\",\"data\":{}}")));

        String cardJson = FeishuCardTemplates.streamingCard();
        assertThat(api.createCard(cardJson)).isEqualTo("card_123");
        assertThat(api.sendCard("oc_chat", "card_123")).isEqualTo("om_1");
        api.updateCardElement("card_123", "status_1", "**计划**", 1);
        api.closeCardStreaming("card_123", 2);

        feishu.verify(postRequestedFor(urlPathEqualTo("/open-apis/cardkit/v1/cards"))
                .withHeader("Authorization", containing("Bearer t-test"))
                .withRequestBody(containing("\"type\":\"card_json\""))
                .withRequestBody(containing("streaming_mode")));
        feishu.verify(postRequestedFor(urlPathEqualTo("/open-apis/im/v1/messages"))
                .withQueryParam("receive_id_type", equalTo("chat_id"))
                .withRequestBody(containing("\"receive_id\":\"oc_chat\""))
                .withRequestBody(containing("\"msg_type\":\"interactive\""))
                .withRequestBody(containing("card_123")));
        feishu.verify(putRequestedFor(urlPathEqualTo("/open-apis/cardkit/v1/cards/card_123/elements/status_1/content"))
                .withRequestBody(containing("\"content\":\"**计划**\""))
                .withRequestBody(containing("\"sequence\":1"))
                .withRequestBody(containing("\"uuid\":")));
        feishu.verify(patchRequestedFor(urlPathEqualTo("/open-apis/cardkit/v1/cards/card_123/settings"))
                .withRequestBody(containing("streaming_mode"))
                .withRequestBody(containing("\"sequence\":2")));
    }

    @Test
    void failedFeishuResponseBecomesFeishuApiException() {
        feishu.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(
                        urlPathEqualTo("/open-apis/cardkit/v1/cards"))
                .willReturn(okJson("{\"code\":99991663,\"msg\":\"app not found\"}")));

        assertThatThrownBy(() -> api.createCard(FeishuCardTemplates.streamingCard()))
                .isInstanceOf(FeishuApiException.class)
                .hasMessageContaining("99991663");
    }

    @Test
    void sendTextSerializesJsonContent() {
        feishu.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(
                        urlPathEqualTo("/open-apis/im/v1/messages"))
                .willReturn(okJson("{\"code\":0,\"msg\":\"success\",\"data\":{\"message_id\":\"om_2\"}}")));

        assertThat(api.sendText("oc_chat", "请联系管理员绑定")).isEqualTo("om_2");

        feishu.verify(postRequestedFor(urlPathEqualTo("/open-apis/im/v1/messages"))
                .withRequestBody(containing("\"msg_type\":\"text\""))
                .withRequestBody(containing("请联系管理员绑定")));
    }
}
