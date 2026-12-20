package io.github.renhaowan.platform.feishu.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Data;

/**
 * 飞书私聊会话映射：open_id（应用级用户标识）→ 平台 chat_session.session_key。
 */
@Data
@TableName("feishu_conversation")
public class FeishuConversation {

    @TableId(type = IdType.AUTO)
    private Long id;
    private String openId;
    /** 最近一次私聊的 chat_id：发消息/卡片时作为 receive_id（receive_id_type=chat_id）。 */
    private String chatId;
    private String sessionKey;
    private Long userId;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
