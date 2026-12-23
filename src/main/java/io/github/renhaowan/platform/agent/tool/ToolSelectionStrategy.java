package io.github.renhaowan.platform.agent.tool;

import java.util.List;

/** 单一来源工具的按需选择策略：只操作该类型自己的 descriptor，不引入跨类型可空字段。 */
public interface ToolSelectionStrategy<T> {

    List<T> select(String userText, List<T> candidates);
}
