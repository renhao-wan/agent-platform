package io.github.renhaowan.platform.gateway.registry;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import io.github.renhaowan.platform.agent.auth.RbacAuditService;
import io.github.renhaowan.platform.gateway.credential.SourceConnectionService;
import io.github.renhaowan.platform.gateway.mapping.UserMapping;
import io.github.renhaowan.platform.gateway.mapping.UserMappingMapper;
import io.github.renhaowan.platform.gateway.registry.entity.ToolDefinition;
import io.github.renhaowan.platform.gateway.registry.entity.ToolSource;
import io.github.renhaowan.platform.gateway.registry.mapper.ToolDefinitionMapper;
import io.github.renhaowan.platform.gateway.registry.mapper.ToolSourceMapper;
import io.github.renhaowan.platform.gateway.usertoken.entity.UserToken;
import io.github.renhaowan.platform.gateway.usertoken.entity.UserTokenBindCode;
import io.github.renhaowan.platform.gateway.usertoken.entity.UserTokenOAuthState;
import io.github.renhaowan.platform.gateway.usertoken.mapper.UserTokenBindCodeMapper;
import io.github.renhaowan.platform.gateway.usertoken.mapper.UserTokenMapper;
import io.github.renhaowan.platform.gateway.usertoken.mapper.UserTokenOAuthStateMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 彻底删除已下线的管理端来源：删除来源记录及其工具、连接配置、凭证、业务映射与个人令牌。
 * <p>配置管理的来源不允许删除；来源必须先下线，避免误删仍在使用的来源。
 */
@Service
@RequiredArgsConstructor
public class SourcePurgeService {

    private final ToolSourceMapper sourceMapper;
    private final ToolDefinitionMapper toolMapper;
    private final SourceConnectionService connectionService;
    private final UserMappingMapper mappingMapper;
    private final UserTokenMapper userTokenMapper;
    private final UserTokenBindCodeMapper bindCodeMapper;
    private final UserTokenOAuthStateMapper oauthStateMapper;
    private final RbacAuditService auditService;
    private final ApplicationEventPublisher events;

    @Transactional
    public boolean purge(String sourceKey) {
        ToolSource source = sourceMapper.selectById(sourceKey);
        if (source == null) {
            return false;
        }
        if (ToolSource.ORIGIN_CONFIG.equals(source.getOrigin())) {
            throw new SourceConflictException(
                    "来源 " + sourceKey + " 由配置文件管理，请在 platform.gateway.sources 中移除");
        }
        if (!ToolSource.STATUS_RETIRED.equals(source.getStatus())) {
            throw new SourceConflictException("请先下线来源，再彻底删除");
        }

        int tools = toolMapper.delete(new QueryWrapper<ToolDefinition>().eq("source_key", sourceKey));
        int mappings = mappingMapper.delete(new QueryWrapper<UserMapping>().eq("source_key", sourceKey));
        int tokens = userTokenMapper.delete(new QueryWrapper<UserToken>().eq("source_key", sourceKey));
        bindCodeMapper.delete(new QueryWrapper<UserTokenBindCode>().eq("source_key", sourceKey));
        oauthStateMapper.delete(new QueryWrapper<UserTokenOAuthState>().eq("source_key", sourceKey));
        connectionService.purgeForSource(sourceKey);
        sourceMapper.deleteById(sourceKey);

        events.publishEvent(new ToolCatalogChangedEvent(sourceKey));
        auditService.record("source.purge", "source", sourceKey,
                "彻底删除来源 " + sourceKey + "（清理工具 " + tools + " 个、映射 " + mappings
                        + " 条、个人令牌 " + tokens + " 条）", null);
        return true;
    }
}
