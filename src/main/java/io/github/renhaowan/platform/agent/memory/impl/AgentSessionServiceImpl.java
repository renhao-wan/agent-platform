package io.github.renhaowan.platform.agent.memory.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import io.github.renhaowan.platform.agent.memory.AgentSessionService;
import io.github.renhaowan.platform.agent.memory.entity.ChatMessage;
import io.github.renhaowan.platform.agent.memory.mapper.ChatMessageMapper;
import io.github.renhaowan.platform.agent.memory.entity.ChatSession;
import io.github.renhaowan.platform.agent.memory.mapper.ChatSessionMapper;
import io.github.renhaowan.platform.agent.memory.entity.Checkpoint;
import io.github.renhaowan.platform.agent.memory.entity.LlmUsage;
import io.github.renhaowan.platform.agent.memory.mapper.CheckpointMapper;
import io.github.renhaowan.platform.agent.memory.mapper.LlmUsageMapper;
import jakarta.annotation.PreDestroy;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** AgentSessionService 接口实现。 */
@RequiredArgsConstructor
@Service
public class AgentSessionServiceImpl implements AgentSessionService {

    private final ChatSessionMapper sessionMapper;
    private final ChatMessageMapper messageMapper;
    private final CheckpointMapper checkpointMapper;
    private final LlmUsageMapper usageMapper;

    @Override
    public String createSession(Long userId, String clientId) {
        String sessionKey = java.util.UUID.randomUUID().toString();
        ChatSession session = new ChatSession();
        session.setSessionKey(sessionKey);
        session.setUserId(userId);
        session.setClientId(clientId == null || clientId.isBlank() ? "console" : clientId);
        sessionMapper.insert(session);
        return sessionKey;
    }

    @Override
    public void appendMessage(String sessionKey, String role, String content, String toolName,
                              String toolArguments) {
        ChatMessage message = new ChatMessage();
        message.setSessionKey(sessionKey);
        message.setRole(role);
        message.setContent(content);
        message.setToolName(toolName);
        message.setToolArguments(toolArguments);
        message.setTraceId(io.github.renhaowan.platform.common.TraceContext.currentTraceId());
        messageMapper.insert(message);
    }

    @Override
    public List<ChatMessage> loadHistory(String sessionKey) {
        // 取最近 200 条再反转回时间正序；取最早 200 条会在长会话里丢掉最新上下文
        List<ChatMessage> recent = new java.util.ArrayList<>(messageMapper.selectList(
                new QueryWrapper<ChatMessage>()
                        .eq("session_key", sessionKey).orderByDesc("id").last("LIMIT 200")));
        java.util.Collections.reverse(recent);
        return recent;
    }

    @Override
    public UsageSummary usageOf(String sessionKey) {
        return summarizeUsage(usageMapper.selectList(new QueryWrapper<LlmUsage>()
                .eq("session_key", sessionKey)));
    }

    @Override
    public UsageSummary usageOfUser(Long userId, LocalDateTime since) {
        if (userId == null) {
            return new UsageSummary(0, 0, 0, 0);
        }
        List<String> sessionKeys = sessionMapper.selectList(new QueryWrapper<ChatSession>()
                        .eq("user_id", userId))
                .stream().map(ChatSession::getSessionKey).toList();
        if (sessionKeys.isEmpty()) {
            return new UsageSummary(0, 0, 0, 0);
        }
        QueryWrapper<LlmUsage> query = new QueryWrapper<LlmUsage>().in("session_key", sessionKeys);
        if (since != null) {
            query.ge("created_at", since);
        }
        return summarizeUsage(usageMapper.selectList(query));
    }

    private static UsageSummary summarizeUsage(List<LlmUsage> rows) {
        int prompt = 0;
        int completion = 0;
        for (LlmUsage row : rows) {
            prompt += row.getPromptTokens() == null ? 0 : row.getPromptTokens();
            completion += row.getCompletionTokens() == null ? 0 : row.getCompletionTokens();
        }
        return new UsageSummary(prompt, completion, prompt + completion, rows.size());
    }

