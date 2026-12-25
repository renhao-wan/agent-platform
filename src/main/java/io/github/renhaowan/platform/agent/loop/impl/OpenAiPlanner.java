package io.github.renhaowan.platform.agent.loop.impl;

import io.github.renhaowan.platform.agent.AgentProperties;
import io.github.renhaowan.platform.agent.loop.Planner;
import io.github.renhaowan.platform.aimodel.AiModelConfigService;
import io.github.renhaowan.platform.aimodel.AiModelConfigService.ModelConfig;
import io.github.renhaowan.platform.aimodel.impl.ModelClientFactory;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.MessageAggregator;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.retry.TransientAiException;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.retry.support.RetryTemplate;
import org.springframework.stereotype.Component;

/**
 * OpenAI 兼容协议规划器（默认供应商 DeepSeek）。
 * 关键：internalToolExecutionEnabled(false) 关闭框架内隐式工具执行，
 * 每轮只取回模型的 toolCalls 决策，执行权在 AgentRunner（插桩：SSE 事件、确认、步数上限）。
 * <p>
 * 兼容性：各家模型供应商的额外请求字段（如思考开关）不写死在平台代码里，
 * 由管理员在模型配置的 {@code extra_body} 中维护，这里原样透传给 OpenAI 兼容请求体。
 * <p>
 * 流式：每步用 stream 读模型响应，正文增量经 {@code textDelta} 回调实时下发；
 * 流结束后由 {@link MessageAggregator} 聚合成完整决策（文本 + toolCalls + usage），
 * 之后是否执行工具仍由 AgentRunner 判断，流式不改变循环控制权。
 * <p>
 * 降级：按配置优先级依次尝试启用的模型配置（第一条为主模型）。单次决策失败且尚未向用户输出任何
 * 文本增量时，换下一个配置重试同一轮决策；决策本身无副作用，换模型重试不会重复执行工具。
 * 若已经流式输出过内容（无法撤回），则不再换模型，直接失败。工具执行始终只由 AgentRunner 做一次。
 */
@Slf4j
@Component
public class OpenAiPlanner implements Planner {

    private static final String NO_CANDIDATE_MESSAGE =
            "未配置可用的对话模型：请在管理后台「模型配置」填写 API Key 并启用至少一个配置";
    private static final int RETRY_MAX_ATTEMPTS = 3;

    private final ModelClientFactory clientFactory;
    private final AiModelConfigService configService;
    private final AgentProperties properties;
    private final Map<Long, CachedClient> clients = new ConcurrentHashMap<>();

    private record CachedClient(ModelConfig config, ChatClient client) {
    }

    public OpenAiPlanner(ModelClientFactory clientFactory, AiModelConfigService configService,
                         AgentProperties properties) {
        this.clientFactory = clientFactory;
        this.configService = configService;
        this.properties = properties;
    }

    @Override
    public String modelName() {
        List<ModelConfig> candidates = configService.chatCandidates();
        if (candidates.isEmpty()) {
            return "unknown";
        }
        String model = candidates.get(0).model();
        return model == null || model.isBlank() ? "unknown" : model;
    }

