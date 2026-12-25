package io.github.renhaowan.platform.feishu;

/**
 * 飞书开放平台最小 API 面：门面只用到这几件事，抽象成接口便于单测替换。
 * 具体实现见 {@link LarkFeishuApi}（基于官方 oapi-sdk-java）。
 */
public interface FeishuApi {

    /** 创建 CardKit 卡片实体（type=card_json），返回 card_id。 */
    String createCard(String cardJson);

    /** 以机器人身份向会话发送卡片实体消息（msg_type=interactive），返回 message_id。 */
    String sendCard(String chatId, String cardId);

    /** 发送纯文本消息（未绑定/不支持等提示），返回 message_id。 */
    String sendText(String chatId, String text);

    /**
     * 流式更新某个元素的全量文本。同一张卡的 sequence 必须严格递增；
     * 实现为每次调用生成独立 uuid（幂等键）。
     */
    void updateCardElement(String cardId, String elementId, String content, int sequence);

    /** 关闭卡片流式更新模式（streaming_mode=false）；sequence 与同卡其它操作连续递增。 */
    void closeCardStreaming(String cardId, int sequence);

    /** 全量更新卡片实体内容（关流式后的最终态重绘，如把过程段落收进折叠面板）；sequence 同卡严格递增。 */
    void updateCard(String cardId, String cardJson, int sequence);
}
