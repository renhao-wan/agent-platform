package io.github.renhaowan.platform.agent.tool;

import java.util.List;

/** 统一选择策略：输入和输出都是工具描述，不绑定具体执行实现。 */
public interface ToolSelectionStrategy {

    List<ToolDescriptor> select(String userText, List<ToolDescriptor> candidates);
}