    @Override
    public List<SessionSummary> listSessions(Long userId, String clientId) {
        if (userId == null) {
            return List.of();
        }
        List<ChatSession> sessions = sessionMapper.selectList(new QueryWrapper<ChatSession>()
                .eq("user_id", userId)
                .eq("client_id", clientId == null || clientId.isBlank() ? "console" : clientId)
                .orderByDesc("id").last("LIMIT 50"));
        if (sessions.isEmpty()) {
            return List.of();
        }

        // 标题取自定义名称或首条用户消息：一次 IN 查询后在内存里分组，避免逐会话 N+1
        Map<String, String> titles = firstMessageTitles(sessions);
        return sessions.stream()
                .map(session -> new SessionSummary(
                        session.getSessionKey(), displayTitle(session, titles), session.getCreatedAt()))
                .toList();
    }

    private Map<String, String> firstMessageTitles(List<ChatSession> sessions) {
        Map<String, String> titles = new HashMap<>();
        if (sessions.isEmpty()) {
            return titles;
        }
        List<String> keys = sessions.stream().map(ChatSession::getSessionKey).toList();
        for (ChatMessage message : messageMapper.selectList(new QueryWrapper<ChatMessage>()
                .in("session_key", keys).eq("role", ChatMessage.ROLE_USER).orderByAsc("id"))) {
            titles.putIfAbsent(message.getSessionKey(), summarize(message.getContent()));
        }
        return titles;
    }

    private static String displayTitle(ChatSession session, Map<String, String> derivedTitles) {
        String custom = session.getTitle() == null ? "" : session.getTitle().trim();
        return custom.isEmpty() ? derivedTitles.getOrDefault(session.getSessionKey(), "新对话") : custom;
    }

    @Override
    public UsageTrend usageTrendOfClient(String clientId, int days) {
        return buildUsageTrend(clientId, days, false);
    }

    @Override
    public UsageTrend platformUsageTrend(int days) {
        return buildUsageTrend(null, days, true);
    }

    private UsageTrend buildUsageTrend(String clientId, int days, boolean allClients) {
        int window = Math.max(1, Math.min(days, 30));
        LocalDate today = LocalDate.now();
        LocalDate start = today.minusDays(window - 1L);
        Map<LocalDate, int[]> buckets = new LinkedHashMap<>();
        for (int i = 0; i < window; i++) {
            buckets.put(start.plusDays(i), new int[]{0, 0, 0});
        }
        QueryWrapper<LlmUsage> query = new QueryWrapper<LlmUsage>()
                .ge("created_at", start.atStartOfDay());
        if (!allClients) {
            if (clientId == null || clientId.isBlank()) {
                return toTrend(window, buckets);
            }
            query.eq("client_id", clientId);
        }
        for (LlmUsage row : usageMapper.selectList(query)) {
            if (row.getCreatedAt() == null) {
                continue;
            }
            int[] bucket = buckets.get(row.getCreatedAt().toLocalDate());
            if (bucket == null) {
                continue;
            }
            bucket[0] += 1;
            bucket[1] += row.getPromptTokens() == null ? 0 : row.getPromptTokens();
            bucket[2] += row.getCompletionTokens() == null ? 0 : row.getCompletionTokens();
        }
        return toTrend(window, buckets);
    }

    private static UsageTrend toTrend(int window, Map<LocalDate, int[]> buckets) {
        List<UsageDailyPoint> points = new ArrayList<>(window);
        buckets.forEach((date, bucket) -> points.add(new UsageDailyPoint(
                date.toString(), bucket[0], bucket[1], bucket[2], bucket[1] + bucket[2])));
        return new UsageTrend(window, points);
    }

