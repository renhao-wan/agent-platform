package io.github.renhaowan.platform.feishu;

/** 飞书事件解析后的内部消息视图（与 SDK 模型解耦，便于单测）。 */
public record FeishuMessageEvent(
        String eventId,
        String messageId,
        String senderType,
        String openId,
        String chatId,
        String chatType,
        String messageType,
        String contentJson) {
}
