package io.github.renhaowan.platform.agent.tool;

import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 统一工具目录（对话端只读清单）：业务工具与平台内置工具归一为统一 ToolDescriptor 后的简要视图。
 * <p>
 * 与模型选择链路同源——管理端可启用的业务工具与内置工具都在这里列出；业务工具的权限要求随行返回，
 * 让用户看得见"有能力、但当前身份不够"，而不是以为功能不存在。内置工具无来源凭证与权限要求。
 * <p>
 * 只出 {@code name} / {@code description} / {@code requiredPermission}：
 * 凭证、来源连接配置、HTTP 地址与原始 Schema 均不出这个边界。
 */
@RestController
@RequiredArgsConstructor
public class ToolCatalogController {

    public record ToolBrief(String name, String description, String requiredPermission) {
    }

    private final ToolCatalogService toolCatalog;

    @GetMapping("/api/v1/tools")
    public List<ToolBrief> list() {
        return toolCatalog.candidates().stream()
                .map(tool -> new ToolBrief(tool.name(), tool.description(), tool.requiredPermission()))
                .toList();
    }
}
