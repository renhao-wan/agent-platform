package io.github.renhaowan.platform.agent.tool.impl;

import io.github.renhaowan.platform.agent.tool.DynamicToolRegistry;
import io.github.renhaowan.platform.agent.tool.ToolSelector;
import io.github.renhaowan.platform.agent.tool.ToolSelectionService;
import io.github.renhaowan.platform.agent.tool.builtin.BuiltinTool;
import io.github.renhaowan.platform.agent.tool.builtin.BuiltinToolRegistry;
import io.github.renhaowan.platform.agent.tool.builtin.BuiltinToolSelector;
import java.util.ArrayList;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class DefaultToolSelectionService implements ToolSelectionService {

    private final DynamicToolRegistry toolRegistry;
    private final ToolSelector toolSelector;
    private final BuiltinToolRegistry builtinToolRegistry;
    private final BuiltinToolSelector builtinToolSelector;

    @Override
    public List<ToolCallback> select(String userText) {
        List<ToolCallback> business = toolRegistry.callbacks();
        List<ToolCallback> selectedBusiness = toolSelector.select(userText, business).orElse(business);
        List<BuiltinTool> selectedBuiltins = builtinToolSelector.select(userText, builtinToolRegistry.tools());

        List<ToolCallback> selected = new ArrayList<>(selectedBusiness.size() + selectedBuiltins.size());
        selected.addAll(selectedBusiness);
        for (BuiltinTool builtin : selectedBuiltins) {
            selected.add(builtin.callback());
        }
        return List.copyOf(selected);
    }
}
