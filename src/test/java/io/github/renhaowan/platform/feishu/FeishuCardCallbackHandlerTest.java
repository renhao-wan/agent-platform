package io.github.renhaowan.platform.feishu;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.lark.oapi.event.cardcallback.model.CallBackAction;
import com.lark.oapi.event.cardcallback.model.CallBackOperator;
import com.lark.oapi.event.cardcallback.model.P2CardActionTrigger;
import com.lark.oapi.event.cardcallback.model.P2CardActionTriggerData;
import com.lark.oapi.event.cardcallback.model.P2CardActionTriggerResponse;
import java.util.Map;
import org.junit.jupiter.api.Test;

class FeishuCardCallbackHandlerTest {

    private final FeishuCardService cardService = mock(FeishuCardService.class);
    private final FeishuCardCallbackHandler handler = new FeishuCardCallbackHandler(cardService);

    private P2CardActionTrigger event(String openId, Map<String, Object> value) {
        CallBackOperator operator = new CallBackOperator();
        operator.setOpenId(openId);
        CallBackAction action = new CallBackAction();
        action.setValue(value);
        P2CardActionTriggerData data = new P2CardActionTriggerData();
        data.setOperator(operator);
        data.setAction(action);
        P2CardActionTrigger trigger = new P2CardActionTrigger();
        trigger.setEvent(data);
        return trigger;
    }

    @Test
    void callbackReturnsToastFromConfirmResult() {
        when(cardService.handleConfirmClick("ou_user", "tok-1", true))
                .thenReturn(new FeishuCardService.ConfirmClickResult("success", "已确认，继续执行"));

        P2CardActionTriggerResponse response = handler.handle(
                event("ou_user", Map.of("token", "tok-1", "approved", true)));

        assertThat(response.getToast().getType()).isEqualTo("success");
        assertThat(response.getToast().getContent()).isEqualTo("已确认，继续执行");
    }

    @Test
    void malformedCallbackReturnsWarningToast() {
        P2CardActionTriggerResponse response = handler.handle(event("ou_user", null));

        assertThat(response.getToast().getType()).isEqualTo("warning");
        assertThat(response.getToast().getContent()).contains("无效");
    }

    @Test
    void unexpectedErrorReturnsErrorToastInsteadOfThrowing() {
        when(cardService.handleConfirmClick("ou_user", "tok-1", true))
                .thenThrow(new RuntimeException("boom"));

        P2CardActionTriggerResponse response = handler.handle(
                event("ou_user", Map.of("token", "tok-1", "approved", true)));

        assertThat(response.getToast().getType()).isEqualTo("error");
        assertThat(response.getToast().getContent()).contains("处理失败");
    }
}
