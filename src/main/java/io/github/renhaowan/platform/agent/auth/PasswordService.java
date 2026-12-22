package io.github.renhaowan.platform.agent.auth;

/**
 * 本地账号密码维护：登录用户修改本人密码。
 * <p>管理员重置他人密码属于用户管理能力，见 {@link AppUserAdminService}。
 */
public interface PasswordService {

    /**
     * 修改本人密码：校验原密码后写入新的 PBKDF2 摘要，并记录审计。
     * 原密码错误/新密码不符合规则（长度 8-128、不能与原密码相同）抛 IllegalArgumentException。
     */
    void changeOwnPassword(long userId, String oldPassword, String newPassword);
}
