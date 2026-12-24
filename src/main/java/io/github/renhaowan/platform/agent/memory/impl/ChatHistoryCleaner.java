package io.github.renhaowan.platform.agent.memory.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import io.github.renhaowan.platform.agent.memory.entity.ChatMessage;
import io.github.renhaowan.platform.agent.memory.entity.ChatSession;
import io.github.renhaowan.platform.agent.memory.entity.Checkpoint;
import io.github.renhaowan.platform.agent.memory.mapper.ChatMessageMapper;
import io.github.renhaowan.platform.agent.memory.mapper.ChatSessionMapper;
import io.github.renhaowan.platform.agent.memory.mapper.CheckpointMapper;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 对话数据级联删除的唯一入口：消息、上下文摘要与会话按 session_key 成组清理。
 * <p>单会话删除、用户注销、保留期清理都通过这里删除，避免表结构变化时三处规则漂移。
 */
@Component
@RequiredArgsConstructor
public class ChatHistoryCleaner {

    private final ChatSessionMapper sessionMapper;
    private final ChatMessageMapper messageMapper;
    private final CheckpointMapper checkpointMapper;

    public DeletionResult deleteSessions(Collection<String> sessionKeys) {
        if (sessionKeys == null || sessionKeys.isEmpty()) {
            return DeletionResult.EMPTY;
        }
        Set<String> keys = new LinkedHashSet<>();
        for (String key : sessionKeys) {
            if (key != null && !key.isBlank()) {
                keys.add(key);
            }
        }
        if (keys.isEmpty()) {
            return DeletionResult.EMPTY;
        }
        List<String> keyList = new ArrayList<>(keys);
        int checkpoints = checkpointMapper.delete(
                new QueryWrapper<Checkpoint>().in("session_key", keyList));
        int messages = messageMapper.delete(
                new QueryWrapper<ChatMessage>().in("session_key", keyList));
        int sessions = sessionMapper.delete(
                new QueryWrapper<ChatSession>().in("session_key", keyList));
        return new DeletionResult(sessions, messages, checkpoints);
    }

    /** 删除某用户的全部对话数据。 */
    public DeletionResult deleteByUser(Long userId) {
        if (userId == null) {
            return DeletionResult.EMPTY;
        }
        List<ChatSession> sessions = sessionMapper.selectList(
                new QueryWrapper<ChatSession>().eq("user_id", userId));
        if (sessions == null || sessions.isEmpty()) {
            return DeletionResult.EMPTY;
        }
        Set<String> keys = new LinkedHashSet<>();
        for (ChatSession session : sessions) {
            if (session.getSessionKey() != null) {
                keys.add(session.getSessionKey());
            }
        }
        return deleteSessions(keys);
    }

    /**
     * 保留期清理：删除创建时间早于 cutoff、且窗口内没有新消息或新摘要的会话及其附属数据。
     */
    public DeletionResult deleteInactiveBefore(LocalDateTime cutoff) {
        List<ChatSession> oldSessions = sessionMapper.selectList(
                new QueryWrapper<ChatSession>().lt("created_at", cutoff));
        if (oldSessions == null || oldSessions.isEmpty()) {
            return DeletionResult.EMPTY;
        }
        Set<String> activeKeys = new HashSet<>();
        List<ChatMessage> recentMessages = messageMapper.selectList(
                new QueryWrapper<ChatMessage>().select("DISTINCT session_key").ge("created_at", cutoff));
        if (recentMessages != null) {
            for (ChatMessage message : recentMessages) {
                if (message.getSessionKey() != null) {
                    activeKeys.add(message.getSessionKey());
                }
            }
        }
        List<Checkpoint> recentCheckpoints = checkpointMapper.selectList(
                new QueryWrapper<Checkpoint>().select("DISTINCT session_key").ge("created_at", cutoff));
        if (recentCheckpoints != null) {
            for (Checkpoint checkpoint : recentCheckpoints) {
                if (checkpoint.getSessionKey() != null) {
                    activeKeys.add(checkpoint.getSessionKey());
                }
            }
        }
        Set<String> expiredKeys = new LinkedHashSet<>();
        for (ChatSession session : oldSessions) {
            if (session.getSessionKey() != null && !activeKeys.contains(session.getSessionKey())) {
                expiredKeys.add(session.getSessionKey());
            }
        }
        return deleteSessions(expiredKeys);
    }

    public record DeletionResult(int sessions, int messages, int checkpoints) {

        public static final DeletionResult EMPTY = new DeletionResult(0, 0, 0);
    }
}
