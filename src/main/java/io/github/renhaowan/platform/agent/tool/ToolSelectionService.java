package io.github.renhaowan.platform.agent.tool;

import java.util.List;
import org.springframework.ai.tool.ToolCallback;

/**
 * 本轮模型的工具选择入口：业务工具走前置路由责任链，内置工具走本地按需筛选，
 * 两者统一在这里组装成一份本轮工具清单。内置工具从不因路由链休眠或兜底而被全量下发。
 */
public interface ToolSelectionService {

    List<ToolCallback> select(String userText);
}
