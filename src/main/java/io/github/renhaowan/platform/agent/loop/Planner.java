package io.github.renhaowan.platform.agent.loop;

import java.util.List;
import java.util.function.Consumer;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.tool.ToolCallback;

/**
 * 规划器抽象：单轮决策（不执行工具），由 AgentRunner 驱动 ReAct 循环。
 * 抽象为接口使循环可测（测试用脚本化 Planner，不依赖真实 LLM）。
 */
public interface Planner {

    /** 实际使用的模型名，仅用于用量打点；实现未配置时返回 unknown。 */
    default String modelName() {
        return "unknown";
    }

    /**
     * @param history   含 system 前缀、历史消息与本轮用户输入
     * @param tools     本轮入选工具的统一描述物化出的 schema 广告位
     * @param textDelta 模型正文增量回调（流式实现边收边调；无增量的实现可以不调）
     */
    ChatResponse decide(List<Message> history, List<ToolCallback> tools, Consumer<String> textDelta);
}
