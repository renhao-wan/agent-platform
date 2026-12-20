package io.github.renhaowan.platform.feishu;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import io.github.renhaowan.platform.agent.memory.AgentSessionService;
import io.github.renhaowan.platform.feishu.entity.FeishuConversation;
import io.github.renhaowan.platform.feishu.mapper.FeishuConversationMapper;
import java.time.LocalDateTime;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;

class FeishuConversationServiceTest {

    private final FeishuConversationMapper mapper = mock(FeishuConversationMapper.class);
    private final AgentSessionService sessionService = mock(AgentSessionService.class);
    private final FeishuConversationService service = new FeishuConversationService(mapper, sessionService);

    private FeishuConversation existing(long userId, String chatId, String sessionKey) {
        FeishuConversation row = new FeishuConversation();
        row.setId(1L);
        row.setOpenId("ou_user");
        row.setChatId(chatId);
        row.setSessionKey(sessionKey);
        row.setUserId(userId);
        row.setCreatedAt(LocalDateTime.now());
        return row;
    }

    @Test
    void existingMappingForSameUserIsReused() {
        when(mapper.selectOne(any(QueryWrapper.class))).thenReturn(existing(2L, "oc_chat", "s-old"));

        FeishuConversation result = service.findOrCreate(2L, "ou_user", "oc_chat");

        assertThat(result.getSessionKey()).isEqualTo("s-old");
        verify(sessionService, never()).createSession(any(), anyString());
        verify(mapper, never()).updateById(any(FeishuConversation.class));
    }

    @Test
    void existingMappingUpdatesChatIdWhenPrivateChatChanges() {
        when(mapper.selectOne(any(QueryWrapper.class))).thenReturn(existing(2L, "oc_old", "s-old"));

        FeishuConversation result = service.findOrCreate(2L, "ou_user", "oc_new");

        assertThat(result.getSessionKey()).isEqualTo("s-old");
        assertThat(result.getChatId()).isEqualTo("oc_new");
        verify(mapper).updateById(result);
        verify(sessionService, never()).createSession(any(), anyString());
    }

    @Test
    void firstMessageCreatesPlatformSessionWithFeishuClientId() {
        when(mapper.selectOne(any(QueryWrapper.class))).thenReturn(null);
        when(sessionService.createSession(2L, FeishuConstants.CLIENT_ID)).thenReturn("s-new");

        FeishuConversation result = service.findOrCreate(2L, "ou_user", "oc_chat");

        assertThat(result.getSessionKey()).isEqualTo("s-new");
        assertThat(result.getUserId()).isEqualTo(2L);
        assertThat(result.getOpenId()).isEqualTo("ou_user");
        verify(mapper).insert(any(FeishuConversation.class));
    }

    @Test
    void reboundOpenIdSwitchesToNewUsersSession() {
        when(mapper.selectOne(any(QueryWrapper.class))).thenReturn(existing(2L, "oc_chat", "s-old"));
        when(sessionService.createSession(9L, FeishuConstants.CLIENT_ID)).thenReturn("s-new-user");

        FeishuConversation result = service.findOrCreate(9L, "ou_user", "oc_chat");

        assertThat(result.getSessionKey()).isEqualTo("s-new-user");
        assertThat(result.getUserId()).isEqualTo(9L);
        verify(mapper).updateById(result);
    }

    @Test
    void concurrentInsertFallsBackToExistingRow() {
        FeishuConversation raced = existing(2L, "oc_chat", "s-raced");
        when(mapper.selectOne(any(QueryWrapper.class))).thenReturn(null).thenReturn(raced);
        when(sessionService.createSession(2L, FeishuConstants.CLIENT_ID)).thenReturn("s-mine");
        doThrow(new DuplicateKeyException("dup")).when(mapper).insert(any(FeishuConversation.class));

        FeishuConversation result = service.findOrCreate(2L, "ou_user", "oc_chat");

        assertThat(result.getSessionKey()).isEqualTo("s-raced");
        verify(mapper).insert(any(FeishuConversation.class));
    }

    @Test
    void findReturnsEmptyForBlankOpenId() {
        assertThat(service.findByOpenId(" ")).isEmpty();
    }
}