    @Override
    public Optional<SessionSummary> renameSession(String sessionKey, Long userId, String title) {
        String normalized = title == null ? "" : title.replaceAll("\\s+", " ").trim();
        if (normalized.isEmpty() || normalized.length() > 60) {
            throw new IllegalArgumentException("会话名称不能为空且不超过 60 字符");
        }
        ChatSession session = sessionMapper.selectOne(
                new QueryWrapper<ChatSession>().eq("session_key", sessionKey));
        if (session == null || session.getUserId() == null || !session.getUserId().equals(userId)) {
            return Optional.empty();
        }
        session.setTitle(normalized);
        sessionMapper.updateById(session);
        return Optional.of(new SessionSummary(sessionKey, normalized, session.getCreatedAt()));
    }

    @Override
    public List<ClientSessionView> listSessionsByClient(String clientId) {
        if (clientId == null || clientId.isBlank()) {
            return List.of();
        }
        List<ChatSession> sessions = sessionMapper.selectList(new QueryWrapper<ChatSession>()
                .eq("client_id", clientId).orderByDesc("id").last("LIMIT 200"));
        Map<String, String> titles = firstMessageTitles(sessions);
        return sessions.stream()
                .map(session -> new ClientSessionView(session.getSessionKey(),
                        displayTitle(session, titles), session.getUserId(),
                        session.getClientId(), session.getCreatedAt()))
                .toList();
    }

    @Override
    public UsageSummary usageOfClient(String clientId) {
        if (clientId == null || clientId.isBlank()) {
            return new UsageSummary(0, 0, 0, 0);
        }
        List<LlmUsage> rows = usageMapper.selectList(new QueryWrapper<LlmUsage>()
                .eq("client_id", clientId));
        return summarizeUsage(rows);
    }

    /** 会话列表标题：压平空白并截断，完整内容仍在该会话的消息里。 */
    private static String summarize(String content) {
        String text = content == null ? "" : content.replaceAll("\\s+", " ").trim();
        if (text.isEmpty()) {
            return "新对话";
        }
        return text.length() <= 24 ? text : text.substring(0, 24) + "…";
    }

    @Override
    public void saveCheckpoint(String sessionKey, String summary) {
        Checkpoint checkpoint = new Checkpoint();
        checkpoint.setSessionKey(sessionKey);
        checkpoint.setSummary(summary);
        checkpointMapper.insert(checkpoint);
    }

    @Override
    public Optional<ChatSession> findBySessionKey(String sessionKey) {
        return Optional.ofNullable(sessionMapper.selectOne(
                new QueryWrapper<ChatSession>().eq("session_key", sessionKey)));
    }

    @Override
    public boolean ownsSession(String sessionKey, Long userId) {
        // deny by default：查无会话不等于"可以续聊"，否则任意自造 key 都能写入孤儿消息，
        // 且同一 key 可被其他用户复用
        return findBySessionKey(sessionKey)
                .map(session -> session.getUserId() != null && session.getUserId().equals(userId))
                .orElse(false);
    }

    @Override
    @Transactional
    public boolean deleteSession(String sessionKey, Long userId) {
        ChatSession session = sessionMapper.selectOne(
                new QueryWrapper<ChatSession>().eq("session_key", sessionKey));
        if (session == null) {
            return false;
        }
        if (session.getUserId() != null && !session.getUserId().equals(userId)) {
            return false;
        }
        checkpointMapper.delete(new QueryWrapper<Checkpoint>().eq("session_key", sessionKey));
        messageMapper.delete(new QueryWrapper<ChatMessage>().eq("session_key", sessionKey));
        // 用业务键删除而不是 id：调用方拿到的就是 sessionKey，少一次主键转换
        sessionMapper.delete(new QueryWrapper<ChatSession>().eq("session_key", sessionKey));
        return true;
    }

    @Override
    @PreDestroy
    public void shutdown() {
        // no-op，预留优雅关闭钩子
    }
}
