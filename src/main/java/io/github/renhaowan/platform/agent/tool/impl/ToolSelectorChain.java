package io.github.renhaowan.platform.agent.tool.impl;

import io.github.renhaowan.platform.agent.tool.BusinessToolDescriptor;
import io.github.renhaowan.platform.agent.tool.ToolSelector;
import java.util.List;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;

/**
 * 业务工具路由责任链（按装配顺序逐环尝试）：阈值休眠、逐环弃权/异常传递、链尾回落业务全量。
 */
@Slf4j
public class ToolSelectorChain implements ToolSelector {

    private final List<ToolSelector> handlers;
    private final int toolCountThreshold;

    public ToolSelectorChain(List<ToolSelector> handlers, int toolCountThreshold) {
        this.handlers = List.copyOf(handlers);
        this.toolCountThreshold = toolCountThreshold;
    }

    @Override
    public Optional<List<BusinessToolDescriptor>> select(String userText, List<BusinessToolDescriptor> allTools) {
        if (allTools.size() < toolCountThreshold) {
            return Optional.of(allTools);
        }
        for (ToolSelector handler : handlers) {
            Optional<List<BusinessToolDescriptor>> routed;
            try {
                routed = handler.select(userText, allTools);
            } catch (Exception e) {
                log.warn("route handler {} threw, pass to next: {}",
                        handler.getClass().getSimpleName(), e.getMessage());
                continue;
            }
            if (routed.isPresent()) {
                log.debug("route handler {} took over: {} -> {} tools",
                        handler.getClass().getSimpleName(), allTools.size(), routed.get().size());
                return routed;
            }
        }
        return Optional.of(allTools);
    }
}
