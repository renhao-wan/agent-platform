package io.github.renhaowan.platform.agent.tool.builtin;

import java.util.List;

/** 内置工具按需选择器：返回本轮真正需要暴露给模型的内置工具，未命中时不回落全量。 */
public interface BuiltinToolSelector {

    List<BuiltinTool> select(String userText, List<BuiltinTool> candidates);
}
