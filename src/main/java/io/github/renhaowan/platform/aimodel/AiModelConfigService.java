package io.github.renhaowan.platform.aimodel;

import java.time.LocalDateTime;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * AI 模型配置服务：对话模型的运行时配置源与管理端读写。
 * <p>可保存多份配置，启用且配置完整的记录按优先级组成对话降级链（第一条为主模型）。
 * 配置保存在数据库 {@code ai_model_config}，写库后下一轮决策立即生效。
 */
public interface AiModelConfigService {

    /** 完整配置快照（含密钥，仅服务端内部使用，不得直接返回给管理端）。 */
    record ModelConfig(Long id, String name, String baseUrl, String apiKey, String model,
                       Map<String, Object> extraBody) {

        public ModelConfig {
            extraBody = extraBody == null
                    ? Map.of()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(extraBody));
        }

        public boolean configured() {
            return notBlank(baseUrl) && notBlank(apiKey) && notBlank(model);
        }

        private static boolean notBlank(String value) {
            return value != null && !value.isBlank();
        }
    }

    /** 管理端视图：密钥只披露是否已配置。 */
    record ModelView(Long id, String name, String baseUrl, String model, boolean apiKeyConfigured,
                     Map<String, Object> extraBody, int priority, boolean enabled,
                     LocalDateTime createdAt, LocalDateTime updatedAt) {

        public ModelView {
            extraBody = extraBody == null
                    ? Map.of()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(extraBody));
        }
    }

    /**
     * 管理端保存命令：{@code apiKey} 为空表示保持原密钥不变（新建则为空）；
     * {@code extraBody} 为 null 表示保持原值，空对象表示清空。
     */
    record SaveCommand(String name, String baseUrl, String model, String apiKey, Map<String, Object> extraBody) {
    }

    /**
     * 对话降级链：全部启用且配置完整的配置，按优先级从高到低排列（第一条为主模型）。
     * 单条配置损坏（解密失败/字段不完整）时跳过并记日志，不影响其余候选。
     */
    List<ModelConfig> chatCandidates();

    List<ModelView> list();

    /** 新建配置：填写了 API Key 时默认启用，否则保存为未启用草稿（排在末尾）。 */
    ModelView create(SaveCommand command);

    ModelView update(Long id, SaveCommand command);

    /** 删除配置：启用中的配置不能删除，需先停用。 */
    void delete(Long id);

    /** 启用/停用：启用要求接口地址、模型名称与 API Key 完整。 */
    ModelView setEnabled(Long id, boolean enabled);

    /** 按给定顺序重排全部配置（必须恰好包含全部配置 id）；返回重排后的列表。 */
    List<ModelView> reorder(List<Long> orderedIds);

    /** 按 id 取完整配置（含解密后的密钥），供测试连接复用已保存的密钥。 */
    ModelConfig requireModel(Long id);
}
