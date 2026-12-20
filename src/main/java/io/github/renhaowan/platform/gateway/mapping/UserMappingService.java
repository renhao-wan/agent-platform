package io.github.renhaowan.platform.gateway.mapping;

import io.github.renhaowan.platform.common.PageQuery;
import io.github.renhaowan.platform.common.PageResult;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 出站映射管理：平台用户 → 业务系统用户号。转发时按工具所属来源查对应映射。
 * <p>
 * 查不到映射时调用方必须 fail-closed（不转发），不能退回平台 uid——那是演示期的"同 id"假设。
 */
public interface UserMappingService {

    /** 查某用户在某来源下的业务系统用户号；未配置返回 empty。 */
    Optional<String> findExternalUserId(String sourceKey, Long userId);

    /** 分页 + 筛选映射：可按来源过滤；keyword 匹配平台用户 ID 或业务系统用户号。 */
    PageResult<MappingView> page(String sourceKey, PageQuery page, String keyword);

    /**
     * 新增或更新映射。唯一键 (source_key, user_id) 与 (source_key, external_user_id) 均不可冲突。
     *
     * @throws IllegalArgumentException 参数非法、用户不存在或外部账号已被他人绑定
     */
    MappingView upsert(String sourceKey, Long userId, String externalUserId);

    /** 删除映射；不存在返回 false。 */
    boolean delete(String sourceKey, Long userId);

    /**
     * 批量导入 CSV，每行：{@code source_key,用户标识,external_user_id}。
     * 用户标识优先按数字解析为平台 uid，否则按用户名查找；首行表头与空行、# 注释行跳过。
     */
    ImportResult importCsv(String csv);

    record MappingView(Long id, String sourceKey, Long userId, String externalUserId, LocalDateTime updatedAt) {
    }

    record ImportResult(int imported, int skipped, List<String> errors) {
    }
}
