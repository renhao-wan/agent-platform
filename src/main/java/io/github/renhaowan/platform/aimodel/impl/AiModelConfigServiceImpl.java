package io.github.renhaowan.platform.aimodel.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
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
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 模型配置的读写与对话降级链。单实例部署（与 ConfirmManager / 飞书去重同口径），每次读取直查数据库，
 * 管理端保存后下一轮决策立即生效，不存在缓存失效问题。
 * <p>API Key 加密入库（AAD 绑定配置 id）：内存与调用方看到的 {@link ModelConfig} 是解密后的明文，库里是密文。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AiModelConfigServiceImpl implements AiModelConfigService {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final int PRIORITY_STEP = 10;
    private static final int NAME_MAX_LENGTH = 64;
    private static final int MODEL_MAX_LENGTH = 128;

    private final AiModelConfigMapper mapper;
    private final CredentialEncryption encryption;

    @Override
    public List<ModelConfig> chatCandidates() {
        List<ModelConfig> candidates = new ArrayList<>();
        for (AiModelConfig row : listRows()) {
            if (!enabledOf(row)) {
                continue;
            }
            try {
                ModelConfig config = toConfig(row);
                if (config.configured()) {
                    candidates.add(config);
                }
            } catch (RuntimeException e) {
                log.warn("模型配置「{}」（id={}）不可用，已从对话降级链跳过：{}",
                        row.getName(), row.getId(), e.getMessage());
            }
        }
        return candidates;
    }

    @Override
    public List<ModelView> list() {
        return listRows().stream().map(this::viewOf).toList();
    }

    @Override
    public ModelView create(SaveCommand command) {
        String name = normalizeName(command.name());
        String baseUrl = normalizeBaseUrl(command.baseUrl());
        String model = normalizeModel(command.model());
        String apiKey = command.apiKey() == null ? "" : command.apiKey().trim();
        Map<String, Object> extraBody = command.extraBody() == null
                ? Map.of()
                : normalizeExtraBody(command.extraBody());
        List<AiModelConfig> rows = listRows();
        requireUniqueName(rows, name, null);

        LocalDateTime now = LocalDateTime.now();
        AiModelConfig row = new AiModelConfig();
        row.setName(name);
        row.setBaseUrl(baseUrl);
        row.setModel(model);
        row.setApiKey("");
        row.setExtraBody(writeExtraBody(extraBody));
        row.setPriority(rows.stream().mapToInt(AiModelConfigServiceImpl::priorityOf).max().orElse(0) + PRIORITY_STEP);
        row.setEnabled(apiKey.isEmpty() ? AiModelConfig.STATUS_DISABLED : AiModelConfig.STATUS_ENABLED);
        row.setCreatedAt(now);
        row.setUpdatedAt(now);
        mapper.insert(row);
        if (!apiKey.isEmpty()) {
            // AAD 绑定配置 id，需要先拿到自增 id 再写入密文
            row.setApiKey(encryption.encrypt(apiKey, aad(row.getId())));
            mapper.updateById(row);
        }
        return viewOf(row);
    }

    @Override
    public ModelView update(Long id, SaveCommand command) {
        AiModelConfig existing = requireRow(id);
        String name = normalizeName(command.name());
        String baseUrl = normalizeBaseUrl(command.baseUrl());
        String model = normalizeModel(command.model());
        requireUniqueName(listRows(), name, id);
        String apiKey = command.apiKey() != null && !command.apiKey().isBlank()
                ? command.apiKey().trim()
                : decryptKey(existing);
        Map<String, Object> extraBody = command.extraBody() != null
                ? normalizeExtraBody(command.extraBody())
                : parseExtraBody(existing.getExtraBody());

        AiModelConfig row = new AiModelConfig();
        row.setId(id);
        row.setName(name);
        row.setBaseUrl(baseUrl);
        row.setModel(model);
        row.setApiKey(apiKey == null || apiKey.isBlank() ? "" : encryption.encrypt(apiKey, aad(id)));
        row.setExtraBody(writeExtraBody(extraBody));
        row.setPriority(priorityOf(existing));
        row.setEnabled(enabledOf(existing) ? AiModelConfig.STATUS_ENABLED : AiModelConfig.STATUS_DISABLED);
        row.setCreatedAt(existing.getCreatedAt());
        row.setUpdatedAt(LocalDateTime.now());
        mapper.updateById(row);
        return viewOf(row);
    }

    @Override
    public void delete(Long id) {
        AiModelConfig row = requireRow(id);
        if (enabledOf(row)) {
            throw new IllegalArgumentException("启用中的模型配置不能删除，请先停用");
        }
        mapper.deleteById(id);
    }

    @Override
    public ModelView setEnabled(Long id, boolean enabled) {
        AiModelConfig row = requireRow(id);
        if (enabled) {
            String key = decryptKey(row);
            if (!notBlank(row.getBaseUrl()) || !notBlank(row.getModel()) || !notBlank(key)) {
                throw new IllegalArgumentException("模型配置不完整（需要接口地址、模型名称与 API Key），请先补全后再启用");
            }
        }
        row.setEnabled(enabled ? AiModelConfig.STATUS_ENABLED : AiModelConfig.STATUS_DISABLED);
        row.setUpdatedAt(LocalDateTime.now());
        mapper.updateById(row);
        return viewOf(row);
    }

    @Override
    @Transactional
    public List<ModelView> reorder(List<Long> orderedIds) {
        List<AiModelConfig> rows = listRows();
        List<Long> ids = orderedIds == null ? List.of() : orderedIds;
        Set<Long> expected = rows.stream().map(AiModelConfig::getId).collect(Collectors.toSet());
        if (ids.size() != rows.size() || new HashSet<>(ids).size() != ids.size()
                || !new HashSet<>(ids).equals(expected)) {
            throw new IllegalArgumentException("排序列表必须恰好包含全部模型配置且不重复");
        }
        Map<Long, AiModelConfig> byId = rows.stream()
                .collect(Collectors.toMap(AiModelConfig::getId, row -> row));
        int priority = PRIORITY_STEP;
        for (Long id : ids) {
            if (priorityOf(byId.get(id)) != priority) {
                AiModelConfig updated = new AiModelConfig();
                updated.setId(id);
                updated.setPriority(priority);
                mapper.updateById(updated);
            }
            priority += PRIORITY_STEP;
        }
        return list();
    }

    @Override
    public ModelConfig requireModel(Long id) {
        return toConfig(requireRow(id));
    }

    private ModelConfig toConfig(AiModelConfig row) {
        return new ModelConfig(row.getId(), row.getName(),
                requireConfigured(row.getBaseUrl(), "接口地址"),
                decryptKey(row),
                requireConfigured(row.getModel(), "模型名称"),
                parseExtraBody(row.getExtraBody()));
    }

    /**
     * 读取并解密 API Key。历史明文密钥在首次读取时原地加密迁移；解密失败只给出可操作提示，
     * 不带密文或异常细节。
     */
    private String decryptKey(AiModelConfig row) {
        String stored = row.getApiKey();
        if (stored == null || stored.isBlank()) {
            return "";
        }
        if (encryption.isEncrypted(stored)) {
            try {
                return encryption.decrypt(stored, aad(row.getId()));
            } catch (CredentialEncryptionException e) {
                throw new IllegalStateException("模型配置「" + row.getName() + "」的 API Key 无法解密，请在管理后台重新录入");
            }
        }
        try {
            row.setApiKey(encryption.encrypt(stored, aad(row.getId())));
            mapper.updateById(row);
        } catch (RuntimeException e) {
            log.warn("模型 API Key 明文迁移加密失败（配置 {}）：{}", row.getId(), e.getClass().getSimpleName());
        }
        return stored;
    }

    private List<AiModelConfig> listRows() {
        QueryWrapper<AiModelConfig> query = new QueryWrapper<>();
        query.orderByAsc("priority", "id");
        return mapper.selectList(query);
    }

    private AiModelConfig requireRow(Long id) {
        AiModelConfig row = id == null ? null : mapper.selectById(id);
        if (row == null) {
            throw new IllegalArgumentException("模型配置不存在：" + id);
        }
        return row;
    }

    private static void requireUniqueName(List<AiModelConfig> rows, String name, Long selfId) {
        boolean conflict = rows.stream()
                .anyMatch(row -> name.equals(row.getName()) && !Objects.equals(row.getId(), selfId));
        if (conflict) {
            throw new IllegalArgumentException("已存在同名模型配置：" + name);
        }
    }

    private ModelView viewOf(AiModelConfig row) {
        return new ModelView(row.getId(), row.getName(), row.getBaseUrl(), row.getModel(),
                notBlank(row.getApiKey()), parseExtraBodyQuietly(row.getExtraBody()),
                priorityOf(row), enabledOf(row), row.getCreatedAt(), row.getUpdatedAt());
    }

    private static boolean enabledOf(AiModelConfig row) {
        return row.getEnabled() != null && row.getEnabled() == AiModelConfig.STATUS_ENABLED;
    }

    private static int priorityOf(AiModelConfig row) {
        return row.getPriority() == null ? 100 : row.getPriority();
    }

    private static String aad(Long id) {
        return CredentialAad.aiModel(String.valueOf(id));
    }

    private static String requireConfigured(String value, String label) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("模型配置不完整（" + label + "为空），请在管理后台重新保存");
        }
        return value;
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    private static String normalizeName(String raw) {
        String value = raw == null ? "" : raw.trim();
        if (value.isEmpty()) {
            throw new IllegalArgumentException("配置名称不能为空");
        }
        if (value.length() > NAME_MAX_LENGTH) {
            throw new IllegalArgumentException("配置名称不能超过 " + NAME_MAX_LENGTH + " 个字符");
        }
        return value;
    }

    private static String normalizeModel(String raw) {
        String value = raw == null ? "" : raw.trim();
        if (value.isEmpty()) {
            throw new IllegalArgumentException("模型名称不能为空");
        }
        if (value.length() > MODEL_MAX_LENGTH) {
            throw new IllegalArgumentException("模型名称不能超过 " + MODEL_MAX_LENGTH + " 个字符");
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

    private static Map<String, Object> parseExtraBodyQuietly(String json) {
        try {
            return parseExtraBody(json);
        } catch (RuntimeException e) {
            return Map.of();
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
        if (value.isEmpty()) {
            throw new IllegalArgumentException("接口地址不能为空");
        }
        return value;
    }
}
