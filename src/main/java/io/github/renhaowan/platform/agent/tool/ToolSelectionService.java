package io.github.renhaowan.platform.agent.tool;

import java.util.List;
import java.util.Optional;

/**
 * 本轮模型的工具选择入口：所有候选统一为 {@link ToolDescriptor}，按来源进入对应选择策略，
 * 再只把入选工具物化成本轮下发给模型的 {@code ToolCallback}。
 * 未入选的工具不会进入模型上下文。
 */
public interface ToolSelectionService {

    List<org.springframework.ai.tool.ToolCallback> select(String userText);
}
