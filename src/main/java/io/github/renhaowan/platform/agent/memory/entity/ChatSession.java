package io.github.renhaowan.platform.agent.memory.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Data;

/**
 * Agent 对话会话（sessionKey 为业务主键，消息历史挂在其下）。
 */
@Data
@TableName("chat_session")
public class ChatSession {

    @TableId(type = IdType.AUTO)
    private Long id;
    private String sessionKey;
    /** 归属用户 id（app_user.id）；NULL 为历史遗留无主会话，续聊放行 */
    private Long userId;
    /** 调用方标识（哪个入口发起）：控制台默认 console；同一用户在不同调用方的会话天然分开 */
    private String clientId;
    /** 管理员/用户自定义的会话名称；为空时列表标题取首条用户消息 */
    private String title;
    private LocalDateTime createdAt;
}
