package io.github.renhaowan.platform.agent.auth.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import io.github.renhaowan.platform.agent.auth.RbacAuditService;
import io.github.renhaowan.platform.agent.auth.RbacGuard;
import io.github.renhaowan.platform.agent.auth.entity.AppUser;
import io.github.renhaowan.platform.agent.auth.entity.UserBusinessRole;
import io.github.renhaowan.platform.agent.auth.entity.UserIdentity;
import io.github.renhaowan.platform.agent.auth.entity.UserPlatformRole;
import io.github.renhaowan.platform.agent.auth.mapper.AppUserMapper;
import io.github.renhaowan.platform.agent.auth.mapper.UserBusinessRoleMapper;
import io.github.renhaowan.platform.agent.auth.mapper.UserIdentityMapper;
import io.github.renhaowan.platform.agent.auth.mapper.UserPlatformRoleMapper;
import io.github.renhaowan.platform.agent.memory.impl.ChatHistoryCleaner;
import io.github.renhaowan.platform.feishu.entity.FeishuConversation;
import io.github.renhaowan.platform.feishu.mapper.FeishuConversationMapper;
import io.github.renhaowan.platform.gateway.mapping.UserMapping;
import io.github.renhaowan.platform.gateway.mapping.UserMappingMapper;
import io.github.renhaowan.platform.gateway.usertoken.entity.UserToken;
import io.github.renhaowan.platform.gateway.usertoken.entity.UserTokenBindCode;
import io.github.renhaowan.platform.gateway.usertoken.entity.UserTokenOAuthState;
import io.github.renhaowan.platform.gateway.usertoken.mapper.UserTokenBindCodeMapper;
import io.github.renhaowan.platform.gateway.usertoken.mapper.UserTokenMapper;
import io.github.renhaowan.platform.gateway.usertoken.mapper.UserTokenOAuthStateMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 注销用户：先停用再永久删除，级联清理个人数据与所有绑定。
 * <p>保留匿名 LLM 用量与审计日志用于成本统计和追溯；对话消息、摘要、会话、身份、映射、个人令牌与飞书会话一并删除。
 */
@Service
@RequiredArgsConstructor
public class UserDeletionService {

    private final AppUserMapper userMapper;
    private final UserPlatformRoleMapper userPlatformRoleMapper;
    private final UserBusinessRoleMapper userBusinessRoleMapper;
    private final UserIdentityMapper userIdentityMapper;
    private final UserMappingMapper userMappingMapper;
    private final UserTokenMapper userTokenMapper;
    private final UserTokenBindCodeMapper userTokenBindCodeMapper;
    private final UserTokenOAuthStateMapper userTokenOAuthStateMapper;
    private final FeishuConversationMapper feishuConversationMapper;
    private final ChatHistoryCleaner historyCleaner;
    private final RbacGuard rbacGuard;
    private final RbacAuditService auditService;

    @Transactional
    public boolean delete(long userId, long actorUid) {
        AppUser user = userMapper.selectById(userId);
        if (user == null) {
            return false;
        }
        if (userId == actorUid) {
            throw new IllegalArgumentException("不能删除当前登录账号");
        }
        if (user.getStatus() != null && user.getStatus() == AppUser.STATUS_ENABLED) {
            throw new IllegalArgumentException("请先停用用户再删除");
        }
        rbacGuard.assertDisableKeepsManager(userId);

        int sessionsDeleted = historyCleaner.deleteByUser(userId).sessions();

        userPlatformRoleMapper.delete(new QueryWrapper<UserPlatformRole>().eq("user_id", userId));
        userBusinessRoleMapper.delete(new QueryWrapper<UserBusinessRole>().eq("user_id", userId));
        userIdentityMapper.delete(new QueryWrapper<UserIdentity>().eq("user_id", userId));
        userMappingMapper.delete(new QueryWrapper<UserMapping>().eq("user_id", userId));
        userTokenMapper.delete(new QueryWrapper<UserToken>().eq("user_id", userId));
        userTokenBindCodeMapper.delete(new QueryWrapper<UserTokenBindCode>().eq("user_id", userId));
        userTokenOAuthStateMapper.delete(new QueryWrapper<UserTokenOAuthState>().eq("user_id", userId));
        feishuConversationMapper.delete(new QueryWrapper<FeishuConversation>().eq("user_id", userId));
        userMapper.deleteById(userId);

        auditService.record("user.delete", "user", String.valueOf(userId),
                "注销用户 " + user.getUsername() + "（清理会话 " + sessionsDeleted + " 个）", null);
        return true;
    }
}
