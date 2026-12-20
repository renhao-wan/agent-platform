package io.github.renhaowan.platform.feishu;

import com.lark.oapi.event.cardcallback.model.CallBackToast;
import com.lark.oapi.event.cardcallback.model.P2CardActionTrigger;
import com.lark.oapi.event.cardcallback.model.P2CardActionTriggerResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Conditional;
import org.springframework.stereotype.Component;

/**
 * card.action.trigger 回调：点击确认/取消按钮时由长连接送入。
 * <p>
 * 必须在 3 秒内返回响应：这里只做内存校验（发起人 open_id 匹配 + ConfirmManager 恢复挂起），
 * 真正的业务执行早就在 Agent 循环线程上等待，回调本身不做任何外部 IO。
 */
@Slf4j
@Component
@Conditional(FeishuConfiguredCondition.class)
@RequiredArgsConstructor
public class FeishuCardCallbackHandler {

    private final FeishuCardService cardService;

    public P2CardActionTriggerResponse handle(P2CardActionTrigger event) {
        try {
            FeishuSdkEventParser.CardActionPayload payload = FeishuSdkEventParser.parseCardAction(event);
            if (payload == null || payload.token() == null || payload.token().isBlank()) {
                return toast("warning", "无效的卡片操作");
            }
            FeishuCardService.ConfirmClickResult result = cardService.handleConfirmClick(
                    payload.openId(), payload.token(), payload.approved());
            return toast(result.toastType(), result.message());
        } catch (Exception e) {
            log.error("处理飞书卡片回调失败：{}", e.getMessage());
            return toast("error", "处理失败，请稍后重试");
        }
    }

    private static P2CardActionTriggerResponse toast(String type, String content) {
        CallBackToast toast = new CallBackToast();
        toast.setType(type);
        toast.setContent(content);
        P2CardActionTriggerResponse response = new P2CardActionTriggerResponse();
        response.setToast(toast);
        return response;
    }
}
