package io.github.renhaowan.platform.agent.tool.builtin;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/** 内置工具注册表：按名称查找、执行并统一兜底异常。 */
public interface BuiltinToolRegistry {

    List<BuiltinTool> tools();

    /** 当前进程加载内置工具的登记时间；内置工具由代码注册，无数据库更新时间。 */
    LocalDateTime loadedAt();

    Optional<BuiltinTool> find(String name);

    boolean handles(String name);

    /** 执行内置工具；工具不存在或内部异常都转换为可读错误文本。 */
    BuiltinToolResult execute(String name, BuiltinToolContext context, String argumentsJson);
}
