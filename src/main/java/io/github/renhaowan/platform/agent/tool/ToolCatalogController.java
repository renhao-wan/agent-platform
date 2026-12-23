package io.github.renhaowan.platform.agent.tool;

import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** 对话端只读工具清单：共用最小公共字段，权限要求仅业务工具有。 */
@RestController
@RequiredArgsConstructor
public class ToolCatalogController {

    public record ToolBrief(String name, String description, String requiredPermission) {
    }

    private final ToolCatalogService toolCatalog;

    @GetMapping("/api/v1/tools")
    public List<ToolBrief> list() {
        return toolCatalog.candidates().stream()
                .map(tool -> new ToolBrief(
                        tool.name(),
                        tool.description(),
                        tool instanceof BusinessToolDescriptor business
                                ? business.requiredPermission() : null))
                .toList();
    }
}
