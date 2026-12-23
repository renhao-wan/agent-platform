package io.github.renhaowan.platform.agent.tool;

import java.util.List;
import java.util.Optional;

/** 业务工具前置路由责任链节点（System One 决策模型扩展点，见 docs/decisions/04-工具前置路由.md）。 */
public interface ToolSelector {

    /**
     * @param userText 当前用户话术
     * @param allTools 全量业务工具候选
     * @return Optional.of(筛选后业务工具集) = 本环接管；Optional.empty() = 本环弃权，交由下一环处理
     */
    Optional<List<BusinessToolDescriptor>> select(String userText, List<BusinessToolDescriptor> allTools);
}
