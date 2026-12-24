package io.github.renhaowan.platform.agent.auth;

import java.time.LocalDateTime;
import java.util.Optional;

/** 入站身份自助绑定：飞书下发一次性链接，用户在公开页登录平台账号完成绑定。 */
public interface IdentityBindService {

    /** 为外部身份生成一次性绑定链接；未配置公开根地址时返回 empty（由调用方回退旧提示）。 */
    Optional<String> issueBindLink(String provider, String externalUserId);

    /** 校验绑定码并返回页面展示信息；无效/过期/已使用抛 IllegalArgumentException。 */
    BindCodeView inspect(String code);

    /** 提交平台账号用户名与密码：校验通过后绑定并消费绑定码；错误不消耗码。 */
    BindResult bind(String code, String username, String password);

    record BindCodeView(String provider, String providerLabel, LocalDateTime expiresAt) {
    }

    record BindResult(String username) {
    }
}
