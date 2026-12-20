package io.github.renhaowan.platform.agent;

import io.github.renhaowan.platform.aimodel.AiModelConfigService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * 模型密钥缺失时启动不静默：平台能起来，但对话/知识检索会在供应商侧鉴权失败。
 * 只提示，不阻断启动——管理后台仍可用，管理员去「模型配置」填写即可。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class LlmKeyStartupCheck {

    private final AiModelConfigService configService;

    @EventListener(ApplicationReadyEvent.class)
    public void warnIfMissing() {
        try {
            if (!configService.chat().configured()) {
                log.warn("对话模型尚未配置 API Key：请在管理后台「模型配置」填写");
            }
            if (!configService.embedding().configured()) {
                log.info("知识库向量模型尚未配置 API Key：知识检索不可用，可在管理后台「模型配置」填写");
            }
        } catch (RuntimeException e) {
            log.warn("启动时读取模型配置失败（可在管理后台「模型配置」检查）：{}", e.getMessage());
        }
    }
}
