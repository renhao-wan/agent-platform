package io.github.renhaowan.platform.gateway.forward.identity;

import io.github.renhaowan.platform.agent.auth.UserPrincipal;
import io.github.renhaowan.platform.gateway.credential.entity.SourceConnection;

/**
 * 出站身份解析策略：按来源配置的身份模式解析当前用户应如何代表自己调用业务系统。
 * <p>
 * 失败以文本返回、不抛异常，由工具层包装成 isError 观察回喂模型；缺少必要身份时 fail-closed。
 */
public interface OutboundIdentityStrategy {

    OutboundIdentityMode mode();

    Resolution resolve(String sourceKey, SourceConnection connection, UserPrincipal user);

    record Resolution(OutboundIdentity identity, String error) {

        public static Resolution ok(OutboundIdentity identity) {
            return new Resolution(identity, null);
        }

        public static Resolution failure(String error) {
            return new Resolution(null, error);
        }

        public boolean success() {
            return error == null && identity != null;
        }
    }
}
