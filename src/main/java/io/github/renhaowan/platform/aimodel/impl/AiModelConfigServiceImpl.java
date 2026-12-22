package io.github.renhaowan.platform.aimodel.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.renhaowan.platform.aimodel.AiModelConfigService;
import io.github.renhaowan.platform.aimodel.entity.AiModelConfig;
import io.github.renhaowan.platform.aimodel.mapper.AiModelConfigMapper;
import io.github.renhaowan.platform.common.credential.CredentialAad;
import io.github.renhaowan.platform.common.credential.CredentialEncryption;
import io.github.renhaowan.platform.common.credential.CredentialEncryptionException;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * 模型配置的读写与缓存。单实例部署（与 ConfirmManager / 飞书去重同口径），
 * 更新写库后同步替换内存快照；客户端比较快照是否变化来决定是否重建连接。
 * <p>API Key 加密入库：内存与调用方看到的 {@link ModelConfig} 是解密后的明文，库里是密文。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AiModelConfigServiceImpl implements AiModelConfigService {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final Map<String, ModelConfig> DEFAULTS = defaults();

    private final AiModelConfigMapper mapper;
    private final CredentialEncryption encryption;
    private final ConcurrentMap<String, ModelConfig> cache = new ConcurrentHashMap<>();

    private static Map<String, ModelConfig> defaults() {
        Map<String, ModelConfig> map = new LinkedHashMap<>();
        map.put(CAPABILITY_CHAT,
                new ModelConfig(CAPABILITY_CHAT, "https://api.deepseek.com", "", "deepseek-flash",
                        Map.of("thinking", Map.of("type", "disabled"))));
        return Map.copyOf(map);
    }

    @Override
    public ModelConfig chat() {
        return load(CAPABILITY_CHAT);
    }

    private ModelConfig load(String capability) {
        ModelConfig cached = cache.get(capability);
        if (cached != null) {
            return cached;
        }
        return cache.computeIfAbsent(capability, this::loadFromDb);
    }

    private ModelConfig loadFromDb(String capability) {
        ModelConfig defaults = DEFAULTS.get(capability);
        AiModelConfig row = mapper.selectById(capability);
        if (row == null) {
            return defaults;
        }
        return new ModelConfig(capability,
                requireConfigured(row.getBaseUrl(), "接口地址"),
                decryptKey(row, capability),
                requireConfigured(row.getModel(), "模型名称"),
                parseExtraBody(row.getExtraBody()));
    }

    @Override
    public List<ModelView> list() {
        return List.of(viewOf(load(CAPABILITY_CHAT)));
    }

    @Override
    public ModelView update(String capability, UpdateCommand command) {
        ModelConfig defaults = DEFAULTS.get(capability);
        if (defaults == null) {
            throw new IllegalArgumentException("未知模型能力：" + capability + "（支持 chat）");
        }
        String baseUrl = normalizeBaseUrl(command.baseUrl());
        String model = command.model() == null ? "" : command.model().trim();
        if (baseUrl.isEmpty()) {
            throw new IllegalArgumentException("接口地址不能为空");
        }
        if (model.isEmpty()) {
            throw new IllegalArgumentException("模型名称不能为空");
        }
        AiModelConfig existingRow = mapper.selectById(capability);
        String currentKey = existingRow == null ? "" : decryptKey(existingRow, capability);
        String apiKey = command.apiKey() == null || command.apiKey().isBlank()
                ? currentKey
                : command.apiKey().trim();
        Map<String, Object> extraBody = command.extraBody() != null
                ? normalizeExtraBody(command.extraBody())
                : (existingRow == null ? defaults.extraBody() : parseExtraBody(existingRow.getExtraBody()));

        AiModelConfig row = new AiModelConfig();
        row.setCapability(capability);
        row.setBaseUrl(baseUrl);
        row.setModel(model);
        row.setExtraBody(writeExtraBody(extraBody));
        String storedKey = apiKey == null || apiKey.isBlank()
                ? ""
                : encryption.encrypt(apiKey, aad(capability));
        row.setApiKey(storedKey);
        row.setUpdatedAt(LocalDateTime.now());
        if (existingRow == null) {
            mapper.insert(row);
        } else {
            mapper.updateById(row);
        }

        ModelConfig saved = new ModelConfig(capability, baseUrl, apiKey == null ? "" : apiKey, model, extraBody);
        cache.put(capability, saved);
        return new ModelView(capability, baseUrl, model,
                saved.apiKey() != null && !saved.apiKey().isBlank(), extraBody, row.getUpdatedAt());
    }

    /**
     * 读取并解密 API Key。历史明文密钥在首次读取时原地加密迁移；解密失败只给出可操作提示，
     * 不带密文或异常细节。
     */
    private String decryptKey(AiModelConfig row, String capability) {
        String stored = row.getApiKey();
        if (stored == null || stored.isBlank()) {
            return "";
        }
        if (encryption.isEncrypted(stored)) {
            try {
                return encryption.decrypt(stored, aad(capability));
            } catch (CredentialEncryptionException e) {
                throw new IllegalStateException("模型配置的 API Key 无法解密，请在管理后台重新录入");
            }
        }
        try {
            row.setApiKey(encryption.encrypt(stored, aad(capability)));
            mapper.updateById(row);
        } catch (RuntimeException e) {
            log.warn("模型 API Key 明文迁移加密失败（能力 {}）：{}", capability, e.getClass().getSimpleName());
        }
        return stored;
    }

    private static String aad(String capability) {
        return CredentialAad.aiModel(capability);
    }

    private static String requireConfigured(String value, String label) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("模型配置不完整（" + label + "为空），请在管理后台重新保存");
        }
        return value;
    }

    private static Map<String, Object> normalizeExtraBody(Map<String, Object> extraBody) {
        JsonNode node;
        try {
            node = MAPPER.valueToTree(extraBody);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("额外请求体必须是合法 JSON 对象");
        }
        if (!node.isObject()) {
            throw new IllegalArgumentException("额外请求体必须是 JSON 对象");
        }
        return toMap(node);
    }

    private static String writeExtraBody(Map<String, Object> extraBody) {
        try {
            return MAPPER.writeValueAsString(extraBody);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("额外请求体无法序列化为 JSON");
        }
    }

    private static Map<String, Object> parseExtraBody(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            JsonNode node = MAPPER.readTree(json);
            if (!node.isObject()) {
                throw new IllegalStateException("模型配置的额外请求体不是 JSON 对象，请在管理后台重新保存");
            }
            return toMap(node);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("模型配置的额外请求体无法解析，请在管理后台重新保存", e);
        }
    }

    private static Map<String, Object> toMap(JsonNode node) {
        Map<String, Object> map = MAPPER.convertValue(node, new TypeReference<Map<String, Object>>() {
        });
        return Collections.unmodifiableMap(new LinkedHashMap<>(map));
    }

    private static String normalizeBaseUrl(String raw) {
        if (raw == null) {
            return "";
        }
        String value = raw.trim();
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        if (!value.isEmpty() && !value.startsWith("http://") && !value.startsWith("https://")) {
            throw new IllegalArgumentException("接口地址需以 http:// 或 https:// 开头");
        }
        return value;
    }

    private ModelView viewOf(ModelConfig config) {
        LocalDateTime updatedAt = null;
        try {
            AiModelConfig row = mapper.selectById(config.capability());
            updatedAt = row == null ? null : row.getUpdatedAt();
        } catch (RuntimeException ignored) {
            // 列表展示不因审计时间读取失败而中断
        }
        return new ModelView(config.capability(), config.baseUrl(), config.model(),
                config.apiKey() != null && !config.apiKey().isBlank(),
                config.extraBody(), updatedAt);
    }
}
