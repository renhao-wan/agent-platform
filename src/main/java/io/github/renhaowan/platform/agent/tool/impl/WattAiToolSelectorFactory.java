package io.github.renhaowan.platform.agent.tool.impl;

import io.github.renhaowan.platform.agent.AgentProperties;
import io.github.renhaowan.platform.agent.tool.ToolSelector;
import io.github.renhaowan.platform.agent.tool.ToolSelectorFactory;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/** wattai 路由节点工厂：凭证或地址缺失时视为未装配，不拖慢主流程。 */
@Slf4j
@Component
public class WattAiToolSelectorFactory implements ToolSelectorFactory {

    public static final String NAME = "wattai";

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public Optional<ToolSelector> create(AgentProperties properties) {
        AgentProperties.Wattai config = properties.getWattai();
        String apiKey = config.getApiKey();
        String baseUrl = config.getBaseUrl();
        if (apiKey == null || apiKey.isBlank()) {
            // 未配置凭证视为节点不可用：不装配，避免每轮对话都发一次注定失败的请求
            log.warn("wattai 路由未装配：platform.agent.wattai.api-key 为空");
            return Optional.empty();
        }
        if (baseUrl == null || baseUrl.isBlank()) {
            log.warn("wattai 路由未装配：platform.agent.wattai.base-url 为空");
            return Optional.empty();
        }
        return Optional.of(new WattAiToolSelector(
                baseUrl,
                apiKey,
                config.getMinTools(),
                config.getConfidenceThreshold(),
                config.getConnectTimeoutMs(),
                config.getReadTimeoutMs()));
    }
}
