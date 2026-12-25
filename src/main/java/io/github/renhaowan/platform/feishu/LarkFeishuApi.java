package io.github.renhaowan.platform.feishu;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lark.oapi.Client;
import com.lark.oapi.core.response.BaseResponse;
import com.lark.oapi.service.cardkit.v1.model.Card;
import com.lark.oapi.service.cardkit.v1.model.ContentCardElementReq;
import com.lark.oapi.service.cardkit.v1.model.ContentCardElementReqBody;
import com.lark.oapi.service.cardkit.v1.model.ContentCardElementResp;
import com.lark.oapi.service.cardkit.v1.model.CreateCardReq;
import com.lark.oapi.service.cardkit.v1.model.CreateCardReqBody;
import com.lark.oapi.service.cardkit.v1.model.CreateCardResp;
import com.lark.oapi.service.cardkit.v1.model.SettingsCardReq;
import com.lark.oapi.service.cardkit.v1.model.SettingsCardReqBody;
import com.lark.oapi.service.cardkit.v1.model.SettingsCardResp;
import com.lark.oapi.service.cardkit.v1.model.UpdateCardReq;
import com.lark.oapi.service.cardkit.v1.model.UpdateCardReqBody;
import com.lark.oapi.service.cardkit.v1.model.UpdateCardResp;
import com.lark.oapi.service.im.v1.model.CreateMessageReq;
import com.lark.oapi.service.im.v1.model.CreateMessageReqBody;
import com.lark.oapi.service.im.v1.model.CreateMessageResp;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * 基于官方 oapi-sdk-java 的飞书 API 封装。
 * <p>
 * 长连接消息事件与 CardKit 操作共用同一份 app 凭证（SDK 内部自动换取并缓存
 * tenant_access_token）。调用失败统一抛 {@link FeishuApiException}，由上层卡片逻辑
 * 决定降级（永不中断 Agent 循环）。
 */
@Component
@org.springframework.context.annotation.Conditional(FeishuConfiguredCondition.class)
public class LarkFeishuApi implements FeishuApi {

    private final Client client;
    private final ObjectMapper mapper;

    public LarkFeishuApi(FeishuProperties properties, ObjectMapper mapper) {
        this.client = Client.newBuilder(properties.getAppId(), properties.getAppSecret())
                .openBaseUrl(properties.getOpenBaseUrl())
                .build();
        this.mapper = mapper;
    }

    @Override
    public String createCard(String cardJson) {
        CreateCardResp resp = execute("创建卡片实体", () -> {
            CreateCardReq req = CreateCardReq.newBuilder()
                    .createCardReqBody(CreateCardReqBody.newBuilder()
                            .type("card_json")
                            .data(cardJson)
                            .build())
                    .build();
            CreateCardResp response = client.cardkit().v1().card().create(req);
            requireSuccess(response, "创建卡片实体");
            return response;
        });
        String cardId = resp.getData() == null ? null : resp.getData().getCardId();
        if (cardId == null || cardId.isBlank()) {
            throw new FeishuApiException("创建卡片实体响应缺少 card_id");
        }
        return cardId;
    }

    @Override
    public String sendCard(String chatId, String cardId) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("card_id", cardId);
        Map<String, Object> content = new LinkedHashMap<>();
        content.put("type", "card");
        content.put("data", data);
        return sendMessage(chatId, "interactive", toJson(content), "发送卡片消息");
    }

    @Override
    public String sendText(String chatId, String text) {
        Map<String, Object> content = new LinkedHashMap<>();
        content.put("text", text == null ? "" : text);
        return sendMessage(chatId, "text", toJson(content), "发送文本消息");
    }

    private String sendMessage(String chatId, String msgType, String content, String action) {
        CreateMessageResp resp = execute(action, () -> {
            CreateMessageReq req = CreateMessageReq.newBuilder()
                    .receiveIdType("chat_id")
                    .createMessageReqBody(CreateMessageReqBody.newBuilder()
                            .receiveId(chatId)
                            .msgType(msgType)
                            .content(content)
                            .uuid(UUID.randomUUID().toString())
                            .build())
                    .build();
            CreateMessageResp response = client.im().v1().message().create(req);
            requireSuccess(response, action);
            return response;
        });
        String messageId = resp.getData() == null ? null : resp.getData().getMessageId();
        return messageId == null ? "" : messageId;
    }

    @Override
    public void updateCardElement(String cardId, String elementId, String content, int sequence) {
        execute("更新卡片文本", () -> {
            ContentCardElementReq req = ContentCardElementReq.newBuilder()
                    .cardId(cardId)
                    .elementId(elementId)
                    .contentCardElementReqBody(ContentCardElementReqBody.newBuilder()
                            .content(content)
                            .sequence(sequence)
                            .uuid(UUID.randomUUID().toString())
                            .build())
                    .build();
            ContentCardElementResp resp = client.cardkit().v1().cardElement().content(req);
            requireSuccess(resp, "更新卡片文本");
            return null;
        });
    }

    @Override
    public void closeCardStreaming(String cardId, int sequence) {
        execute("关闭卡片流式更新", () -> {
            Map<String, Object> config = new LinkedHashMap<>();
            config.put("streaming_mode", false);
            Map<String, Object> settings = new LinkedHashMap<>();
            settings.put("config", config);
            SettingsCardReq req = SettingsCardReq.newBuilder()
                    .cardId(cardId)
                    .settingsCardReqBody(SettingsCardReqBody.newBuilder()
                            .settings(toJson(settings))
                            .sequence(sequence)
                            .uuid(UUID.randomUUID().toString())
                            .build())
                    .build();
            SettingsCardResp resp = client.cardkit().v1().card().settings(req);
            requireSuccess(resp, "关闭卡片流式更新");
            return null;
        });
    }

    @Override
    public void updateCard(String cardId, String cardJson, int sequence) {
        execute("全量更新卡片", () -> {
            UpdateCardReq req = UpdateCardReq.newBuilder()
                    .cardId(cardId)
                    .updateCardReqBody(UpdateCardReqBody.newBuilder()
                            .card(Card.newBuilder().type("card_json").data(cardJson).build())
                            .sequence(sequence)
                            .uuid(UUID.randomUUID().toString())
                            .build())
                    .build();
            UpdateCardResp resp = client.cardkit().v1().card().update(req);
            requireSuccess(resp, "全量更新卡片");
            return null;
        });
    }

    private <T> T execute(String action, SdkCall<T> call) {
        try {
            return call.call();
        } catch (FeishuApiException e) {
            throw e;
        } catch (Exception e) {
            throw new FeishuApiException(action + "调用异常：" + e.getMessage(), e);
        }
    }

    private static void requireSuccess(BaseResponse<?> resp, String action) {
        if (resp == null || !resp.success()) {
            throw new FeishuApiException(action + "失败："
                    + (resp == null ? "空响应" : resp.getCode() + " " + resp.getMsg()));
        }
    }

    private String toJson(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new FeishuApiException("序列化飞书请求体失败：" + e.getMessage(), e);
        }
    }

    @FunctionalInterface
    private interface SdkCall<T> {
        T call() throws Exception;
    }
}
