package io.github.renhaowan.platform.agent.memory.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.renhaowan.platform.agent.memory.entity.ChatMessage;
import io.github.renhaowan.platform.agent.memory.entity.ChatSession;
import io.github.renhaowan.platform.agent.memory.entity.Checkpoint;
import io.github.renhaowan.platform.agent.memory.mapper.ChatMessageMapper;
import io.github.renhaowan.platform.agent.memory.mapper.ChatSessionMapper;
import io.github.renhaowan.platform.agent.memory.mapper.CheckpointMapper;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class ChatHistoryCleanerTest {

    private final ChatSessionMapper sessionMapper = mock(ChatSessionMapper.class);
    private final ChatMessageMapper messageMapper = mock(ChatMessageMapper.class);
    private final CheckpointMapper checkpointMapper = mock(CheckpointMapper.class);
    private final ChatHistoryCleaner cleaner =
            new ChatHistoryCleaner(sessionMapper, messageMapper, checkpointMapper);

    private static ChatSession session(String key) {
        ChatSession session = new ChatSession();
        session.setSessionKey(key);
        return session;
    }

    private static ChatMessage message(String key) {
        ChatMessage message = new ChatMessage();
        message.setSessionKey(key);
        return message;
    }

    private static Checkpoint checkpoint(String key) {
        Checkpoint checkpoint = new Checkpoint();
        checkpoint.setSessionKey(key);
        return checkpoint;
    }

    @Test
    @SuppressWarnings("unchecked")
    void deleteSessionsCascadesChildrenAndDeduplicatesKeys() {
        when(checkpointMapper.delete(any())).thenReturn(1);
        when(messageMapper.delete(any())).thenReturn(2);
        when(sessionMapper.delete(any())).thenReturn(1);

        ChatHistoryCleaner.DeletionResult result = cleaner.deleteSessions(
                Arrays.asList("sk-1", "sk-1", " ", null));

        assertThat(result).isEqualTo(new ChatHistoryCleaner.DeletionResult(1, 2, 1));
        verify(checkpointMapper).delete(any());
        verify(messageMapper).delete(any());
        verify(sessionMapper).delete(any());
    }

    @Test
    void deleteByUserQueriesOwnedSessionsAndDeletesThem() {
        when(sessionMapper.selectList(any())).thenReturn(List.of(session("sk-1"), session("sk-2")));
        when(sessionMapper.delete(any())).thenReturn(2);
        when(messageMapper.delete(any())).thenReturn(4);
        when(checkpointMapper.delete(any())).thenReturn(1);

        ChatHistoryCleaner.DeletionResult result = cleaner.deleteByUser(7L);

        assertThat(result).isEqualTo(new ChatHistoryCleaner.DeletionResult(2, 4, 1));
        verify(sessionMapper).selectList(any());
        verify(sessionMapper).delete(any());
    }

    @Test
    void deleteByUserAndEmptyKeysAreNoops() {
        assertThat(cleaner.deleteByUser(null)).isEqualTo(ChatHistoryCleaner.DeletionResult.EMPTY);
        assertThat(cleaner.deleteSessions(List.of())).isEqualTo(ChatHistoryCleaner.DeletionResult.EMPTY);
        when(sessionMapper.selectList(any())).thenReturn(List.of());
        assertThat(cleaner.deleteByUser(7L)).isEqualTo(ChatHistoryCleaner.DeletionResult.EMPTY);
        verify(sessionMapper, never()).delete(any());
        verify(messageMapper, never()).delete(any());
        verify(checkpointMapper, never()).delete(any());
    }

    @Test
    void deleteInactiveBeforeKeepsSessionsWithRecentMessageOrCheckpoint() {
        when(sessionMapper.selectList(any())).thenReturn(List.of(
                session("sk-old"), session("sk-recent-msg"), session("sk-recent-cp")));
        when(messageMapper.selectList(any())).thenReturn(List.of(message("sk-recent-msg")));
        when(checkpointMapper.selectList(any())).thenReturn(List.of(checkpoint("sk-recent-cp")));
        when(sessionMapper.delete(any())).thenReturn(1);
        when(messageMapper.delete(any())).thenReturn(3);
        when(checkpointMapper.delete(any())).thenReturn(1);

        ChatHistoryCleaner.DeletionResult result =
                cleaner.deleteInactiveBefore(LocalDateTime.of(2026, 6, 1, 0, 0));

        assertThat(result).isEqualTo(new ChatHistoryCleaner.DeletionResult(1, 3, 1));
        verify(sessionMapper).delete(any());
        verify(messageMapper).delete(any());
        verify(checkpointMapper).delete(any());
    }

    @Test
    void deleteInactiveBeforeSkipsDeleteWhenAllSessionsStillActive() {
        when(sessionMapper.selectList(any())).thenReturn(List.of(session("sk-active")));
        when(messageMapper.selectList(any())).thenReturn(List.of(message("sk-active")));
        when(checkpointMapper.selectList(any())).thenReturn(List.of());

        ChatHistoryCleaner.DeletionResult result =
                cleaner.deleteInactiveBefore(LocalDateTime.of(2026, 6, 1, 0, 0));

        assertThat(result).isEqualTo(ChatHistoryCleaner.DeletionResult.EMPTY);
        verify(sessionMapper, never()).delete(any());
        verify(messageMapper, never()).delete(any());
        verify(checkpointMapper, never()).delete(any());
    }
}
