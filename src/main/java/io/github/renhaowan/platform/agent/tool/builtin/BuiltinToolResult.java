package io.github.renhaowan.platform.agent.tool.builtin;

/** 内置工具执行结果；失败也以文本返回，不抛异常中断 ReAct 循环。 */
public record BuiltinToolResult(boolean isError, String text) {

    public static BuiltinToolResult ok(String text) {
        return new BuiltinToolResult(false, text == null ? "" : text);
    }

    public static BuiltinToolResult error(String text) {
        return new BuiltinToolResult(true, text == null ? "" : text);
    }
}
