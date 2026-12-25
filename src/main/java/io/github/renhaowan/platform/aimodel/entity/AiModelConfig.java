package io.github.renhaowan.platform.aimodel.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Data;

/**
 * AI 模型配置（可保存多份）。启用且配置完整的记录按 priority 升序组成对话模型降级链，
 * 第一条为主模型；运行时读库生效，不再依赖部署环境变量。
 */
@Data
@TableName("ai_model_config")
public class AiModelConfig {

    public static final int STATUS_DISABLED = 0;
    public static final int STATUS_ENABLED = 1;

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 配置名称（管理端展示、唯一） */
    private String name;

    private String baseUrl;

    /** 只写不读：管理接口只返回是否已配置，不回显密钥本身；库中为 AES-GCM 密文。 */
    private String apiKey;

    private String model;

    /** 额外请求体参数（JSON 对象字符串），用于透传各模型供应商的私有字段（如思考开关）。 */
    private String extraBody;

    /** 排序值：越小越靠前，越小越优先作为主模型/降级候选。 */
    private Integer priority;

    /** 是否启用（参与对话模型降级链）：1 启用 / 0 停用。 */
    private Integer enabled;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
