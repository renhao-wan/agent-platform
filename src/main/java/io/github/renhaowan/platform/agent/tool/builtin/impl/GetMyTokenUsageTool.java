package io.github.renhaowan.platform.agent.tool.builtin.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.renhaowan.platform.agent.auth.UserPrincipal;
import io.github.renhaowan.platform.agent.memory.AgentSessionService;
import io.github.renhaowan.platform.agent.tool.builtin.BuiltinTool;
import io.github.renhaowan.platform.agent.tool.builtin.BuiltinToolContext;
import io.github.renhaowan.platform.agent.tool.builtin.BuiltinToolResult;
import io.github.renhaowan.platform.common.PlatformToolNames;
import java.time.LocalDate;
import java.util.Locale;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** 查看当前用户本人的 Token 用量，支持今天、最近 7/30 天与当前会话。 */
@Service
@RequiredArgsConstructor
public class GetMyTokenUsageTool implements BuiltinTool {

    private static final String DESCRIPTION =
            "查看当前登录用户自己的模型 Token 使用量，可按今天、最近 7 天、最近 30 天或当前会话汇总。"
                    + "用户问“用了多少 Token、消耗多少、使用量、调用次数”时调用；只统计本人，不包含其他用户。";

    private static final String INPUT_SCHEMA = """
            {"type":"object","properties":{"period":{"type":"string","enum":["current_session","today","7d","30d"],"description":"统计范围：current_session=当前会话，today=今天，7d=最近7天（含今天），30d=最近30天（含今天）；默认 today"}}}""";

    private static final String USAGE_HINT =
            "getMyTokenUsage 参数无效：period 只能是 current_session、today、7d 或 30d。";

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final AgentSessionService sessionService;

    @Override
    public String name() {
        return PlatformToolNames.GET_MY_TOKEN_USAGE;
    }

    @Override
    public String description() {
        return DESCRIPTION;
    }

    @Override
    public String inputSchema() {
        return INPUT_SCHEMA;
    }

    @Override
    public Set<String> selectionKeywords() {
        return Set.of("token", "用量", "消耗", "使用量", "花费", "额度", "模型调用", "调用次数");
    }

    @Override
    public BuiltinToolResult execute(BuiltinToolContext context, String argumentsJson) {
        UserPrincipal principal = context == null ? null : context.principal();
        if (principal == null) {
            return BuiltinToolResult.error("当前没有可用的登录身份，无法查询 Token 用量。");
        }
        String period = parsePeriod(argumentsJson);
        if (period == null) {
            return BuiltinToolResult.error(USAGE_HINT);
        }
        AgentSessionService.UsageSummary summary;
        String label;
        switch (period) {
            case "today" -> {
                label = "今天";
                summary = sessionService.usageOfUser(principal.uid(), LocalDate.now().atStartOfDay());
            }
            case "7d" -> {
                label = "最近 7 天";
                summary = sessionService.usageOfUser(principal.uid(),
                        LocalDate.now().minusDays(6).atStartOfDay());
            }
            case "30d" -> {
                label = "最近 30 天";
                summary = sessionService.usageOfUser(principal.uid(),
                        LocalDate.now().minusDays(29).atStartOfDay());
            }
            case "current_session" -> {
                String sessionKey = context.sessionKey();
                if (sessionKey == null || sessionKey.isBlank()) {
                    return BuiltinToolResult.error("当前没有可用的会话信息，无法查询当前会话用量。");
                }
                if (!sessionService.ownsSession(sessionKey, principal.uid())) {
                    return BuiltinToolResult.error("只能查询自己的当前会话用量。");
                }
                label = "当前会话";
                summary = sessionService.usageOf(sessionKey);
            }
            default -> {
                return BuiltinToolResult.error(USAGE_HINT);
            }
        }
        return BuiltinToolResult.ok("""
                你的 Token 用量（%s）：
                模型调用次数：%d
                输入 Token：%d
                输出 Token：%d
                合计 Token：%d
                （仅统计当前平台用户本人的用量）""".formatted(
                label, summary.calls(), summary.promptTokens(),
                summary.completionTokens(), summary.totalTokens()));
    }

    private static String parsePeriod(String argumentsJson) {
        if (argumentsJson == null || argumentsJson.isBlank()) {
            return "today";
        }
        try {
            JsonNode args = MAPPER.readTree(argumentsJson);
            if (args == null || !args.isObject()) {
                return null;
            }
            String raw = args.path("period").asText("today");
            String normalized = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
            return normalized.isEmpty() ? "today" : normalized;
        } catch (Exception e) {
            return null;
        }
    }
}
