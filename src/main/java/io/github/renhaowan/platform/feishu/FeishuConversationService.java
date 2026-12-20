package io.github.renhaowan.platform.feishu;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import io.github.renhaowan.platform.agent.memory.AgentSessionService;
import io.github.renhaowan.platform.feishu.entity.FeishuConversation;
import io.github.renhaowan.platform.feishu.mapper.FeishuConversationMapper;
import java.time.LocalDateTime;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

/**
 * 飞书私聊会话映射：同一 open_id 复用同一个平台会话（续聊保持历史），
 * 平台会话以调用方 {@code client=feishu} 创建，与控制台会话天然分开。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class FeishuConversationService {

    private final FeishuConversationMapper conversationMapper;
    private final AgentSessionService sessionService;

    public Optional<FeishuConversation> findByOpenId(String openId) {
        if (openId == null || openId.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(conversationMapper.selectOne(
                new QueryWrapper<FeishuConversation>().eq("open_id", openId)));
    }

    /**
     * 取该飞书用户的会话；没有（或归属用户已变）时创建平台会话并写入映射。
     */
    public FeishuConversation findOrCreate(long userId, String openId, String chatId) {
        FeishuConversation existing = findByOpenId(openId).orElse(null);
        LocalDateTime now = LocalDateTime.now();
        if (existing != null && existing.getUserId() != null && existing.getUserId() == userId) {
            if (!chatId.equals(existing.getChatId())) {
                existing.setChatId(chatId);
                existing.setUpdatedAt(now);
                conversationMapper.updateById(existing);
            }
            return existing;
        }
        String sessionKey = sessionService.createSession(userId, FeishuConstants.CLIENT_ID);
        if (existing != null) {
            // open_id 已改绑到另一个平台用户：旧会话保留在库里，映射切到新用户的会话
            existing.setUserId(userId);
            existing.setChatId(chatId);
            existing.setSessionKey(sessionKey);
            existing.setUpdatedAt(now);
            conversationMapper.updateById(existing);
            return existing;
        }
        FeishuConversation row = new FeishuConversation();
        row.setOpenId(openId);
        row.setChatId(chatId);
        row.setSessionKey(sessionKey);
        row.setUserId(userId);
        row.setCreatedAt(now);
        row.setUpdatedAt(now);
        try {
            conversationMapper.insert(row);
            return row;
        } catch (DuplicateKeyException e) {
            // 同用户并发首聊：另一个线程已插入，回读即可
            log.debug("飞书会话映射并发插入，回读已有记录 openId={}", openId);
            FeishuConversation raced = findByOpenId(openId).orElseThrow(() -> e);
            if (raced.getUserId() == null || raced.getUserId() != userId) {
                throw e;
            }
            return raced;
        }
    }
}
