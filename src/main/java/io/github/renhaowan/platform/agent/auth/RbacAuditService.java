package io.github.renhaowan.platform.agent.auth;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.renhaowan.platform.common.PageQuery;
import io.github.renhaowan.platform.common.PageResult;
import java.time.LocalDateTime;
import java.util.Map;

/** RBAC 审计：记录角色/权限/用户角色变更，操作人取自请求上下文；无请求上下文（如启动种子）记为 system 操作者。 */
public interface RbacAuditService {

    ObjectMapper MAPPER = new ObjectMapper();

    void record(String action, String targetType, String targetId, String summary, String detail);

    PageResult<AuditView> page(PageQuery page);

    static String diff(Object before, Object after) {
        try {
            return MAPPER.writeValueAsString(Map.of("before", before, "after", after));
        } catch (JsonProcessingException e) {
            return null;
        }
    }

    record AuditView(Long id, Long actorUid, String actorUsername, String action,
                     String targetType, String targetId, String summary, String detail,
                     LocalDateTime createdAt) {
    }
}
