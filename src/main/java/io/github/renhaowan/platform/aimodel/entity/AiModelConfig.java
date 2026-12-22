package io.github.renhaowan.platform.aimodel.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Data;

/**
 * AI 模型配置（按能力存一行：当前为 chat 对话模型）。
 * <p>这是模型配置的唯一事实来源：运行时读库并缓存，管理后台上改后下一次请求生效，不再依赖部署环境的 LLM_* 变量。
 */
@Data
@TableName("ai_model_config")
public class AiModelConfig {

    /** 能力标识：chat */
    @TableId(type = IdType.INPUT)
    private String capability;

    private String baseUrl;

    /** 只写不读：管理接口只返回是否已配置，不回显密钥本身。 */
    private String apiKey;

    private String model;

    /** 额外请求体参数（JSON 对象字符串），用于透传各模型供应商的私有字段（如思考开关）。 */
    private String extraBody;

    private LocalDateTime updatedAt;
}
