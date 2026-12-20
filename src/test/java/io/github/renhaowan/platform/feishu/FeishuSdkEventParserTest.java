package io.github.renhaowan.platform.feishu;

import static org.assertj.core.api.Assertions.assertThat;

import com.lark.oapi.event.cardcallback.model.CallBackAction;
import com.lark.oapi.event.cardcallback.model.CallBackOperator;
import com.lark.oapi.event.cardcallback.model.P2CardActionTrigger;
import com.lark.oapi.event.cardcallback.model.P2CardActionTriggerData;
import com.lark.oapi.event.model.Header;
import com.lark.oapi.service.im.v1.model.EventMessage;
import com.lark.oapi.service.im.v1.model.EventSender;
import com.lark.oapi.service.im.v1.model.P2MessageReceiveV1;
import com.lark.oapi.service.im.v1.model.P2MessageReceiveV1Data;
import com.lark.oapi.service.im.v1.model.UserId;
import java.util.Map;
import org.junit.jupiter.api.Test;

class FeishuSdkEventParserTest {

    @Test
    void messageEventIsParsedFromSdkModel() {
        Header header = new Header();
        header.setEventId("evt-1");
        UserId senderId = new UserId();
        senderId.setOpenId("ou_user");
        EventSender sender = new EventSender();
        sender.setSenderId(senderId);
        sender.setSenderType("user");
        EventMessage message = new EventMessage();
        message.setMessageId("msg-1");
        message.setChatId("oc_chat");
        message.setChatType("p2p");
        message.setMessageType("text");
        message.setContent("{\"text\":\"你好\"}");
        P2MessageReceiveV1Data data = new P2MessageReceiveV1Data();
        data.setSender(sender);
        data.setMessage(message);
        P2MessageReceiveV1 event = new P2MessageReceiveV1();
        event.setHeader(header);
        event.setEvent(data);

        FeishuMessageEvent parsed = FeishuSdkEventParser.parseMessage(event);

        assertThat(parsed.eventId()).isEqualTo("evt-1");
        assertThat(parsed.messageId()).isEqualTo("msg-1");
        assertThat(parsed.senderType()).isEqualTo("user");
        assertThat(parsed.openId()).isEqualTo("ou_user");
        assertThat(parsed.chatId()).isEqualTo("oc_chat");
        assertThat(parsed.chatType()).isEqualTo("p2p");
        assertThat(parsed.messageType()).isEqualTo("text");
        assertThat(parsed.contentJson()).contains("你好");
    }

    @Test
    void cardActionIsParsedFromSdkModel() {
        CallBackOperator operator = new CallBackOperator();
        operator.setOpenId("ou_user");
        CallBackAction action = new CallBackAction();
        action.setValue(Map.of("action", "feishu_confirm", "token", "tok-1", "approved", true));
        P2CardActionTriggerData data = new P2CardActionTriggerData();
        data.setOperator(operator);
        data.setAction(action);
        P2CardActionTrigger event = new P2CardActionTrigger();
        event.setEvent(data);

        FeishuSdkEventParser.CardActionPayload payload = FeishuSdkEventParser.parseCardAction(event);

        assertThat(payload.openId()).isEqualTo("ou_user");
        assertThat(payload.token()).isEqualTo("tok-1");
        assertThat(payload.approved()).isTrue();
    }

    @Test
    void malformedCardActionStillReturnsIdentityWithEmptyToken() {
        CallBackOperator operator = new CallBackOperator();
        operator.setOpenId("ou_user");
        P2CardActionTriggerData data = new P2CardActionTriggerData();
        data.setOperator(operator);
        P2CardActionTrigger event = new P2CardActionTrigger();
        event.setEvent(data);

        FeishuSdkEventParser.CardActionPayload payload = FeishuSdkEventParser.parseCardAction(event);

        assertThat(payload.openId()).isEqualTo("ou_user");
        assertThat(payload.token()).isNull();
        assertThat(payload.approved()).isFalse();
    }
}
