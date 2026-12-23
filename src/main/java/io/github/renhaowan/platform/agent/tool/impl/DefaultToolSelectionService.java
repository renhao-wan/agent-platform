package io.github.renhaowan.platform.agent.tool.impl;

import io.github.renhaowan.platform.agent.tool.ToolCatalogService;
import io.github.renhaowan.platform.agent.tool.ToolSelectionService;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.stereotype.Service;

/**
 * 工具选择入口：当前把全部可用工具放入同一候选通道，不按来源类型分派。
 * 具体怎样缩减候选集是后续独立设计；之后只在这一层演进，不改工具描述与执行链路。
 */
@Service
@RequiredArgsConstructor
public class DefaultToolSelectionService implements ToolSelectionService {

    private final ToolCatalogService toolCatalog;

    @Override
    public List<ToolCallback> select(String userText) {
        return toolCatalog.candidates().stream()
                .map(toolCatalog::callbackOf)
                .toList();
    }
}
