package io.github.renhaowan.platform.agent.tool.impl;

import io.github.renhaowan.platform.agent.tool.BuiltinToolDescriptor;
import io.github.renhaowan.platform.agent.tool.BusinessToolDescriptor;
import io.github.renhaowan.platform.agent.tool.ToolCatalogService;
import io.github.renhaowan.platform.agent.tool.ToolSelectionService;
import io.github.renhaowan.platform.agent.tool.ToolSelector;
import java.util.ArrayList;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class DefaultToolSelectionService implements ToolSelectionService {

    private final ToolCatalogService toolCatalog;
    private final ToolSelector businessToolSelector;
    private final LexicalToolSelector lexicalToolSelector;

    @Override
    public List<ToolCallback> select(String userText) {
        List<BusinessToolDescriptor> business = toolCatalog.businessCandidates();
        List<BusinessToolDescriptor> selectedBusiness = business.isEmpty()
                ? List.of()
                : businessToolSelector.select(userText, business).orElse(business);
        List<BuiltinToolDescriptor> builtins = toolCatalog.builtinCandidates();
        List<BuiltinToolDescriptor> selectedBuiltins = lexicalToolSelector.select(userText, builtins);

        List<ToolCallback> selected = new ArrayList<>(selectedBusiness.size() + selectedBuiltins.size());
        for (BusinessToolDescriptor descriptor : selectedBusiness) {
            selected.add(toolCatalog.callbackOf(descriptor));
        }
        for (BuiltinToolDescriptor descriptor : selectedBuiltins) {
            selected.add(toolCatalog.callbackOf(descriptor));
        }
        return List.copyOf(selected);
    }
}
