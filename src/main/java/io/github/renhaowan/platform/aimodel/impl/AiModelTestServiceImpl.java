package io.github.renhaowan.platform.aimodel.impl;

import io.github.renhaowan.platform.aimodel.AiModelConfigService;
import io.github.renhaowan.platform.aimodel.AiModelConfigService.ModelConfig;
import io.github.renhaowan.platform.aimodel.AiModelTestService;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.DefaultToolDefinition;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.retry.support.RetryTemplate;
import org.springframework.stereotype.Service;

/**
 * 用一次真实的最小对话请求验证模型配置：接口地址拼接（含 /v1 路径）、API Key、模型名称任何一项不对都会立即失败；
 * 成功后再发一次带工具定义的请求，探测模型是否支持工具调用。
 * <p>短超时（读 20 秒）且不重试，避免管理员在页面上干等；错误信息翻译为可操作的中文提示，不回显密钥。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AiModelTestServiceImpl implements AiModelTestService {

    private static final int CONNECT_TIMEOUT_MS = 5_000;
    private static final int READ_TIMEOUT_MS = 20_000;
    private static final int REPLY_MAX_LENGTH = 80;
    private static final int DETAIL_MAX_LENGTH = 200;
    private static final String PROBE_MESSAGE = "这是连通性测试，请只回复 pong";
    private static final String TOOL_PROBE_MESSAGE = "这是工具调用测试：请调用 connection_probe 工具，把参数 text 设为 ping。";
    private static final Pattern STATUS_PATTERN = Pattern.compile("^\\s*(\\d{3})\\s+-\\s");

    private final AiModelConfigService configService;
    private final ModelClientFactory clientFactory;

    @Override
    public TestResult test(TestCommand command) {
        String baseUrl = normalizeBaseUrl(command.baseUrl());
        String model = normalizeModel(command.model());
        String apiKey = resolveApiKey(command);
        Map<String, Object> extraBody = command.extraBody() == null ? Map.of() : command.extraBody();

        ModelConfig config = new ModelConfig(command.id(), "test", baseUrl, apiKey, model, extraBody);
        // 单次尝试：测试连接失败就立刻返回错误，不重试
        OpenAiChatModel chatModel = clientFactory.chatModel(config, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS,
                RetryTemplate.builder().maxAttempts(1).build());

        long startedAt = System.nanoTime();
        try {
            ChatResponse response = chatModel.call(new Prompt(PROBE_MESSAGE, options(model, extraBody).build()));
            long latencyMs = elapsedMs(startedAt);
            String reply = responseText(response);
            ToolCalling toolCalling = probeToolCalling(chatModel, model, extraBody);
            String message = reply.isEmpty() ? "连接成功（模型返回了空内容）" : "连接成功";
            return new TestResult(true, latencyMs, truncate(reply, REPLY_MAX_LENGTH), toolCalling, message);
        } catch (RuntimeException e) {
            long latencyMs = elapsedMs(startedAt);
            String message = describeFailure(e);
            log.info("模型连接测试失败（{} / {}，耗时 {}ms）：{}", baseUrl, model, latencyMs, message);
            return new TestResult(false, latencyMs, null, ToolCalling.UNKNOWN, message);
        }
    }

    private ToolCalling probeToolCalling(OpenAiChatModel chatModel, String model, Map<String, Object> extraBody) {
        try {
            OpenAiChatOptions.Builder options = options(model, extraBody);
            options.toolCallbacks(List.of(probeCallback()))
                    .internalToolExecutionEnabled(false);
            ChatResponse response = chatModel.call(new Prompt(TOOL_PROBE_MESSAGE, options.build()));
            if (response != null && response.getResult() != null
                    && response.getResult().getOutput() != null
                    && response.getResult().getOutput().hasToolCalls()) {
                return ToolCalling.SUPPORTED;
            }
            return ToolCalling.UNKNOWN;
        } catch (RuntimeException e) {
            log.info("模型工具调用探测失败（{}）：{}", model, e.getMessage());
            return ToolCalling.UNSUPPORTED;
        }
    }

    private static OpenAiChatOptions.Builder options(String model, Map<String, Object> extraBody) {
        OpenAiChatOptions.Builder options = OpenAiChatOptions.builder()
                .model(model)
                .temperature(0.2);
        if (extraBody != null && !extraBody.isEmpty()) {
            options.extraBody(extraBody);
        }
        return options;
    }

    /** 本地探测工具：只用于让模型"有工具可调"，internalToolExecutionEnabled(false) 下平台不会真正执行它。 */
    private static ToolCallback probeCallback() {
        ToolDefinition definition = DefaultToolDefinition.builder()
                .name("connection_probe")
                .description("连接测试工具，把输入的 text 原样返回")
                .inputSchema("{\"type\":\"object\",\"properties\":{\"text\":{\"type\":\"string\","
                        + "\"description\":\"任意文本\"}},\"required\":[\"text\"]}")
                .build();
        return new ToolCallback() {
            @Override
            public ToolDefinition getToolDefinition() {
                return definition;
            }

            @Override
            public String call(String toolInput) {
                return toolInput;
            }
        };
    }

    private String resolveApiKey(TestCommand command) {
        String submitted = command.apiKey() == null ? "" : command.apiKey().trim();
        if (!submitted.isEmpty()) {
            return submitted;
        }
        if (command.id() != null) {
            String saved = configService.requireModel(command.id()).apiKey();
            if (saved != null && !saved.isBlank()) {
                return saved;
            }
        }
        throw new IllegalArgumentException("请填写 API Key 后再测试连接");
    }

    private static String normalizeBaseUrl(String raw) {
        if (raw == null) {
            throw new IllegalArgumentException("接口地址不能为空");
        }
        String value = raw.trim();
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        if (value.isEmpty()) {
            throw new IllegalArgumentException("接口地址不能为空");
        }
        if (!value.startsWith("http://") && !value.startsWith("https://")) {
            throw new IllegalArgumentException("接口地址需以 http:// 或 https:// 开头");
        }
        return value;
    }

    private static String normalizeModel(String raw) {
        String value = raw == null ? "" : raw.trim();
        if (value.isEmpty()) {
            throw new IllegalArgumentException("模型名称不能为空");
        }
        return value;
    }

    private static String responseText(ChatResponse response) {
        if (response == null || response.getResult() == null || response.getResult().getOutput() == null) {
            return "";
        }
        String text = response.getResult().getOutput().getText();
        return text == null ? "" : text.trim();
    }

    /** 把 Spring AI / 网络异常翻译成可操作的中文提示（不含密钥）。 */
    private static String describeFailure(RuntimeException e) {
        Integer status = statusCode(e);
        if (status != null) {
            String detail = truncate(errorBody(e), DETAIL_MAX_LENGTH);
            return switch (status) {
                case 401 -> "鉴权失败（401）：请检查 API Key 是否正确";
                case 403 -> "无访问权限（403）：请检查 API Key 的权限或账户状态";
                case 404 -> "接口地址不存在（404）：请检查接口地址（通常只填域名，不要带 /v1 后缀）";
                case 429 -> "请求被限流（429）：请稍后重试或检查账户配额";
                default -> status >= 500
                        ? "模型服务异常（" + status + "）：" + detail
                        : "请求被拒绝（" + status + "）：" + detail;
            };
        }
        Throwable timeout = findCause(e, SocketTimeoutException.class);
        if (timeout != null) {
            return "请求超时：模型在 " + (READ_TIMEOUT_MS / 1000) + " 秒内未响应";
        }
        Throwable unknownHost = findCause(e, UnknownHostException.class);
        if (unknownHost != null) {
            return "无法解析接口地址域名：请检查接口地址是否正确";
        }
        Throwable refused = findCause(e, ConnectException.class);
        if (refused != null) {
            return "无法连接接口地址：连接被拒绝，请检查地址与端口";
        }
        String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        return "调用失败：" + truncate(message, DETAIL_MAX_LENGTH);
    }

    private static Integer statusCode(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t.getMessage() == null) {
                continue;
            }
            Matcher matcher = STATUS_PATTERN.matcher(t.getMessage());
            if (matcher.find()) {
                return Integer.parseInt(matcher.group(1));
            }
        }
        return null;
    }

    private static String errorBody(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t.getMessage() == null) {
                continue;
            }
            Matcher matcher = STATUS_PATTERN.matcher(t.getMessage());
            if (matcher.find()) {
                String body = t.getMessage().substring(matcher.end()).replaceAll("\\s+", " ").trim();
                return body.isEmpty() ? "模型服务返回错误" : body;
            }
        }
        return "";
    }

    private static <T extends Throwable> T findCause(Throwable e, Class<T> type) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (type.isInstance(t)) {
                return type.cast(t);
            }
        }
        return null;
    }

    private static long elapsedMs(long startedAtNanos) {
        return (System.nanoTime() - startedAtNanos) / 1_000_000;
    }

    private static String truncate(String value, int maxLength) {
        if (value == null) {
            return "";
        }
        if (value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength) + "…";
    }
}
