package io.github.renhaowan.platform.gateway.registry.impl;

import io.github.renhaowan.platform.agent.AgentProperties;
import io.github.renhaowan.platform.gateway.credential.SourceCredentialChangedEvent;
import io.github.renhaowan.platform.gateway.registry.ToolCatalogChangedEvent;
import io.github.renhaowan.platform.gateway.registry.ToolRegistryService;
import io.github.renhaowan.platform.gateway.registry.entity.ToolSource;
import io.github.renhaowan.platform.gateway.registry.mapper.ToolSourceMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/** 来源行的生命周期动作：构造、静默刷新、下线并通知工具目录与动态令牌缓存失效。 */
@Slf4j
@Component
public class SourceLifecycleService {

    private final ToolSourceMapper sourceMapper;
    private final AgentProperties agentProperties;
    private final ToolRegistryService registryService;
    private final ApplicationEventPublisher events;

    public SourceLifecycleService(ToolSourceMapper sourceMapper,
                                  AgentProperties agentProperties,
                                  ToolRegistryService registryService,
                                  ApplicationEventPublisher events) {
        this.sourceMapper = sourceMapper;
        this.agentProperties = agentProperties;
        this.registryService = registryService;
        this.events = events;
    }

    public ToolSource newSource(String key, String contractUrl, String baseUrl, String origin) {
        ToolSource source = new ToolSource();
        source.setSourceKey(key);
        source.setGatewayId(agentProperties.getGatewayId());
        source.setContractUrl(contractUrl);
        source.setBaseUrl(SourceConfigSupport.blankToNull(baseUrl));
        source.setOrigin(origin);
        source.setEnabled(1);
        source.setStatus(ToolSource.STATUS_PENDING);
        source.setToolCount(0);
        source.setLastAdded(0);
        source.setLastUpdated(0);
        source.setLastStale(0);
        source.setLastBreaking(0);
        return source;
    }

    public void updateQuietly(ToolSource source) {
        try {
            sourceMapper.updateById(source);
        } catch (Exception e) {
            log.warn("写入来源 {} 失败：{}", source.getSourceKey(), e.toString());
        }
    }

    public void retireRow(ToolSource source) {
        source.setEnabled(0);
        source.setStatus(ToolSource.STATUS_RETIRED);
        updateQuietly(source);
        int offlined = registryService.retireSource(
                source.getGatewayId() == null ? agentProperties.getGatewayId() : source.getGatewayId(),
                source.getSourceKey());
        log.info("来源 {} 已下线，软下线工具 {} 个", source.getSourceKey(), offlined);
        events.publishEvent(new ToolCatalogChangedEvent(source.getSourceKey()));
        // 来源禁用/下线时让该来源的动态令牌缓存立即失效（版本 0 表示来源级失效）
        events.publishEvent(new SourceCredentialChangedEvent(source.getSourceKey(), "*", 0L));
    }
}
