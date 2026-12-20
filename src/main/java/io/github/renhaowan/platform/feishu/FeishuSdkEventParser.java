package io.github.renhaowan.platform.feishu;

import com.lark.oapi.event.cardcallback.model.CallBackAction;
import com.lark.oapi.event.cardcallback.model.CallBackOperator;
import com.lark.oapi.event.cardcallback.model.P2CardActionTrigger;
import com.lark.oapi.event.cardcallback.model.P2CardActionTriggerData;
import com.lark.oapi.service.im.v1.model.EventMessage;
import com.lark.oapi.service.im.v1.model.EventSender;
import com.lark.oapi.service.im.v1.model.P2MessageReceiveV1;
import com.lark.oapi.service.im.v1.model.P2MessageReceiveV1Data;
import java.util.Map;

/** 官方 SDK 事件模型 → 门面内部记录/回调载荷的解析。 */
public final class FeishuSdkEventParser {

    public record CardActionPayload(String openId, String token, boolean approved) {
    }

    private FeishuSdkEventParser() {
    }

    public static FeishuMessageEvent parseMessage(P2MessageReceiveV1 event) {
        if (event == null || event.getEvent() == null) {
            return null;
        }
        String eventId = event.getHeader() == null ? null : event.getHeader().getEventId();
        P2MessageReceiveV1Data data = event.getEvent();
        EventSender sender = data.getSender();
        EventMessage message = data.getMessage();
        if (sender == null || sender.getSenderId() == null || message == null) {
            return null;
        }
        return new FeishuMessageEvent(
                eventId,
                message.getMessageId(),
                sender.getSenderType(),
                sender.getSenderId().getOpenId(),
                message.getChatId(),
                message.getChatType(),
                message.getMessageType(),
                message.getContent());
    }

    public static CardActionPayload parseCardAction(P2CardActionTrigger event) {
        if (event == null || event.getEvent() == null) {
            return null;
        }
        P2CardActionTriggerData data = event.getEvent();
        CallBackOperator operator = data.getOperator();
        if (operator == null) {
            return null;
        }
        CallBackAction action = data.getAction();
        Map<String, Object> value = action == null ? null : action.getValue();
        if (value == null) {
            return new CardActionPayload(operator.getOpenId(), null, false);
        }
        String token = stringValue(value.get("token"));
        boolean approved = booleanValue(value.get("approved"));
        return new CardActionPayload(operator.getOpenId(), token, approved);
    }

    private static String stringValue(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static boolean booleanValue(Object value) {
        if (value instanceof Boolean b) {
            return b;
        }
        return value != null && "true".equalsIgnoreCase(String.valueOf(value));
    }
}
