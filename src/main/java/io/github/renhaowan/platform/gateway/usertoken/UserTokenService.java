package io.github.renhaowan.platform.gateway.usertoken;

import io.github.renhaowan.platform.common.PageQuery;
import io.github.renhaowan.platform.common.PageResult;
import io.github.renhaowan.platform.gateway.usertoken.entity.UserToken;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 每用户令牌：飞书一次性绑定链接、绑定校验与加密存储、调用时解析有效令牌、
 * 401 后标记失效、管理员查看与撤销。令牌原文与密文均不出现在任何管理/绑定查询结果中。
 */
public interface UserTokenService {

    String STATUS_ACTIVE = UserToken.STATUS_ACTIVE;
    String STATUS_INVALID = UserToken.STATUS_INVALID;

    /** 为指定来源与平台用户生成一次性绑定链接（含随机码）；sourceKey 为空时按规则自动选择来源。 */
    String issueBindLink(String sourceKey, Long userId);

    /** 检查绑定码是否可用并返回页面展示信息；无效/过期/已使用抛 IllegalArgumentException。 */
    BindCodeView inspectBindCode(String code);

    /** 提交个人令牌：校验通过后加密保存、标记绑定码已使用；校验失败不消耗绑定码。 */
    BindResult bind(String code, String token);

    /**
     * 以绑定码发起 OAuth2 授权码流程：校验绑定码与来源 OAuth 配置，生成一次性 state 并返回
     * 业务系统授权地址（浏览器跳转）。绑定码此时不消耗，授权成功回调后才标记已使用。
     */
    String startOAuth(String bindCode);

    /**
     * OAuth 回调：校验并消费 state、用授权码换取令牌、向业务系统校验令牌并读取用户名、
     * 加密保存并标记绑定码已使用。所有失败以安全的 IllegalArgumentException/
     * UserTokenVerificationException 抛出，消息不含内部地址、凭证或令牌。
     */
    BindResult completeOAuth(String state, String code, String error);

    /** 调用前解析当前用户的令牌：ACTIVE 返回令牌；缺失与失效分开返回，绝不回退连接凭证。 */
    Resolution resolveForInvocation(String sourceKey, Long userId);

    /** 查询当前用户在某来源的个人令牌状态；不返回令牌或密文，供状态展示与诊断使用。 */
    TokenStatus tokenStatus(String sourceKey, Long userId);

    enum TokenStatus {
        MISSING, ACTIVE, INVALID
    }

    /**
     * 业务系统返回 401 时标记该用户令牌失效并清空密文。
     * 若期间用户已重新绑定（当前密文解出的令牌与本次失败的令牌不同）则不改动新令牌。
     */
    void markInvalid(String sourceKey, Long userId, String failedToken, String reason);

    /**
     * 管理端分页查看绑定（不返回令牌/密文）：可按来源或用户过滤；
     * keyword 匹配业务系统、平台用户名、平台用户 ID 或后台用户名，status 为 ACTIVE/INVALID。
     */
    PageResult<BindingView> page(String sourceKey, Long userId, PageQuery page, String keyword, String status);

    /** 管理员撤销：置为失效并清空密文。 */
    boolean revoke(String sourceKey, Long userId);

    /** 当前启用且身份模式为 per-user-token 的来源标识，供飞书绑定指令列可选系统。 */
    List<String> listBindableSources();

    record BindCodeView(String sourceKey, String platformUsername,
                        String backendUsername, String status, LocalDateTime expiresAt,
                        boolean oauthAvailable, String oauthError) {
    }

    record BindResult(String sourceKey, String backendUsername, String status, LocalDateTime boundAt) {
    }

    record Resolution(Status status, String token, String backendUsername, String reason) {
        public enum Status {
            ACTIVE, MISSING, INVALID
        }

        public static Resolution active(String token, String backendUsername) {
            return new Resolution(Status.ACTIVE, token, backendUsername, null);
        }

        public static Resolution missing() {
            return new Resolution(Status.MISSING, null, null, null);
        }

        public static Resolution invalid(String reason) {
            return new Resolution(Status.INVALID, null, null, reason);
        }
    }

    record BindingView(Long id, String sourceKey, Long userId, String platformUsername,
                       String backendUsername, String status, String statusReason,
                       LocalDateTime verifiedAt, LocalDateTime createdAt, LocalDateTime updatedAt) {
    }
}
