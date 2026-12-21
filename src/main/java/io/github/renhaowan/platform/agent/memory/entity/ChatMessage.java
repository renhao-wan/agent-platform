package io.github.renhaowan.platform.agent.memory.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Data;

/**
 * 对话消息（USER/ASSISTANT/TOOL 三种角色，按 id 升序即为对话时序）。
 */
@Data
@TableName("chat_message")
public class ChatMessage {

    public static final String ROLE_USER = "USER";
    public static final String ROLE_ASSISTANT = "ASSISTANT";
    public static final String ROLE_TOOL = "TOOL";

    @TableId(type = IdType.AUTO)
    private Long id;
    private String sessionKey;
    private String role;
    private String content;
    private String toolName;
    /** TOOL 消息的调用参数，用于审计；超长时截断（见 AgentRunner.MAX_TOOL_ARGUMENTS_CHARS）。 */
    private String toolArguments;
    /** 产生这条消息的那次请求的 traceId，便于按日志/前端报障号回查对话内容。 */
    private String traceId;
    private LocalDateTime createdAt;

    /** 追加一条对话消息时使用，避免逐字段赋值。 */
    public static ChatMessage of(String sessionKey, String role, String content, String toolName,
                                 String toolArguments, String traceId) {
        ChatMessage message = new ChatMessage();
        message.sessionKey = sessionKey;
        message.role = role;
        message.content = content;
        message.toolName = toolName;
        message.toolArguments = toolArguments;
        message.traceId = traceId;
        return message;
    }
}
