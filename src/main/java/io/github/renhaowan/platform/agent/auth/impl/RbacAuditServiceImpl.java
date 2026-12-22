package io.github.renhaowan.platform.agent.auth.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import io.github.renhaowan.platform.agent.auth.RbacAuditService;
import io.github.renhaowan.platform.agent.auth.UserContext;
import io.github.renhaowan.platform.agent.auth.UserPrincipal;
import io.github.renhaowan.platform.agent.auth.entity.RbacAuditLog;
import io.github.renhaowan.platform.agent.auth.mapper.RbacAuditLogMapper;
import io.github.renhaowan.platform.common.PageQuery;
import io.github.renhaowan.platform.common.PageResult;
import java.time.LocalDateTime;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class RbacAuditServiceImpl implements RbacAuditService {

    /** 无请求上下文（启动种子、后台任务）时使用的系统操作者标识。 */
    public static final long SYSTEM_ACTOR_UID = 0L;
    public static final String SYSTEM_ACTOR_USERNAME = "system";

    private final RbacAuditLogMapper auditLogMapper;

    @Override
    public void record(String action, String targetType, String targetId, String summary, String detail) {
        UserPrincipal actor = UserContext.get();
        RbacAuditLog row = new RbacAuditLog();
        if (actor == null) {
            row.setActorUid(SYSTEM_ACTOR_UID);
            row.setActorUsername(SYSTEM_ACTOR_USERNAME);
        } else {
            row.setActorUid(actor.uid());
            row.setActorUsername(actor.username());
        }
        row.setAction(action);
        row.setTargetType(targetType);
        row.setTargetId(targetId);
        row.setSummary(summary);
        row.setDetail(detail);
        row.setCreatedAt(LocalDateTime.now());
        auditLogMapper.insert(row);
    }

    @Override
    public PageResult<AuditView> page(PageQuery page) {
        Long total = auditLogMapper.selectCount(null);
        if (total == null || total == 0) {
            return PageResult.of(List.of(), 0, page);
        }
        List<RbacAuditLog> rows = auditLogMapper.selectList(new QueryWrapper<RbacAuditLog>()
                .orderByDesc("created_at").orderByDesc("id").last(page.limitClause()));
        List<AuditView> items = rows.stream()
                .map(row -> new AuditView(row.getId(), row.getActorUid(), row.getActorUsername(),
                        row.getAction(), row.getTargetType(), row.getTargetId(), row.getSummary(),
                        row.getDetail(), row.getCreatedAt()))
                .toList();
        return PageResult.of(items, total, page);
    }
}
