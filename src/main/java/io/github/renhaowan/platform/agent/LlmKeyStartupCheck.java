package io.github.renhaowan.platform.agent;

import io.github.renhaowan.platform.aimodel.AiModelConfigService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * 没有任何可用对话模型时启动不静默：平台能起来，但对话会失败。
 * 只提示，不阻断启动——管理后台仍可用，管理员去「模型配置」填写并启用即可。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class LlmKeyStartupCheck {

    private final AiModelConfigService configService;

    @EventListener(ApplicationReadyEvent.class)
    public void warnIfMissing() {
        try {
            if (configService.chatCandidates().isEmpty()) {
                log.warn("未配置可用的对话模型：请在管理后台「模型配置」填写 API Key 并启用至少一个配置");
            }
        } catch (RuntimeException e) {
            log.warn("启动时读取模型配置失败（可在管理后台「模型配置」检查）：{}", e.getMessage());
        }
    }
}