    /**
     * 单轮决策：把整段对话历史 + 工具清单发给大模型，只取回"这一步怎么走"，不执行任何工具。
     *
     * <p>【白话 Spring AI】ChatClient 是给 ChatModel（底层 HTTP 客户端）套的门面，
     * 链式 API 把 messages（对话历史）+ options（本次调用参数）组装成一个 /chat/completions 报文。
     * 两个关键参数：
     * <ul>
     *   <li>toolCallbacks：告诉模型"你有哪些工具可用"（只下发展示用的 schema 清单）；</li>
     *   <li>internalToolExecutionEnabled(false)：<b>关闭框架的隐式工具执行</b>。Spring AI 默认会
     *       拿到模型 toolCalls 后自己在服务端执行工具再回填、再调一次模型——整个循环藏在框架里，
     *       我们无法插桩（SSE 事件、人工确认、步数熔断都做不了）。关掉后每轮 decide() 只返回
     *       模型的原始决策（AssistantMessage.toolCalls），执行权完全在 AgentRunner 显式循环手里。</li>
     * </ul>
     *
     * @param history   含 system 前缀、历史消息与本轮用户输入的完整上下文
     * @param tools     本轮允许模型选择的工具（前置路由粗筛后的子集）
     * @param textDelta 模型正文增量回调：流式边收边推，可能对应过程说明或最终回答
     * @return 模型单轮决策：要么带 toolCalls（要调工具），要么带文本（最终回答）
     */
    @Override
    public ChatResponse decide(List<Message> history, List<ToolCallback> tools, Consumer<String> textDelta) {
        List<ModelConfig> candidates = configService.chatCandidates();
        evictStaleClients(candidates);
        if (candidates.isEmpty()) {
            throw new IllegalStateException(NO_CANDIDATE_MESSAGE);
        }
        RuntimeException lastFailure = null;
        for (int i = 0; i < candidates.size(); i++) {
            ModelConfig config = candidates.get(i);
            AtomicBoolean emitted = new AtomicBoolean(false);
            try {
                return decideWith(config, history, tools, delta -> {
                    emitted.set(true);
                    textDelta.accept(delta);
                });
            } catch (RuntimeException e) {
                lastFailure = e;
                if (emitted.get()) {
                    // 已经流式输出给用户的内容收不回来，不换模型重试
                    throw e;
                }
                if (i + 1 < candidates.size()) {
                    log.warn("模型调用失败，降级到下一配置：{}({}) → {}({}), 原因：{}",
                            config.name(), config.model(), candidates.get(i + 1).name(),
                            candidates.get(i + 1).model(), failureReason(e));
                }
            }
        }
        throw lastFailure;
    }

    private ChatResponse decideWith(ModelConfig config, List<Message> history, List<ToolCallback> tools,
                                    Consumer<String> textDelta) {
        OpenAiChatOptions.Builder options = OpenAiChatOptions.builder()
                .toolCallbacks(tools)
                .internalToolExecutionEnabled(false)
                .streamUsage(true);
        Map<String, Object> extraBody = config.extraBody();
        if (extraBody != null && !extraBody.isEmpty()) {
            options.extraBody(extraBody);
        }
        // 流式只改变模型响应的读取方式：文本增量即时回调；完整 AssistantMessage
        // （聚合文本 + toolCalls + usage）由 MessageAggregator 收集，流结束后再交回 AgentRunner 决策
        AtomicReference<ChatResponse> aggregated = new AtomicReference<>();
        new MessageAggregator()
                .aggregate(clientFor(config).prompt()
                        .messages(history)
                        .options(options.build())
                        .stream()
                        .chatResponse(), aggregated::set)
                .doOnNext(chunk -> emitTextDelta(chunk, textDelta))
                .blockLast();
        ChatResponse response = aggregated.get();
        if (response == null) {
            throw new IllegalStateException("模型流式响应未返回内容");
        }
        return response;
    }

    /** 按配置 id 缓存客户端；同一配置内容（地址/密钥/模型/额外参数）变化时重建。 */
    private ChatClient clientFor(ModelConfig config) {
        CachedClient cached = clients.get(config.id());
        if (cached != null && cached.config().equals(config)) {
            return cached.client();
        }
        ChatClient client = clientFactory.chatClient(config, properties.getLlmConnectTimeoutMs(),
                properties.getLlmReadTimeoutMs(), retryTemplate());
        clients.put(config.id(), new CachedClient(config, client));
        return client;
    }

    private void evictStaleClients(List<ModelConfig> candidates) {
        Set<Long> candidateIds = candidates.stream().map(ModelConfig::id).collect(Collectors.toSet());
        clients.keySet().removeIf(id -> !candidateIds.contains(id));
    }

    /**
     * 重试策略：只重试供应商限流/5xx（TransientAiException）；读超时/连接失败不重试，
     * 避免供应商挂起时在 loop 线程里反复等待把一次对话拖到分钟级。重试耗尽再走降级换下一个配置。
     */
    private static RetryTemplate retryTemplate() {
        return RetryTemplate.builder()
                .maxAttempts(RETRY_MAX_ATTEMPTS)
                .retryOn(TransientAiException.class)
                .exponentialBackoff(500, 2.0, 4000)
                .build();
    }

    private static String failureReason(RuntimeException e) {
        String message = e.getMessage();
        return message == null || message.isBlank() ? e.getClass().getSimpleName() : message;
    }

    private static void emitTextDelta(ChatResponse chunk, Consumer<String> textDelta) {
        if (chunk == null || chunk.getResult() == null || chunk.getResult().getOutput() == null) {
            return;
        }
        String text = chunk.getResult().getOutput().getText();
        if (text != null && !text.isEmpty()) {
            textDelta.accept(text);
        }
    }
}
