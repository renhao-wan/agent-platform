package io.github.renhaowan.platform.agent.tool;

import java.util.List;
import org.springframework.ai.tool.ToolCallback;

/**
 * 本轮模型的工具选择入口：所有可用工具在同一候选通道内，入选后物化为模型可调用的 ToolCallback。
 * 当前阶段全量下发；具体选择策略后续统一设计。
 */
public interface ToolSelectionService {

    List<ToolCallback> select(String userText);
}
