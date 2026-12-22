package io.github.renhaowan.platform.aimodel;

import java.time.LocalDateTime;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * AI 模型配置服务：对话模型的运行时配置源。
 * <p>配置保存在数据库 {@code ai_model_config}，服务内缓存并在更新时刷新；
 * 具体客户端（DynamicChatModel）按当前快照懒构建，配置变更后下一次调用自动重建。
 */
public interface AiModelConfigService {

    String CAPABILITY_CHAT = "chat";

    /** 完整配置快照（含密钥，仅服务端内部使用，不得直接返回给管理端）。 */
    record ModelConfig(String capability, String baseUrl, String apiKey, String model,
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
    record ModelView(String capability, String baseUrl, String model, boolean apiKeyConfigured,
                     Map<String, Object> extraBody, LocalDateTime updatedAt) {

        public ModelView {
            extraBody = extraBody == null
                    ? Map.of()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(extraBody));
        }
    }

    /**
     * 管理端更新命令：{@code apiKey} 留空表示保持原密钥不变；
     * {@code extraBody} 为 null 表示保持原值，空对象表示清空。
     */
    record UpdateCommand(String baseUrl, String model, String apiKey, Map<String, Object> extraBody) {
    }

    ModelConfig chat();

    List<ModelView> list();

    /**
     * 更新某能力的配置并立即生效。
     *
     * @param capability chat
     * @throws IllegalArgumentException 能力未知或参数不合法
     */
    ModelView update(String capability, UpdateCommand command);
}
