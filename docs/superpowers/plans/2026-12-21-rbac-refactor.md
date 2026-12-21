# RBAC 完整重构实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 把平台 RBAC 从"单角色 + URL 前缀硬编码鉴权"重构为"多角色 + 注解声明默认拒绝 + 权限目录 + 审计"，前后端一起切换。

**Architecture:** 新增 `@RequiresPermission` / `@Anonymous` 注解与 `AuthInterceptor`（HandlerInterceptor）取代 `JwtAuthFilter`：除 `@Anonymous` 外全部 `/api/**`、`/admin/**` 接口默认要求登录，`/admin` 接口必须声明权限注解且启动时校验。权限码集中到 `PlatformPermission` 枚举与 `PermissionCodes` 工具类；用户-角色改为 `app_user_role` 多对多，角色支持自定义 CRUD，新增 `rbac_audit_log` 记录变更。"最后一个权限管理者"保护改为按权限（`admin:rbac` 含通配）判定。

**Tech Stack:** Java 17 + Spring Boot 3 + MyBatis-Plus + PostgreSQL（后端，JUnit 5 + Mockito + MockMvc + AssertJ）；Vue 3 + Vite + Element Plus（`agent-platform-admin-ui`）。

**Spec:** `docs/superpowers/specs/2026-12-21-rbac-refactor-design.md`

## Global Constraints

- 回复与注释、提交信息使用简体中文；提交信息格式 `type(scope): subject`（如 `feat(rbac): ...`），不加任何 Claude/Co-Authored-By 元信息。
- 平台不编码业务语义：不得按业务关键词判断权限；权限码只做格式校验、存储与匹配。
- JWT 只带 `uid` 与 `cid`，角色与权限每请求回库加载；不得把角色/权限写进 JWT。
- 工具执行点闸门 2（`ToolAccessService.invoke`）的行为与文案 `权限不足：需要 X 权限` 不变。
- 开发阶段不做兼容层：`app_user.role` 直接删列，用户接口请求体 `role` 直接改为 `roles` 数组，不保留旧字段。
- 角色编码沿用现有种子 `ADMIN` / `STAFF`（`AppUser.ROLE_ADMIN` / `ROLE_STAFF` 常量保留供种子使用；其它平台逻辑不得按角色名判断权限）。
- 鉴权 401/403 响应体沿用 `{"code":401|403,"message":"...","data":null}` 的 JSON 形状。
- 测试不依赖真实数据库/中间件；`@SpringBootTest` 用 `spring.sql.init.mode=never` 与 `platform.rbac.seed-on-startup=false`。
- 后端命令在 `D:\projects\agent-platform-workspace\agent-platform` 执行（`mvn test -Dtest=X` 等）；前端命令在 `D:\projects\agent-platform-workspace\agent-platform-admin-ui` 执行（`npm run build`）。
- 每个 Task 结束时编译通过、对应测试通过，并单独提交。

## File Structure

| 文件 | 动作 | 职责 |
|---|---|---|
| `agent-platform/src/main/java/.../agent/auth/PermissionCodes.java` | 新建 | 权限码格式校验与通配匹配的唯一实现 |
| `.../agent/auth/PlatformPermission.java` | 新建 | 10 个平台管理权限枚举（code/label/description） |
| `.../agent/auth/entity/AppUserRole.java` | 新建 | `app_user_role` 实体 |
| `.../agent/auth/entity/RbacAuditLog.java` | 新建 | `rbac_audit_log` 实体 |
| `.../agent/auth/mapper/AppUserRoleMapper.java` | 新建 | `app_user_role` Mapper |
| `.../agent/auth/mapper/RbacAuditLogMapper.java` | 新建 | `rbac_audit_log` Mapper |
| `.../agent/auth/RequiresPermission.java` | 新建 | 接口权限声明注解（OR 语义） |
| `.../agent/auth/Anonymous.java` | 新建 | 匿名接口注解 |
| `.../agent/auth/AuthInterceptor.java` | 新建 | 认证 + 授权拦截器（取代 JwtAuthFilter） |
| `.../agent/auth/AdminPermissionGuard.java` | 新建 | 启动校验：`/admin` 接口必须标注且权限码已登记 |
| `.../agent/auth/JwtAuthFilter.java` | 删除 | 被 AuthInterceptor 取代 |
| `.../agent/auth/RbacAuditService.java` + `impl/RbacAuditServiceImpl.java` | 新建 | 审计写入（取 UserContext 操作人）+ 分页查询 |
| `.../agent/auth/RbacGuard.java` | 新建 | "至少保留一个启用且拥有 admin:rbac 权限的用户"校验 |
| `.../agent/auth/MeController.java` | 新建 | `GET /api/v1/me` 当前用户角色与权限 |
| `.../agent/auth/WebConfig.java` | 修改 | 注册 AuthInterceptor 到 `/api/**`、`/admin/**` |
| `.../agent/auth/UserPrincipal.java` | 修改 | 多角色 + username + 通配匹配 |
| `.../agent/auth/entity/AppUser.java` | 修改 | 删除 `role` 字段，保留角色码常量 |
| `.../agent/auth/entity/AppRole.java` | 修改 | 注释更新（支持自定义角色） |
| `.../agent/auth/RbacService.java` + `impl/RbacServiceImpl.java` | 修改 | 多角色加载、角色 CRUD、权限目录 |
| `.../agent/auth/AuthService.java` + `impl/AuthServiceImpl.java` | 修改 | 登录/交换结果改为 `roles` 集合 |
| `.../agent/auth/RbacSeeder.java` | 修改 | 种子用户的初始角色绑定（仅当用户无任何角色时） |
| `.../agent/auth/AppUserAdminService.java` + `impl/AppUserAdminServiceImpl.java` | 修改 | 用户多角色、RbacGuard、审计 |
| `.../agent/auth/UserAdminController.java` | 修改 | `roles` 请求体、`PUT /{id}/roles`、注解 |
| `.../agent/auth/RbacAdminController.java` | 修改 | 角色 CRUD、权限目录、审计接口、注解 |
| 其余管理端 Controller（9 个） | 修改 | 标注 `@RequiresPermission` |
| `AuthController.java`、`UserTokenBindController.java` | 修改 | 标注 `@Anonymous` |

管理端 Controller 完整清单与权限标注：

| 文件 | 类级注解 |
|---|---|
| `agent/auth/UserAdminController.java`（`/admin/users`） | `@RequiresPermission("admin:users")` |
| `agent/auth/RbacAdminController.java`（`/admin/rbac`） | `@RequiresPermission("admin:rbac")`；`GET /roles` 方法级 `@RequiresPermission({"admin:rbac","admin:users"})`；`GET /audit` 方法级 `@RequiresPermission("admin:audit")` |
| `agent/auth/ApiClientAdminController.java`（`/admin/clients`） | `@RequiresPermission("admin:clients")` |
| `agent/auth/IdentityAdminController.java`（`/admin/identities`） | `@RequiresPermission("admin:identities")` |
| `aimodel/AiModelAdminController.java`（`/admin/ai-models`） | `@RequiresPermission("admin:models")` |
| `gateway/web/ProtocolAdminController.java`（`/admin` + `/tools`） | `@RequiresPermission("admin:tools")` |
| `gateway/web/ToolSourceAdminController.java`（`/admin/sources`） | `@RequiresPermission("admin:sources")` |
| `gateway/web/UserMappingAdminController.java`（`/admin/mappings`） | `@RequiresPermission("admin:mappings")` |
| `gateway/web/UserTokenAdminController.java`（`/admin/user-tokens`） | `@RequiresPermission("admin:user-tokens")` |
| `agent/auth/AuthController.java` | 方法级：`login`、`exchange` 各标 `@Anonymous` |
| `gateway/web/UserTokenBindController.java` | 类级 `@Anonymous` |

前端（`agent-platform-admin-ui`）：`src/stores/auth.js`、`src/router.js`、`src/components/NavMenu.vue`、`src/layout/AdminLayout.vue`、`src/views/LoginView.vue`、`src/views/RbacView.vue`（重写）、`src/views/UsersView.vue`、`src/views/IdentitiesView.vue`。

---

### Task 1: 权限码校验与通配匹配（PermissionCodes）

**Files:**
- Create: `agent-platform/src/main/java/io/github/renhaowan/platform/agent/auth/PermissionCodes.java`
- Test: `agent-platform/src/test/java/io/github/renhaowan/platform/agent/auth/PermissionCodesTest.java`

**Interfaces:**
- Produces: `PermissionCodes.isValidPermission(String) : boolean`、`PermissionCodes.isValidRequiredPermission(String) : boolean`、`PermissionCodes.matches(String granted, String required) : boolean`、`PermissionCodes.matchesAny(Set<String> granted, String required) : boolean`、常量 `PermissionCodes.WILDCARD = "*"`。

- [ ] **Step 1: 写失败测试**

```java
package io.github.renhaowan.platform.agent.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;
import org.junit.jupiter.api.Test;

class PermissionCodesTest {

    @Test
    void validPermissionsAllowWildcardExactAndPrefixWildcard() {
        assertThat(PermissionCodes.isValidPermission("*")).isTrue();
        assertThat(PermissionCodes.isValidPermission("admin:users")).isTrue();
        assertThat(PermissionCodes.isValidPermission("a:b:c")).isTrue();
        assertThat(PermissionCodes.isValidPermission("booking:*")).isTrue();
        assertThat(PermissionCodes.isValidPermission("booking_cancel:v2")).isTrue();
    }

    @Test
    void invalidPermissionsAreRejected() {
        assertThat(PermissionCodes.isValidPermission(null)).isFalse();
        assertThat(PermissionCodes.isValidPermission("")).isFalse();
        assertThat(PermissionCodes.isValidPermission("admin")).isFalse();
        assertThat(PermissionCodes.isValidPermission("admin:")).isFalse();
        assertThat(PermissionCodes.isValidPermission("Admin:Users")).isFalse();
        assertThat(PermissionCodes.isValidPermission("a:*:b")).isFalse();
        assertThat(PermissionCodes.isValidPermission("a:b*")).isFalse();
    }

    @Test
    void requiredPermissionRejectsWildcards() {
        assertThat(PermissionCodes.isValidRequiredPermission("booking:cancel")).isTrue();
        assertThat(PermissionCodes.isValidRequiredPermission("*")).isFalse();
        assertThat(PermissionCodes.isValidRequiredPermission("booking:*")).isFalse();
    }

    @Test
    void matchesSupportsExactWildcardAndPrefixWildcard() {
        assertThat(PermissionCodes.matches("*", "booking:cancel")).isTrue();
        assertThat(PermissionCodes.matches("booking:cancel", "booking:cancel")).isTrue();
        assertThat(PermissionCodes.matches("booking:*", "booking:cancel")).isTrue();
        assertThat(PermissionCodes.matches("booking:*", "booking:a:b")).isTrue();
        assertThat(PermissionCodes.matches("admin:*", "admin:rbac")).isTrue();
        assertThat(PermissionCodes.matches("booking:*", "booking")).isFalse();
        assertThat(PermissionCodes.matches("booking:*", "expense:approve")).isFalse();
        assertThat(PermissionCodes.matches("booking:cancel", "booking:*")).isFalse();
        assertThat(PermissionCodes.matches(null, "booking:cancel")).isFalse();
    }

    @Test
    void matchesAnyChecksEveryGrantedCode() {
        assertThat(PermissionCodes.matchesAny(Set.of("expense:approve", "booking:*"), "booking:cancel")).isTrue();
        assertThat(PermissionCodes.matchesAny(Set.of("expense:approve"), "booking:cancel")).isFalse();
        assertThat(PermissionCodes.matchesAny(Set.of(), "booking:cancel")).isFalse();
    }
}
```

- [ ] **Step 2: 跑测试确认失败**

Run: `mvn test -Dtest=PermissionCodesTest`
Expected: 编译失败，`PermissionCodes` 不存在。

- [ ] **Step 3: 写实现**

```java
package io.github.renhaowan.platform.agent.auth;

import java.util.Set;
import java.util.regex.Pattern;

/**
 * 权限码格式与通配匹配的唯一实现。
 * <p>合法形式：{@code *}（全部）、{@code a:b} / {@code a:b:c}（具体码）、{@code a:*}（前缀通配）。
 * 工具治理配置的必需权限必须是具体权限码，不接受通配。
 */
public final class PermissionCodes {

    public static final String WILDCARD = "*";
    private static final Pattern CODE = Pattern.compile(
            "(\\*)|([a-z0-9][a-z0-9_-]*(:[a-z0-9][a-z0-9_-]*)+)|([a-z0-9][a-z0-9_-]*:\\*)");

    private PermissionCodes() {
    }

    public static boolean isValidPermission(String code) {
        return code != null && CODE.matcher(code).matches();
    }

    public static boolean isValidRequiredPermission(String code) {
        return code != null && CODE.matcher(code).matches()
                && !WILDCARD.equals(code) && !code.endsWith(":*");
    }

    public static boolean matches(String granted, String required) {
        if (granted == null || required == null || granted.isBlank() || required.isBlank()) {
            return false;
        }
        if (WILDCARD.equals(granted) || granted.equals(required)) {
            return true;
        }
        if (granted.endsWith(":*")) {
            return required.startsWith(granted.substring(0, granted.length() - 1));
        }
        return false;
    }

    public static boolean matchesAny(Set<String> granted, String required) {
        if (granted == null || required == null) {
            return false;
        }
        for (String code : granted) {
            if (matches(code, required)) {
                return true;
            }
        }
        return false;
    }
}
```

- [ ] **Step 4: 跑测试确认通过**

Run: `mvn test -Dtest=PermissionCodesTest`
Expected: BUILD SUCCESS，5 个测试通过。

- [ ] **Step 5: 提交**

```bash
git add src/main/java/io/github/renhaowan/platform/agent/auth/PermissionCodes.java src/test/java/io/github/renhaowan/platform/agent/auth/PermissionCodesTest.java
git commit -m "feat(rbac): 新增权限码格式校验与前缀通配匹配"
```

---

### Task 2: 平台权限枚举（PlatformPermission）

**Files:**
- Create: `agent-platform/src/main/java/io/github/renhaowan/platform/agent/auth/PlatformPermission.java`
- Test: `agent-platform/src/test/java/io/github/renhaowan/platform/agent/auth/PlatformPermissionTest.java`

**Interfaces:**
- Produces: 枚举 `PlatformPermission`，每项含 `code() / label() / description()`；静态 `of(String code) : Optional<PlatformPermission>`、`codes() : Set<String>`。

- [ ] **Step 1: 写失败测试**

```java
package io.github.renhaowan.platform.agent.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

class PlatformPermissionTest {

    @Test
    void registersTenSpecificPermissionsAndNoConsoleCatchAll() {
        assertThat(PlatformPermission.codes()).containsExactlyInAnyOrder(
                "admin:users", "admin:rbac", "admin:audit", "admin:sources", "admin:tools",
                "admin:mappings", "admin:identities", "admin:user-tokens", "admin:clients", "admin:models");
        assertThat(PlatformPermission.codes()).doesNotContain("admin:console");
    }

    @Test
    void everyCodeIsValidAndHasLabelAndDescription() {
        for (PlatformPermission permission : PlatformPermission.values()) {
            assertThat(PermissionCodes.isValidRequiredPermission(permission.code())).isTrue();
            assertThat(permission.label()).isNotBlank();
            assertThat(permission.description()).isNotBlank();
        }
    }

    @Test
    void ofLookupsKnownCodeAndIgnoresUnknown() {
        assertThat(PlatformPermission.of("admin:rbac")).contains(PlatformPermission.ADMIN_RBAC);
        assertThat(PlatformPermission.of("admin:console")).isEmpty();
        assertThat(PlatformPermission.of(null)).isEmpty();
    }
}
```

- [ ] **Step 2: 跑测试确认失败**

Run: `mvn test -Dtest=PlatformPermissionTest`
Expected: 编译失败。

- [ ] **Step 3: 写实现**

```java
package io.github.renhaowan.platform.agent.auth;

import java.util.Arrays;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/** 平台管理权限集中登记（业务权限来自工具契约与工具治理配置，不在此列）。 */
public enum PlatformPermission {

    ADMIN_USERS("admin:users", "用户管理", "创建/停用用户、分配角色"),
    ADMIN_RBAC("admin:rbac", "角色与权限", "新建/编辑/删除角色、配置角色权限"),
    ADMIN_AUDIT("admin:audit", "审计日志", "查看角色与权限变更记录"),
    ADMIN_SOURCES("admin:sources", "契约来源与连接凭证", "管理业务系统来源、连接方式与凭证、触发对账"),
    ADMIN_TOOLS("admin:tools", "工具目录与治理", "启用/停用工具、覆盖权限要求与人工确认"),
    ADMIN_MAPPINGS("admin:mappings", "业务系统映射", "维护平台用户到业务系统账号的映射"),
    ADMIN_IDENTITIES("admin:identities", "入站身份绑定", "维护外部身份与平台用户的绑定"),
    ADMIN_USER_TOKENS("admin:user-tokens", "个人令牌管理", "查看个人令牌绑定状态、撤销绑定"),
    ADMIN_CLIENTS("admin:clients", "调用方管理", "管理调用方凭证、按调用方查看会话与用量"),
    ADMIN_MODELS("admin:models", "模型配置", "维护对话模型接口地址、模型名与密钥");

    private final String code;
    private final String label;
    private final String description;

    PlatformPermission(String code, String label, String description) {
        this.code = code;
        this.label = label;
        this.description = description;
    }

    public String code() {
        return code;
    }

    public String label() {
        return label;
    }

    public String description() {
        return description;
    }

    public static Optional<PlatformPermission> of(String code) {
        return Arrays.stream(values()).filter(p -> p.code.equals(code)).findFirst();
    }

    public static Set<String> codes() {
        return Arrays.stream(values()).map(PlatformPermission::code)
                .collect(Collectors.toUnmodifiableSet());
    }
}
```

- [ ] **Step 4: 跑测试确认通过**

Run: `mvn test -Dtest=PlatformPermissionTest`
Expected: BUILD SUCCESS。

- [ ] **Step 5: 提交**

```bash
git add src/main/java/io/github/renhaowan/platform/agent/auth/PlatformPermission.java src/test/java/io/github/renhaowan/platform/agent/auth/PlatformPermissionTest.java
git commit -m "feat(rbac): 集中登记平台管理权限目录"
```

---

### Task 3: 数据层切换为多角色（schema、实体、加载、登录结果）

**Files:**
- Modify: `agent-platform/src/main/resources/schema.sql`（`app_user` 去 `role` 列、新增 `app_user_role` 与 `rbac_audit_log`）
- Modify: `agent-platform/src/main/resources/data.sql`（种子用户插入不写 `role`）
- Create: `agent-platform/src/main/java/io/github/renhaowan/platform/agent/auth/entity/AppUserRole.java`
- Create: `agent-platform/src/main/java/io/github/renhaowan/platform/agent/auth/entity/RbacAuditLog.java`
- Create: `agent-platform/src/main/java/io/github/renhaowan/platform/agent/auth/mapper/AppUserRoleMapper.java`
- Create: `agent-platform/src/main/java/io/github/renhaowan/platform/agent/auth/mapper/RbacAuditLogMapper.java`
- Modify: `agent-platform/src/main/java/io/github/renhaowan/platform/agent/auth/entity/AppUser.java`
- Modify: `agent-platform/src/main/java/io/github/renhaowan/platform/agent/auth/entity/AppRole.java`
- Modify: `agent-platform/src/main/java/io/github/renhaowan/platform/agent/auth/UserPrincipal.java`
- Modify: `agent-platform/src/main/java/io/github/renhaowan/platform/agent/auth/RbacService.java`
- Modify: `agent-platform/src/main/java/io/github/renhaowan/platform/agent/auth/impl/RbacServiceImpl.java`
- Modify: `agent-platform/src/main/java/io/github/renhaowan/platform/agent/auth/AuthService.java`
- Modify: `agent-platform/src/main/java/io/github/renhaowan/platform/agent/auth/impl/AuthServiceImpl.java`
- Modify: `agent-platform/src/main/java/io/github/renhaowan/platform/agent/auth/RbacSeeder.java`
- Test: `RbacServiceImplTest.java`、`RbacSeederTest.java`、`AuthControllerTest.java`、`AuthExchangeTest.java`

**Interfaces:**
- Produces: `RbacService.rolesOfUser(long uid) : Set<String>`、`RbacService.permissionsOfRoles(Set<String> roles) : Set<String>`；`UserPrincipal(long uid, String username, Set<String> roles, Set<String> permissions, String clientId)`（保留便捷构造器 `(long uid, String role, Set<String> permissions)` 供测试）；`AuthService.LoginResult(String token, Set<String> roles, Set<String> permissions)`、`ExchangeResult(String token, Set<String> roles, Set<String> permissions, String clientId, String provider)`。
- Consumes: Task 1 的 `PermissionCodes.matchesAny`（UserPrincipal 使用）。

- [ ] **Step 1: 改 schema.sql 与 data.sql**

`app_user` 表定义改为（删除 `role` 行）：

```sql
CREATE TABLE IF NOT EXISTS app_user (
    id            BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
    username      VARCHAR(32)  NOT NULL,
    password_hash VARCHAR(100) NOT NULL,
    status        SMALLINT     NOT NULL DEFAULT 1,
    created_at    TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_app_user_username UNIQUE (username)
);
-- 旧库清理：角色归属改存 app_user_role（开发阶段不做数据迁移）
ALTER TABLE app_user DROP COLUMN IF EXISTS role;
```

在 `app_role_permission` 的索引之后追加：

```sql
-- 用户-角色多对多（取代 app_user.role 单列）
CREATE TABLE IF NOT EXISTS app_user_role (
    user_id   BIGINT      NOT NULL,
    role_code VARCHAR(32) NOT NULL,
    PRIMARY KEY (user_id, role_code)
);
CREATE INDEX IF NOT EXISTS idx_user_role_role_code ON app_user_role (role_code);

-- RBAC 审计日志：角色增删改、角色权限变更、用户角色变更、用户启停
CREATE TABLE IF NOT EXISTS rbac_audit_log (
    id             BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
    actor_uid      BIGINT       NULL,
    actor_username VARCHAR(64)  NULL,
    action         VARCHAR(64)  NOT NULL,
    target_type    VARCHAR(32)  NOT NULL,
    target_id      VARCHAR(128) NOT NULL,
    summary        VARCHAR(512) NOT NULL,
    detail         TEXT         NULL,
    created_at     TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_rbac_audit_created_at ON rbac_audit_log (created_at);
```

`data.sql` 两条 `app_user` 插入去掉 `role` 列与值：

```sql
INSERT INTO app_user (username, password_hash)
VALUES ('admin', 'pbkdf2$210000$k4qXz92OxljgfDqd9oDvhg==$jM4Skfi2GLyTL7++zGFTy3/XsHePsouva0OYMMC2gWg=')
ON CONFLICT (username) DO NOTHING;

INSERT INTO app_user (username, password_hash)
VALUES ('staff01', 'pbkdf2$210000$Jg+arMOCHtnspKocYYQx4A==$BopiPxTxn5CARrI5UcOKMAsNtXMH6SgCdl9mrfpGF6U=')
ON CONFLICT (username) DO NOTHING;
```

`data.sql` 中 `user_mapping`、`user_identity` 的 `USER` 关联查询不依赖 `role`，其余保持原样。

- [ ] **Step 2: 新建实体与 Mapper**

`entity/AppUserRole.java`：

```java
package io.github.renhaowan.platform.agent.auth.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/** 用户-角色绑定（app_user_role，复合主键 user_id + role_code）。 */
@Data
@TableName("app_user_role")
public class AppUserRole {

    @TableId(type = IdType.INPUT)
    private Long userId;

    private String roleCode;
}
```

`entity/RbacAuditLog.java`：

```java
package io.github.renhaowan.platform.agent.auth.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Data;

/** RBAC 审计日志（rbac_audit_log）。 */
@Data
@TableName("rbac_audit_log")
public class RbacAuditLog {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long actorUid;

    private String actorUsername;

    private String action;

    private String targetType;

    private String targetId;

    private String summary;

    private String detail;

    private LocalDateTime createdAt;
}
```

`mapper/AppUserRoleMapper.java`：

```java
package io.github.renhaowan.platform.agent.auth.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import io.github.renhaowan.platform.agent.auth.entity.AppUserRole;

public interface AppUserRoleMapper extends BaseMapper<AppUserRole> {
}
```

`mapper/RbacAuditLogMapper.java`：

```java
package io.github.renhaowan.platform.agent.auth.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import io.github.renhaowan.platform.agent.auth.entity.RbacAuditLog;

public interface RbacAuditLogMapper extends BaseMapper<RbacAuditLog> {
}
```

（Mapper 扫描沿用现有配置，无需额外注册。）

- [ ] **Step 3: 改 AppUser、AppRole、UserPrincipal**

`entity/AppUser.java`：删除 `role` 字段与 `@TableField` 无关内容；保留常量并更新注释：

```java
    public static final String ROLE_ADMIN = "ADMIN";
    public static final String ROLE_STAFF = "STAFF";
    public static final int STATUS_ENABLED = 1;

    @TableId(type = IdType.AUTO)
    private Long id;

    private String username;

    /** PBKDF2 摘要（pbkdf2$iter$salt$hash）；历史数据可能是 64 位 SHA-256 十六进制 */
    private String passwordHash;

    /** 1 启用 0 停用 */
    private Integer status;

    private LocalDateTime createdAt;
```

类注释改为：`平台用户（app_user）。角色归属见 app_user_role；密码存 PBKDF2 摘要，历史 SHA-256 摘要仅在登录时兼容校验并原地升级。`

`entity/AppRole.java` 类注释改为：`RBAC 角色。用户与角色多对多（app_user_role）；builtin=1 为内置角色（不可删除、编码不可改）；seeded 只用于初始化默认权限，人工编辑后重启不覆盖。`（字段不变。）

`UserPrincipal.java` 整体替换为：

```java
package io.github.renhaowan.platform.agent.auth;

import java.util.Set;

/**
 * 已认证用户的身份与授权快照（由 RBAC 表在请求时加载，不由客户端 token 权威决定）：
 * uid = app_user.id，username = 用户名，roles = 绑定的全部角色码，
 * permissions = 这些角色的权限码并集，clientId = 调用方标识（来自 JWT cid，默认 console）。
 * <p>不可变值对象——跨线程传递（HTTP 线程 → agent-loop 线程池）安全，是权限闸门与
 * 工具过滤的唯一身份凭据。权限匹配支持 {@code *} 与 {@code 前缀:*}。
 */
public record UserPrincipal(long uid, String username, Set<String> roles,
                            Set<String> permissions, String clientId) {

    public UserPrincipal {
        roles = roles == null ? Set.of() : Set.copyOf(roles);
        permissions = permissions == null ? Set.of() : Set.copyOf(permissions);
        clientId = (clientId == null || clientId.isBlank()) ? ApiClientService.CONSOLE_CLIENT_ID : clientId;
    }

    public UserPrincipal(long uid, String username, Set<String> roles, Set<String> permissions) {
        this(uid, username, roles, permissions, ApiClientService.CONSOLE_CLIENT_ID);
    }

    /** 测试与守卫场景的便捷构造：把单个角色码当作角色集合，用户名用 uid 占位。 */
    public UserPrincipal(long uid, String role, Set<String> permissions) {
        this(uid, "user-" + uid,
                role == null || role.isBlank() ? Set.of() : Set.of(role),
                permissions, ApiClientService.CONSOLE_CLIENT_ID);
    }

    public UserPrincipal withClientId(String clientId) {
        return new UserPrincipal(uid, username, roles, permissions, clientId);
    }

    public boolean hasPermission(String permission) {
        return PermissionCodes.matchesAny(permissions, permission);
    }
}
```

- [ ] **Step 4: 改 RbacService / RbacServiceImpl 为多角色加载**

`RbacService.java`：保留现有 `WILDCARD`、`ADMIN_*` 常量与 `BUILTIN_PERMISSIONS`（Task 5 才移除），新增两个方法并把注释更新为多角色：

```java
    /** 用户绑定的全部角色码。 */
    Set<String> rolesOfUser(long uid);

    /** 多个角色的权限并集。 */
    Set<String> permissionsOfRoles(Set<String> roles);
```

`impl/RbacServiceImpl.java`：构造器增加 `AppUserRoleMapper userRoleMapper`（放在 `rolePermissionMapper` 之后、`toolDefinitionMapper` 之前），实现：

```java
    @Override
    public Optional<UserPrincipal> loadPrincipal(long uid) {
        AppUser user = userMapper.selectById(uid);
        if (user == null || user.getStatus() == null || user.getStatus() != AppUser.STATUS_ENABLED) {
            return Optional.empty();
        }
        Set<String> roles = rolesOfUser(uid);
        return Optional.of(new UserPrincipal(uid, user.getUsername(), roles, permissionsOfRoles(roles)));
    }

    @Override
    public Set<String> rolesOfUser(long uid) {
        List<AppUserRole> rows = userRoleMapper.selectList(
                new QueryWrapper<AppUserRole>().eq("user_id", uid));
        Set<String> roles = new LinkedHashSet<>();
        for (AppUserRole row : rows) {
            if (row.getRoleCode() != null && !row.getRoleCode().isBlank()) {
                roles.add(row.getRoleCode());
            }
        }
        return roles;
    }

    @Override
    public Set<String> permissionsOfRoles(Set<String> roles) {
        if (roles == null || roles.isEmpty()) {
            return Set.of();
        }
        List<AppRolePermission> rows = rolePermissionMapper.selectList(
                new QueryWrapper<AppRolePermission>().in("role_code", roles));
        Set<String> permissions = new LinkedHashSet<>();
        for (AppRolePermission row : rows) {
            if (row.getPermissionCode() != null && !row.getPermissionCode().isBlank()) {
                permissions.add(row.getPermissionCode());
            }
        }
        return permissions;
    }
```

`permissionsOfRole(String role)` 委托 `permissionsOfRoles(role == null || role.isBlank() ? Set.of() : Set.of(role))`（空角色返回空集合）。`import` 新增 `AppUserRole`、`AppUserRoleMapper`。

- [ ] **Step 5: 改 AuthService / AuthServiceImpl 返回多角色**

`AuthService.java` 两个 record 改为：

```java
    record LoginResult(String token, Set<String> roles, Set<String> permissions) {
    }

    record ExchangeResult(String token, Set<String> roles, Set<String> permissions,
                          String clientId, String provider) {
    }
```

`AuthServiceImpl.login` 末尾改为：

```java
        Set<String> roles = rbacService.rolesOfUser(user.getId());
        Set<String> permissions = rbacService.permissionsOfRoles(roles);
        return new LoginResult(jwtService.issue(user.getId(), ApiClientService.CONSOLE_CLIENT_ID),
                roles, permissions);
```

`AuthServiceImpl.exchange` 返回改为：

```java
        return new ExchangeResult(token, principal.roles(), principal.permissions(),
                request.clientId(), provider.provider());
```

- [ ] **Step 6: 改 RbacSeeder 补种子角色绑定**

`RbacSeeder.java` 构造函数依赖变为 4 个：`AppRoleMapper roleMapper, RbacService rbacService, AppUserMapper userMapper, AppUserRoleMapper userRoleMapper`。`run` 中在两次 `seedRole` 后调用：

```java
        bindInitialRole("admin", AppUser.ROLE_ADMIN);
        bindInitialRole("staff01", AppUser.ROLE_STAFF);
```

新增私有方法：

```java
    /** 仅当种子用户没有任何角色时绑定初始角色，管理员撤掉后重启不复活。 */
    private void bindInitialRole(String username, String roleCode) {
        AppUser user = userMapper.selectOne(new QueryWrapper<AppUser>().eq("username", username));
        if (user == null) {
            return;
        }
        Long existing = userRoleMapper.selectCount(
                new QueryWrapper<AppUserRole>().eq("user_id", user.getId()));
        if (existing != null && existing > 0) {
            return;
        }
        AppUserRole row = new AppUserRole();
        row.setUserId(user.getId());
        row.setRoleCode(roleCode);
        userRoleMapper.insert(row);
        log.info("初始化用户 {} 的角色 {}", username, roleCode);
    }
```

import 新增 `AppUser`、`AppUserRole`、`AppUserRoleMapper`、`AppUserMapper`、`QueryWrapper`。

- [ ] **Step 7: 更新受影响测试**

`RbacServiceImplTest`：`@Mock AppUserRoleMapper userRoleMapper;` 构造改为 `new RbacServiceImpl(userMapper, roleMapper, rolePermissionMapper, userRoleMapper, toolDefinitionMapper)`；`loadPrincipal` 测试桩 `userRoleMapper.selectList(any())` 返回绑定（例如 `role("STAFF")`，用 helper `binding(7L, "STAFF")`），断言 `principal.get().roles()).containsExactly("STAFF")` 与权限；`disabledOrRemovedOrRolelessAccountsLoadNothing` 改名 `disabledOrRemovedAccountsLoadNothing`，并新增 `rolelessAccountLoadsWithEmptyRolesAndPermissions`（用户启用、`userRoleMapper.selectList(any())` 返回空 → `loadPrincipal` present、`roles()`/`permissions()` 为空）。新增 `permissionsOfRolesMergesMultipleRoles`、`rolesOfUserSkipsBlankRows`。

`RbacSeederTest`：新增 `@Mock AppUserMapper userMapper; @Mock AppUserRoleMapper userRoleMapper;`，构造改为 4 参；现有用例不需要额外 stub（Mockito 默认 `userMapper.selectOne(any())` 返回 `null`，`bindInitialRole` 直接返回）；新增用例：

```java
    @Test
    void bindsInitialRoleOnlyWhenUserHasNoRole() {
        when(roleMapper.selectById("ADMIN")).thenReturn(role("ADMIN", 1));
        when(roleMapper.selectById("STAFF")).thenReturn(role("STAFF", 1));
        AppUser admin = new AppUser();
        admin.setId(1L);
        admin.setUsername("admin");
        when(userMapper.selectOne(any())).thenReturn(admin);
        when(userRoleMapper.selectCount(any())).thenReturn(0L, 1L);

        new RbacSeeder(roleMapper, rbacService, userMapper, userRoleMapper).run(null);

        verify(userRoleMapper, org.mockito.Mockito.times(1)).insert(any(AppUserRole.class));
    }
```

`AuthExchangeTest`：`new UserPrincipal(7L, "STAFF", Set.of("booking:list"))` 保持可用（便捷构造器），断言 `result.role()` 改为 `assertThat(result.roles()).containsExactly("STAFF")`。

`AuthControllerTest`：`user(...)` helper 删除 `user.setRole(role)`（并删 `role` 参数或忽略）；两个 `when(rbacService.permissionsOfRole("ADMIN")).thenReturn(Set.of("*"))` 改为：

```java
        when(rbacService.rolesOfUser(2L)).thenReturn(Set.of("ADMIN"));
        when(rbacService.permissionsOfRoles(Set.of("ADMIN"))).thenReturn(Set.of("*"));
```

断言改为 `jsonPath("$.roles[0]").value("ADMIN")`、`jsonPath("$.permissions[0]").value("*")`，`$.role` 改为 `doesNotExist()`；`loginTokenCarriesOnlyUid` 中 `json.path("role")` 改为 `assertThat(json.path("roles").isArray()).isTrue(); assertThat(json.has("role")).isFalse();`。

`JwtAuthFilterTest` 中 `new UserPrincipal(1L, "ADMIN", Set.of("*"))` 等仍可编译（便捷构造器），`RbacService.ADMIN_*` 常量本任务保留，无需改。

- [ ] **Step 8: 跑相关测试**

Run: `mvn test -Dtest=RbacServiceImplTest,RbacSeederTest,AuthControllerTest,AuthExchangeTest`
Expected: BUILD SUCCESS。

- [ ] **Step 9: 提交**

```bash
git add src/main/resources/schema.sql src/main/resources/data.sql src/main/java src/test/java
git commit -m "feat(rbac): 用户角色改为多对多并新增审计日志表与角色绑定"
```

---

### Task 4: 注解式鉴权、默认拒绝与各接口标注

**Files:**
- Create: `agent-platform/src/main/java/io/github/renhaowan/platform/agent/auth/RequiresPermission.java`
- Create: `agent-platform/src/main/java/io/github/renhaowan/platform/agent/auth/Anonymous.java`
- Create: `agent-platform/src/main/java/io/github/renhaowan/platform/agent/auth/AuthInterceptor.java`
- Create: `agent-platform/src/main/java/io/github/renhaowan/platform/agent/auth/AdminPermissionGuard.java`
- Modify: `agent-platform/src/main/java/io/github/renhaowan/platform/agent/auth/WebConfig.java`
- Delete: `agent-platform/src/main/java/io/github/renhaowan/platform/agent/auth/JwtAuthFilter.java`、`agent-platform/src/test/java/io/github/renhaowan/platform/agent/auth/JwtAuthFilterTest.java`
- Modify: 10 个管理端 Controller + `AuthController` + `UserTokenBindController`（标注）
- Modify: `UserContext.java`、`AuthController.java`、`ToolSourceAdminController.java`、`AiModelAdminController.java` 中提及 `JwtAuthFilter` 的注释
- Test: `AuthInterceptorTest.java`、`AdminPermissionGuardTest.java`（新建）

**Interfaces:**
- Produces: `@RequiresPermission(String[] value)`（方法优先于类；OR 语义）、`@Anonymous`、`AuthInterceptor(JwtService, RbacService)`（实现 `HandlerInterceptor`）、`AdminPermissionGuard(RequestMappingHandlerMapping)`（实现 `ApplicationRunner`）。
- Consumes: Task 2 的 `PlatformPermission.of`、Task 3 的 `RbacService.loadPrincipal`。

- [ ] **Step 1: 新建注解**

`RequiresPermission.java`：

```java
package io.github.renhaowan.platform.agent.auth;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** 接口所需权限码（满足任意一个即通过）。方法上的声明优先于类上的声明。 */
@Target({ElementType.TYPE, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface RequiresPermission {
    String[] value();
}
```

`Anonymous.java`：

```java
package io.github.renhaowan.platform.agent.auth;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** 匿名接口：跳过认证与授权。仅用于登录、身份交换、绑定页与 OAuth 回调等确需匿名的入口。 */
@Target({ElementType.TYPE, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface Anonymous {
}
```

- [ ] **Step 2: 新建 AuthInterceptor**

```java
package io.github.renhaowan.platform.agent.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.jsonwebtoken.JwtException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.lang.annotation.Annotation;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * 统一的认证与授权拦截器（注册在 /api/** 与 /admin/**）。
 * <p>默认拒绝：未标 {@link Anonymous} 的接口一律要求有效 Bearer JWT 并回库加载身份与权限；
 * 带 {@link RequiresPermission} 的接口校验权限码（满足任意一个即可，通配匹配）；路径以 /admin
 * 开头但未声明权限的接口直接 403（启动时另有 {@link AdminPermissionGuard} 拦截）。
 */
@RequiredArgsConstructor
public class AuthInterceptor implements HandlerInterceptor {

    public static final String HEADER_AUTHORIZATION = "Authorization";
    public static final String BEARER_PREFIX = "Bearer ";

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final JwtService jwtService;
    private final RbacService rbacService;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws Exception {
        if (!(handler instanceof HandlerMethod handlerMethod)) {
            return true;
        }
        if (findAnnotation(handlerMethod, Anonymous.class) != null) {
            return true;
        }

        String header = request.getHeader(HEADER_AUTHORIZATION);
        if (header == null || !header.startsWith(BEARER_PREFIX)) {
            unauthorized(response, "missing bearer token");
            return false;
        }
        UserPrincipal principal;
        try {
            JwtService.TokenClaims claims = jwtService.parse(header.substring(BEARER_PREFIX.length()).trim());
            principal = rbacService.loadPrincipal(claims.uid())
                    .map(loaded -> loaded.withClientId(claims.clientId()))
                    .orElse(null);
        } catch (JwtException | IllegalArgumentException e) {
            unauthorized(response, "invalid or expired token");
            return false;
        }
        if (principal == null) {
            unauthorized(response, "account disabled or removed");
            return false;
        }

        RequiresPermission required = findAnnotation(handlerMethod, RequiresPermission.class);
        if (required != null) {
            boolean allowed = Arrays.stream(required.value()).anyMatch(principal::hasPermission);
            if (!allowed) {
                forbidden(response, "权限不足：需要 " + String.join(" 或 ", required.value()) + " 权限");
                return false;
            }
        } else if (request.getRequestURI().startsWith("/admin")) {
            forbidden(response, "接口未声明权限要求");
            return false;
        }

        UserContext.set(principal);
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response,
                                Object handler, Exception ex) {
        UserContext.clear();
    }

    private static <A extends Annotation> A findAnnotation(HandlerMethod handlerMethod, Class<A> type) {
        A onMethod = AnnotatedElementUtils.findMergedAnnotation(handlerMethod.getMethod(), type);
        return onMethod != null ? onMethod : AnnotatedElementUtils.findMergedAnnotation(handlerMethod.getBeanType(), type);
    }

    private void unauthorized(HttpServletResponse response, String message) throws IOException {
        writeError(response, HttpServletResponse.SC_UNAUTHORIZED, message);
    }

    private void forbidden(HttpServletResponse response, String message) throws IOException {
        writeError(response, HttpServletResponse.SC_FORBIDDEN, message);
    }

    private void writeError(HttpServletResponse response, int status, String message) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json;charset=UTF-8");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", status);
        body.put("message", message);
        body.put("data", null);
        response.getWriter().write(MAPPER.writeValueAsString(body));
    }
}
```

- [ ] **Step 3: 新建 AdminPermissionGuard**

```java
package io.github.renhaowan.platform.agent.auth;

import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * 启动校验：所有 /admin 下的接口必须标注 {@link RequiresPermission}，且声明的权限码已在
 * {@link PlatformPermission} 登记。漏标或拼错直接阻止启动，而不是等线上请求才发现放行/拒绝不对。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
@RequiredArgsConstructor
public class AdminPermissionGuard implements ApplicationRunner {

    private final RequestMappingHandlerMapping handlerMapping;

    @Override
    public void run(ApplicationArguments args) {
        for (Map.Entry<RequestMappingInfo, HandlerMethod> entry : handlerMapping.getHandlerMethods().entrySet()) {
            if (patternsOf(entry.getKey()).stream().noneMatch(path -> path.startsWith("/admin"))) {
                continue;
            }
            HandlerMethod handlerMethod = entry.getValue();
            RequiresPermission required = onMethodOrType(handlerMethod);
            if (required == null || required.value().length == 0) {
                throw new IllegalStateException("管理端接口必须标注 @RequiresPermission：" + handlerMethod);
            }
            for (String code : required.value()) {
                if (PlatformPermission.of(code).isEmpty()) {
                    throw new IllegalStateException(
                            "管理端接口声明了未登记的权限码 " + code + "：" + handlerMethod);
                }
            }
        }
    }

    private static RequiresPermission onMethodOrType(HandlerMethod handlerMethod) {
        RequiresPermission onMethod = AnnotatedElementUtils.findMergedAnnotation(
                handlerMethod.getMethod(), RequiresPermission.class);
        return onMethod != null ? onMethod
                : AnnotatedElementUtils.findMergedAnnotation(handlerMethod.getBeanType(), RequiresPermission.class);
    }

    private static Set<String> patternsOf(RequestMappingInfo info) {
        if (info.getPathPatternsCondition() != null) {
            return info.getPathPatternsCondition().getPatternValues();
        }
        if (info.getPatternsCondition() != null) {
            return info.getPatternsCondition().getPatterns();
        }
        return Set.of();
    }
}
```

- [ ] **Step 4: 改 WebConfig，删除 JwtAuthFilter**

`WebConfig.java` 整文件替换为：

```java
package io.github.renhaowan.platform.agent.auth;

import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 拦截器装配：{@link AuthInterceptor} 覆盖 /api/** 与 /admin/**，
 * 未标 {@link Anonymous} 的接口默认要求登录；/admin 接口按 {@link RequiresPermission} 校验权限。
 */
@Configuration
@RequiredArgsConstructor
public class WebConfig implements WebMvcConfigurer {

    private final JwtService jwtService;
    private final RbacService rbacService;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new AuthInterceptor(jwtService, rbacService))
                .addPathPatterns("/api/**", "/admin/**");
    }
}
```

删除文件：`src/main/java/io/github/renhaowan/platform/agent/auth/JwtAuthFilter.java` 与 `src/test/java/io/github/renhaowan/platform/agent/auth/JwtAuthFilterTest.java`。

`UserContext.java` 类注释中 `JwtAuthFilter 写入` 改为 `AuthInterceptor 写入`。

- [ ] **Step 5: 给全部接口加注解**

各管理端 Controller：在类上（`@RestController` 附近）加 `@RequiresPermission("...")`，权限见上方 File Structure 表格。具体：

- `UserAdminController`：`@RequiresPermission("admin:users")`
- `RbacAdminController`：类级 `@RequiresPermission("admin:rbac")`；`roles()` 方法加 `@RequiresPermission({"admin:rbac", "admin:users"})`
- `ApiClientAdminController`：`@RequiresPermission("admin:clients")`
- `IdentityAdminController`：`@RequiresPermission("admin:identities")`
- `AiModelAdminController`：`@RequiresPermission("admin:models")`
- `ProtocolAdminController`：`@RequiresPermission("admin:tools")`
- `ToolSourceAdminController`：`@RequiresPermission("admin:sources")`
- `UserMappingAdminController`：`@RequiresPermission("admin:mappings")`
- `UserTokenAdminController`：`@RequiresPermission("admin:user-tokens")`
- `AuthController`：`login`、`exchange` 方法上各加 `@Anonymous`；类注释中「（见 {@link JwtAuthFilter#requiresAuth}）」改为「（未标 {@link Anonymous} 的接口一律要求 Bearer JWT）」。
- `UserTokenBindController`：类上 `@Anonymous`。

更新 `ToolSourceAdminController`、`AiModelAdminController` 注释里「由 JwtAuthFilter 按 URI 映射权限码校验」为「由 {@link AuthInterceptor} 按 {@link RequiresPermission} 校验」。

- [ ] **Step 6: 写 AuthInterceptorTest 与 AdminPermissionGuardTest**

`AuthInterceptorTest.java`：

```java
package io.github.renhaowan.platform.agent.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.method.HandlerMethod;

@ExtendWith(MockitoExtension.class)
class AuthInterceptorTest {

    private static final String SECRET = "unit-test-secret-0123456789abcdef0123456789abcdef";

    @Mock
    private RbacService rbacService;

    private final JwtService jwtService = new JwtService(SECRET);
    private final AuthInterceptor interceptor = new AuthInterceptor(jwtService, rbacService);

    @AfterEach
    void clearContext() {
        UserContext.clear();
    }

    static class SampleHandler {
        @Anonymous
        void anonymous() {
        }

        @RequiresPermission("admin:users")
        void users() {
        }

        @RequiresPermission({"admin:rbac", "admin:users"})
        void either() {
        }

        void plain() {
        }
    }

    @RequiresPermission("admin:rbac")
    static class AnnotatedTypeHandler {
        void inherited() {
        }

        @RequiresPermission("admin:audit")
        void overridden() {
        }
    }

    private static HandlerMethod handler(Object bean, String methodName) throws NoSuchMethodException {
        for (java.lang.reflect.Method method : bean.getClass().getDeclaredMethods()) {
            if (method.getName().equals(methodName)) {
                return new HandlerMethod(bean, method);
            }
        }
        throw new NoSuchMethodException(methodName);
    }

    private MockHttpServletRequest request(String uri, String token) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", uri);
        if (token != null) {
            request.addHeader(AuthInterceptor.HEADER_AUTHORIZATION, AuthInterceptor.BEARER_PREFIX + token);
        }
        return request;
    }

    @Test
    void anonymousHandlerSkipsTokenAndRbacLookup() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();

        boolean allowed = interceptor.preHandle(request("/api/v1/auth/login", null), response,
                handler(new SampleHandler(), "anonymous"));

        assertThat(allowed).isTrue();
        verify(rbacService, never()).loadPrincipal(anyLong());
    }

    @Test
    void missingOrInvalidOrDisabledTokenYields401() throws Exception {
        MockHttpServletResponse missing = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(request("/api/v1/chat", null), missing,
                handler(new SampleHandler(), "plain"))).isFalse();
        assertThat(missing.getStatus()).isEqualTo(401);

        MockHttpServletResponse invalid = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(request("/api/v1/chat", "not-a-jwt"), invalid,
                handler(new SampleHandler(), "plain"))).isFalse();
        assertThat(invalid.getStatus()).isEqualTo(401);

        when(rbacService.loadPrincipal(7L)).thenReturn(Optional.empty());
        MockHttpServletResponse disabled = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(request("/api/v1/chat", jwtService.issue(7L, "console")), disabled,
                handler(new SampleHandler(), "plain"))).isFalse();
        assertThat(disabled.getStatus()).isEqualTo(401);
        assertThat(disabled.getContentAsString()).contains("account disabled");
    }

    @Test
    void plainApiHandlerOnlyRequiresLoginAndSetsContext() throws Exception {
        when(rbacService.loadPrincipal(7L)).thenReturn(Optional.of(
                new UserPrincipal(7L, "zhang", Set.of("STAFF"), Set.of())));
        MockHttpServletResponse response = new MockHttpServletResponse();

        boolean allowed = interceptor.preHandle(request("/api/v1/me", jwtService.issue(7L, "feishu")), response,
                handler(new SampleHandler(), "plain"));

        assertThat(allowed).isTrue();
        assertThat(UserContext.get().username()).isEqualTo("zhang");
        assertThat(UserContext.get().clientId()).isEqualTo("feishu");
        interceptor.afterCompletion(request("/api/v1/me", null), response,
                handler(new SampleHandler(), "plain"), null);
        assertThat(UserContext.get()).isNull();
    }

    @Test
    void missingPermissionYields403WithCodeText() throws Exception {
        when(rbacService.loadPrincipal(7L)).thenReturn(Optional.of(
                new UserPrincipal(7L, "zhang", Set.of("STAFF"), Set.of("booking:list"))));
        MockHttpServletResponse response = new MockHttpServletResponse();

        boolean allowed = interceptor.preHandle(request("/admin/users", jwtService.issue(7L, "console")), response,
                handler(new SampleHandler(), "users"));

        assertThat(allowed).isFalse();
        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(response.getContentAsString()).contains("权限不足：需要 admin:users 权限");
    }

    @Test
    void wildcardExactAndPrefixGrantPass() throws Exception {
        for (String granted : Set.of("*", "admin:users", "admin:*")) {
            UserContext.clear();
            when(rbacService.loadPrincipal(7L)).thenReturn(Optional.of(
                    new UserPrincipal(7L, "zhang", Set.of("ADMIN"), Set.of(granted))));
            MockHttpServletResponse response = new MockHttpServletResponse();

            boolean allowed = interceptor.preHandle(request("/admin/users", jwtService.issue(7L, "console")),
                    response, handler(new SampleHandler(), "users"));

            assertThat(allowed).as("granted=%s", granted).isTrue();
        }
    }

    @Test
    void methodAnnotationOverridesClassAndIsOrSemantics() throws Exception {
        when(rbacService.loadPrincipal(7L)).thenReturn(Optional.of(
                new UserPrincipal(7L, "a", Set.of("STAFF"), Set.of("admin:users"))));
        MockHttpServletResponse response = new MockHttpServletResponse();

        boolean allowed = interceptor.preHandle(request("/admin/rbac/roles", jwtService.issue(7L, "console")),
                response, handler(new SampleHandler(), "either"));

        assertThat(allowed).as("admin:users 满足 OR 之一").isTrue();
    }

    @Test
    void classLevelAnnotationIsInheritedAndMethodOverridesIt() throws Exception {
        when(rbacService.loadPrincipal(7L)).thenReturn(Optional.of(
                new UserPrincipal(7L, "a", Set.of("ADMIN"), Set.of("admin:audit"))));
        MockHttpServletResponse inherited = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(request("/admin/x", jwtService.issue(7L, "console")), inherited,
                handler(new AnnotatedTypeHandler(), "inherited"))).isFalse();
        assertThat(inherited.getStatus()).isEqualTo(403);

        MockHttpServletResponse overridden = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(request("/admin/x", jwtService.issue(7L, "console")), overridden,
                handler(new AnnotatedTypeHandler(), "overridden"))).isTrue();
    }

    @Test
    void adminHandlerWithoutPermissionAnnotationIsRejected() throws Exception {
        when(rbacService.loadPrincipal(7L)).thenReturn(Optional.of(
                new UserPrincipal(7L, "a", Set.of("ADMIN"), Set.of("*"))));
        MockHttpServletResponse response = new MockHttpServletResponse();

        boolean allowed = interceptor.preHandle(request("/admin/undeclared", jwtService.issue(7L, "console")),
                response, handler(new SampleHandler(), "plain"));

        assertThat(allowed).isFalse();
        assertThat(response.getStatus()).isEqualTo(403);
    }

    @Test
    void nonHandlerMethodPassesThrough() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(request("/api/v1/chat", null), response, new Object())).isTrue();
    }
}
```

`AdminPermissionGuardTest.java`：

```java
package io.github.renhaowan.platform.agent.auth;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

class AdminPermissionGuardTest {

    static class GuardedHandler {
        @RequiresPermission("admin:users")
        void users() {
        }

        @RequiresPermission("admin:typo")
        void typo() {
        }

        void undeclared() {
        }

        @Anonymous
        void anonymousAdmin() {
        }
    }

    @RequiresPermission("admin:tools")
    static class ToolHandler {
        void list() {
        }
    }

    private static HandlerMethod handler(Class<?> type, String name) throws NoSuchMethodException {
        Object bean;
        try {
            bean = type.getDeclaredConstructor().newInstance();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
        for (var method : type.getDeclaredMethods()) {
            if (method.getName().equals(name)) {
                return new HandlerMethod(bean, method);
            }
        }
        throw new NoSuchMethodException(name);
    }

    private static RequestMappingHandlerMapping mapping(Map<String, HandlerMethod> entries) {
        RequestMappingHandlerMapping mapping = mock(RequestMappingHandlerMapping.class);
        Map<RequestMappingInfo, HandlerMethod> methods = new LinkedHashMap<>();
        for (Map.Entry<String, HandlerMethod> e : entries.entrySet()) {
            methods.put(RequestMappingInfo.paths(e.getKey()).build(), e.getValue());
        }
        when(mapping.getHandlerMethods()).thenReturn(methods);
        return mapping;
    }

    @Test
    void declaredAdminHandlersPass() throws Exception {
        RequestMappingHandlerMapping mapping = mapping(Map.of(
                "/admin/users", handler(GuardedHandler.class, "users"),
                "/admin/tools", handler(ToolHandler.class, "list"),
                "/api/v1/chat", handler(GuardedHandler.class, "undeclared")));

        assertThatCode(() -> new AdminPermissionGuard(mapping).run(null)).doesNotThrowAnyException();
    }

    @Test
    void adminHandlerWithoutRequiresPermissionFailsStartup() throws Exception {
        RequestMappingHandlerMapping mapping = mapping(Map.of(
                "/admin/users/undeclared", handler(GuardedHandler.class, "undeclared")));

        assertThatThrownBy(() -> new AdminPermissionGuard(mapping).run(null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("@RequiresPermission");
    }

    @Test
    void anonymousAdminHandlerStillNeedsRequiresPermission() throws Exception {
        RequestMappingHandlerMapping mapping = mapping(Map.of(
                "/admin/anon", handler(GuardedHandler.class, "anonymousAdmin")));

        assertThatThrownBy(() -> new AdminPermissionGuard(mapping).run(null))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void unknownPermissionCodeFailsStartup() throws Exception {
        RequestMappingHandlerMapping mapping = mapping(Map.of(
                "/admin/typo", handler(GuardedHandler.class, "typo")));

        assertThatThrownBy(() -> new AdminPermissionGuard(mapping).run(null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("admin:typo");
    }
}
```

- [ ] **Step 7: 跑测试并修绿**

Run: `mvn test -Dtest=AuthInterceptorTest,AdminPermissionGuardTest,ChatAuthFilterTest,AuthControllerTest`
Expected: BUILD SUCCESS。

若 `AuthControllerTest` 等 `@SpringBootTest` 因 `AdminPermissionGuard` 报错，说明有 Controller 漏标 `@RequiresPermission`，按 Step 5 表补齐。`ChatAuthFilterTest` 中 `new UserPrincipal(1L, "STAFF", Set.of())` 在 Task 3 的便捷构造器下无需改动。

- [ ] **Step 8: 跑全量测试**

Run: `mvn test`
Expected: BUILD SUCCESS（存在 `RbacServiceImplTest` 等旧断言在 Task 5/6 前不依赖已删常量；若因 `RbacService.ADMIN_*` 未删而通过即可）。

- [ ] **Step 9: 提交**

```bash
git add -A src/main/java src/test/java
git commit -m "feat(rbac): 以注解声明式鉴权替换 JwtAuthFilter 并默认拒绝"
```

---

### Task 5: 角色 CRUD、权限目录与审计服务

**Files:**
- Create: `agent-platform/src/main/java/io/github/renhaowan/platform/agent/auth/RbacAuditService.java`
- Create: `agent-platform/src/main/java/io/github/renhaowan/platform/agent/auth/impl/RbacAuditServiceImpl.java`
- Modify: `agent-platform/src/main/java/io/github/renhaowan/platform/agent/auth/RbacService.java`
- Modify: `agent-platform/src/main/java/io/github/renhaowan/platform/agent/auth/impl/RbacServiceImpl.java`
- Modify: `agent-platform/src/main/java/io/github/renhaowan/platform/agent/auth/RbacAdminController.java`
- Test: `RbacServiceImplTest.java`、`RbacAuditServiceImplTest.java`（新建）、`RbacAdminControllerTest.java`

**Interfaces:**
- Produces: `RbacService.RoleCommand(code,name,description)`、`RoleUpdateCommand(name,description)`、`RoleView(code,name,description,builtin,permissions,userCount)`、`PermissionItem(code,name,description,source,referencedByTools,stale)`、`PermissionGroup(key,title,sourceKey,permissions)`、`PermissionCatalogView(groups)`；方法 `createRole`、`updateRole`、`deleteRole`、`permissionCatalog`；`RbacAuditService.record(action,targetType,targetId,summary,detail)`、`page(PageQuery)`、`static diff(before, after)`、`AuditView`。
- Consumes: Task 2 `PlatformPermission`、Task 3 `AppUserRoleMapper`/`RbacAuditLogMapper`。

- [ ] **Step 1: 新建审计服务**

`RbacAuditService.java`：

```java
package io.github.renhaowan.platform.agent.auth;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.renhaowan.platform.common.PageQuery;
import io.github.renhaowan.platform.common.PageResult;
import java.time.LocalDateTime;
import java.util.Map;

/** RBAC 审计：记录角色/权限/用户角色变更，操作人取自请求上下文（无上下文则忽略，如启动种子）。 */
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
```

`impl/RbacAuditServiceImpl.java`：

```java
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

    private final RbacAuditLogMapper auditLogMapper;

    @Override
    public void record(String action, String targetType, String targetId, String summary, String detail) {
        UserPrincipal actor = UserContext.get();
        if (actor == null) {
            return;
        }
        RbacAuditLog row = new RbacAuditLog();
        row.setActorUid(actor.uid());
        row.setActorUsername(actor.username());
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
```

- [ ] **Step 2: 更新 RbacService 接口**

`RbacService.java` 整文件替换为：

```java
package io.github.renhaowan.platform.agent.auth;

import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * RBAC：用户多角色（app_user_role）+ 角色-权限映射（app_role_permission）。
 * <p>JWT 只证明身份（uid），角色与权限每次请求从库加载——停用、降权在下一个请求生效。
 * 权限码由平台内置（{@link PlatformPermission}）与业务契约/工具治理声明共同构成，
 * 平台只存储与比对，不解释业务语义。
 */
public interface RbacService {

    String WILDCARD = "*";

    Optional<UserPrincipal> loadPrincipal(long uid);

    Set<String> rolesOfUser(long uid);

    Set<String> permissionsOfRole(String role);

    Set<String> permissionsOfRoles(Set<String> roles);

    List<RoleView> listRoles();

    RoleView createRole(RoleCommand command);

    RoleView updateRole(String code, RoleUpdateCommand command);

    void deleteRole(String code);

    /**
     * 覆盖式更新某角色的权限集合；权限码须符合 {@link PermissionCodes} 格式。
     *
     * @throws IllegalArgumentException 角色不存在或权限码非法
     */
    void replacePermissions(String roleCode, Set<String> permissions);

    /** 权限目录：平台管理 / 各业务来源 / 已失效 三组只读聚合。 */
    PermissionCatalogView permissionCatalog();

    record RoleCommand(String code, String name, String description) {
    }

    record RoleUpdateCommand(String name, String description) {
    }

    record RoleView(String code, String name, String description, boolean builtin,
                    Set<String> permissions, long userCount) {
    }

    record PermissionItem(String code, String name, String description, String source,
                          int referencedByTools, boolean stale) {
    }

    record PermissionGroup(String key, String title, String sourceKey, List<PermissionItem> permissions) {
    }

    record PermissionCatalogView(List<PermissionGroup> groups) {
    }
}
```

- [ ] **Step 3: 重写 RbacServiceImpl**

`RbacServiceImpl.java` 整文件替换为（构造器 6 个依赖）：

```java
package io.github.renhaowan.platform.agent.auth.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import io.github.renhaowan.platform.agent.auth.PermissionCodes;
import io.github.renhaowan.platform.agent.auth.PlatformPermission;
import io.github.renhaowan.platform.agent.auth.RbacAuditService;
import io.github.renhaowan.platform.agent.auth.RbacService;
import io.github.renhaowan.platform.agent.auth.UserPrincipal;
import io.github.renhaowan.platform.agent.auth.entity.AppRole;
import io.github.renhaowan.platform.agent.auth.entity.AppRolePermission;
import io.github.renhaowan.platform.agent.auth.entity.AppUser;
import io.github.renhaowan.platform.agent.auth.entity.AppUserRole;
import io.github.renhaowan.platform.agent.auth.mapper.AppRoleMapper;
import io.github.renhaowan.platform.agent.auth.mapper.AppRolePermissionMapper;
import io.github.renhaowan.platform.agent.auth.mapper.AppUserMapper;
import io.github.renhaowan.platform.agent.auth.mapper.AppUserRoleMapper;
import io.github.renhaowan.platform.gateway.registry.entity.ToolDefinition;
import io.github.renhaowan.platform.gateway.registry.mapper.ToolDefinitionMapper;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class RbacServiceImpl implements RbacService {

    private static final Pattern ROLE_CODE = Pattern.compile("[A-Za-z][A-Za-z0-9_-]{1,31}");

    private final AppUserMapper userMapper;
    private final AppRoleMapper roleMapper;
    private final AppRolePermissionMapper rolePermissionMapper;
    private final AppUserRoleMapper userRoleMapper;
    private final ToolDefinitionMapper toolDefinitionMapper;
    private final RbacAuditService auditService;

    @Override
    public Optional<UserPrincipal> loadPrincipal(long uid) {
        AppUser user = userMapper.selectById(uid);
        if (user == null || user.getStatus() == null || user.getStatus() != AppUser.STATUS_ENABLED) {
            return Optional.empty();
        }
        Set<String> roles = rolesOfUser(uid);
        return Optional.of(new UserPrincipal(uid, user.getUsername(), roles, permissionsOfRoles(roles)));
    }

    @Override
    public Set<String> rolesOfUser(long uid) {
        List<AppUserRole> rows = userRoleMapper.selectList(
                new QueryWrapper<AppUserRole>().eq("user_id", uid));
        Set<String> roles = new LinkedHashSet<>();
        for (AppUserRole row : rows) {
            if (row.getRoleCode() != null && !row.getRoleCode().isBlank()) {
                roles.add(row.getRoleCode());
            }
        }
        return roles;
    }

    @Override
    public Set<String> permissionsOfRole(String role) {
        return permissionsOfRoles(role == null || role.isBlank() ? Set.of() : Set.of(role));
    }

    @Override
    public Set<String> permissionsOfRoles(Set<String> roles) {
        if (roles == null || roles.isEmpty()) {
            return Set.of();
        }
        List<AppRolePermission> rows = rolePermissionMapper.selectList(
                new QueryWrapper<AppRolePermission>().in("role_code", roles));
        Set<String> permissions = new LinkedHashSet<>();
        for (AppRolePermission row : rows) {
            if (row.getPermissionCode() != null && !row.getPermissionCode().isBlank()) {
                permissions.add(row.getPermissionCode());
            }
        }
        return permissions;
    }

    @Override
    public List<RoleView> listRoles() {
        List<AppRole> roles = roleMapper.selectList(new QueryWrapper<AppRole>().orderByAsc("code"));
        Map<String, Long> counts = userCounts();
        List<RoleView> views = new ArrayList<>(roles.size());
        for (AppRole role : roles) {
            views.add(new RoleView(role.getCode(), role.getName(), role.getDescription(),
                    role.getBuiltin() != null && role.getBuiltin() == 1,
                    permissionsOfRole(role.getCode()), counts.getOrDefault(role.getCode(), 0L)));
        }
        return views;
    }

    @Override
    @Transactional
    public RoleView createRole(RoleCommand command) {
        String code = strip(command == null ? null : command.code());
        String name = strip(command == null ? null : command.name());
        String description = strip(command == null ? null : command.description());
        if (!ROLE_CODE.matcher(code).matches()) {
            throw new IllegalArgumentException("角色编码只允许字母、数字、下划线和连字符，长度 2-32，且以字母开头");
        }
        if (name.isEmpty() || name.length() > 64) {
            throw new IllegalArgumentException("角色名称不能为空且不超过 64 字符");
        }
        if (roleMapper.selectById(code) != null) {
            throw new IllegalArgumentException("角色已存在：" + code);
        }
        AppRole role = new AppRole();
        role.setCode(code);
        role.setName(name);
        role.setDescription(description);
        role.setBuiltin(0);
        role.setSeeded(1);
        role.setCreatedAt(LocalDateTime.now());
        roleMapper.insert(role);
        auditService.record("role.create", "role", code,
                "新建角色「" + name + "」(" + code + ")", null);
        return new RoleView(code, name, description, false, Set.of(), 0);
    }

    @Override
    @Transactional
    public RoleView updateRole(String code, RoleUpdateCommand command) {
        AppRole role = requireRole(code);
        if (role.getBuiltin() != null && role.getBuiltin() == 1) {
            throw new IllegalArgumentException("内置角色不可修改名称或描述：" + code);
        }
        String name = strip(command == null ? null : command.name());
        String description = strip(command == null ? null : command.description());
        if (name.isEmpty() || name.length() > 64) {
            throw new IllegalArgumentException("角色名称不能为空且不超过 64 字符");
        }
        String before = role.getName() + " / " + role.getDescription();
        role.setName(name);
        role.setDescription(description);
        roleMapper.updateById(role);
        auditService.record("role.update", "role", code,
                "修改角色「" + name + "」(" + code + ")",
                RbacAuditService.diff(before, name + " / " + description));
        return new RoleView(role.getCode(), name, description, false,
                permissionsOfRole(role.getCode()), userCounts().getOrDefault(code, 0L));
    }

    @Override
    @Transactional
    public void deleteRole(String code) {
        AppRole role = requireRole(code);
        if (role.getBuiltin() != null && role.getBuiltin() == 1) {
            throw new IllegalArgumentException("内置角色不可删除：" + code);
        }
        Long assigned = userRoleMapper.selectCount(new QueryWrapper<AppUserRole>().eq("role_code", code));
        if (assigned != null && assigned > 0) {
            throw new IllegalArgumentException("角色仍被 " + assigned + " 个用户使用，不能删除：" + code);
        }
        rolePermissionMapper.delete(new QueryWrapper<AppRolePermission>().eq("role_code", code));
        roleMapper.deleteById(code);
        auditService.record("role.delete", "role", code, "删除角色「" + role.getName() + "」(" + code + ")", null);
    }

    @Override
    @Transactional
    public void replacePermissions(String roleCode, Set<String> permissions) {
        requireRole(roleCode);
        Set<String> before = permissionsOfRole(roleCode);
        Set<String> after = new LinkedHashSet<>();
        if (permissions != null) {
            for (String permission : permissions) {
                if (permission == null) {
                    continue;
                }
                String code = permission.strip();
                if (code.isEmpty()) {
                    continue;
                }
                if (!PermissionCodes.isValidPermission(code)) {
                    throw new IllegalArgumentException("权限码格式不合法：" + code);
                }
                after.add(code);
            }
        }
        rolePermissionMapper.delete(new QueryWrapper<AppRolePermission>().eq("role_code", roleCode));
        for (String code : after) {
            AppRolePermission row = new AppRolePermission();
            row.setRoleCode(roleCode);
            row.setPermissionCode(code);
            rolePermissionMapper.insert(row);
        }
        auditService.record("role.permissions.update", "role", roleCode,
                "更新角色 " + roleCode + " 的权限", RbacAuditService.diff(before, after));
    }

    @Override
    public PermissionCatalogView permissionCatalog() {
        List<PermissionGroup> groups = new ArrayList<>();
        List<PermissionItem> platform = Arrays.stream(PlatformPermission.values())
                .map(p -> new PermissionItem(p.code(), p.label(), p.description(), "platform", 0, false))
                .toList();
        groups.add(new PermissionGroup("platform", "平台管理", null, platform));

        List<ToolDefinition> tools = toolDefinitionMapper.selectList(
                new QueryWrapper<ToolDefinition>().eq("present", 1));
        Map<String, Map<String, Integer>> bySource = new TreeMap<>();
        Set<String> known = new HashSet<>(PlatformPermission.codes());
        for (ToolDefinition tool : tools) {
            String permission = tool.effectiveRequiredPermission();
            if (permission == null || permission.isBlank()) {
                continue;
            }
            known.add(permission);
            String sourceKey = tool.getSourceKey() == null || tool.getSourceKey().isBlank()
                    ? "unknown" : tool.getSourceKey();
            bySource.computeIfAbsent(sourceKey, k -> new TreeMap<>())
                    .merge(permission, 1, Integer::sum);
        }
        for (Map.Entry<String, Map<String, Integer>> entry : bySource.entrySet()) {
            String sourceKey = entry.getKey();
            List<PermissionItem> items = entry.getValue().entrySet().stream()
                    .map(p -> new PermissionItem(p.getKey(), null, null, "contract", p.getValue(), false))
                    .toList();
            groups.add(new PermissionGroup("source:" + sourceKey,
                    "业务系统 · " + sourceKey, sourceKey, items));
        }

        Set<String> stale = new TreeSet<>();
        for (AppRolePermission row : rolePermissionMapper.selectList(null)) {
            String code = row.getPermissionCode();
            if (code != null && !code.isBlank() && !known.contains(code)) {
                stale.add(code);
            }
        }
        if (!stale.isEmpty()) {
            groups.add(new PermissionGroup("stale", "已失效", null, stale.stream()
                    .map(code -> new PermissionItem(code, null, null, "stale", 0, true))
                    .toList()));
        }
        return new PermissionCatalogView(groups);
    }

    private AppRole requireRole(String code) {
        AppRole role = code == null || code.isBlank() ? null : roleMapper.selectById(code);
        if (role == null) {
            throw new IllegalArgumentException("角色不存在：" + code);
        }
        return role;
    }

    private Map<String, Long> userCounts() {
        Map<String, Long> counts = new HashMap<>();
        for (AppUserRole row : userRoleMapper.selectList(null)) {
            if (row.getRoleCode() != null) {
                counts.merge(row.getRoleCode(), 1L, Long::sum);
            }
        }
        return counts;
    }

    private static String strip(String value) {
        return value == null ? "" : value.strip();
    }
}
```

- [ ] **Step 4: 更新 RbacAdminController**

整文件替换为：

```java
package io.github.renhaowan.platform.agent.auth;

import io.github.renhaowan.platform.common.ApiResponse;
import io.github.renhaowan.platform.common.PageQuery;
import io.github.renhaowan.platform.common.PageResult;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 角色与权限管理（管理端）：角色 CRUD、角色权限矩阵、权限目录、审计日志。
 * <p>权限码目录 = 平台内置（PlatformPermission）+ 业务契约/工具治理声明 + 已失效残留。
 */
@RestController
@RequestMapping("/admin/rbac")
@RequiresPermission("admin:rbac")
@RequiredArgsConstructor
public class RbacAdminController {

    public record PermissionsBody(Set<String> permissions) {
    }

    public record RoleCreateRequest(@NotBlank(message = "角色编码不能为空") String code,
                                    @NotBlank(message = "角色名称不能为空") String name,
                                    String description) {
    }

    public record RoleUpdateRequest(@NotBlank(message = "角色名称不能为空") String name,
                                    String description) {
    }

    private final RbacService rbacService;
    private final RbacAuditService auditService;

    @GetMapping("/roles")
    @RequiresPermission({"admin:rbac", "admin:users"})
    public ApiResponse<List<RbacService.RoleView>> roles() {
        return ApiResponse.ok(rbacService.listRoles());
    }

    @PostMapping("/roles")
    public ResponseEntity<ApiResponse<RbacService.RoleView>> createRole(
            @RequestBody @Valid RoleCreateRequest request) {
        try {
            return ResponseEntity.ok(ApiResponse.ok(rbacService.createRole(
                    new RbacService.RoleCommand(request.code(), request.name(), request.description()))));
        } catch (IllegalArgumentException e) {
            return error(e);
        }
    }

    @PutMapping("/roles/{code}")
    public ResponseEntity<ApiResponse<RbacService.RoleView>> updateRole(@PathVariable String code,
            @RequestBody @Valid RoleUpdateRequest request) {
        try {
            return ResponseEntity.ok(ApiResponse.ok(rbacService.updateRole(code,
                    new RbacService.RoleUpdateCommand(request.name(), request.description()))));
        } catch (IllegalArgumentException e) {
            return error(e);
        }
    }

    @DeleteMapping("/roles/{code}")
    public ResponseEntity<ApiResponse<Void>> deleteRole(@PathVariable String code) {
        try {
            rbacService.deleteRole(code);
            return ResponseEntity.ok(ApiResponse.ok());
        } catch (IllegalArgumentException e) {
            return error(e);
        }
    }

    @PutMapping("/roles/{code}/permissions")
    public ResponseEntity<ApiResponse<Void>> updatePermissions(@PathVariable String code,
                                                               @RequestBody PermissionsBody body) {
        try {
            rbacService.replacePermissions(code, body == null ? null : body.permissions());
        } catch (IllegalArgumentException e) {
            return error(e);
        }
        return ResponseEntity.ok(ApiResponse.ok());
    }

    @GetMapping("/permissions")
    public ApiResponse<RbacService.PermissionCatalogView> permissions() {
        return ApiResponse.ok(rbacService.permissionCatalog());
    }

    @GetMapping("/audit")
    @RequiresPermission("admin:audit")
    public ApiResponse<PageResult<RbacAuditService.AuditView>> audit(
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return ApiResponse.ok(auditService.page(PageQuery.of(page, size)));
    }

    private static <T> ResponseEntity<ApiResponse<T>> error(IllegalArgumentException e) {
        int status = e.getMessage() != null && e.getMessage().startsWith("角色不存在") ? 404 : 400;
        return ResponseEntity.status(status).body(ApiResponse.error(status, e.getMessage()));
    }
}
```

- [ ] **Step 5: 更新与新增测试**

`RbacServiceImplTest.java` 整文件替换为（覆盖多角色加载、角色 CRUD 规则、权限格式校验、权限目录分组与失效标记、审计调用）：

```java
package io.github.renhaowan.platform.agent.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.renhaowan.platform.agent.auth.entity.AppRole;
import io.github.renhaowan.platform.agent.auth.entity.AppRolePermission;
import io.github.renhaowan.platform.agent.auth.entity.AppUser;
import io.github.renhaowan.platform.agent.auth.entity.AppUserRole;
import io.github.renhaowan.platform.agent.auth.impl.RbacServiceImpl;
import io.github.renhaowan.platform.agent.auth.mapper.AppRoleMapper;
import io.github.renhaowan.platform.agent.auth.mapper.AppRolePermissionMapper;
import io.github.renhaowan.platform.agent.auth.mapper.AppUserMapper;
import io.github.renhaowan.platform.agent.auth.mapper.AppUserRoleMapper;
import io.github.renhaowan.platform.gateway.registry.entity.ToolDefinition;
import io.github.renhaowan.platform.gateway.registry.mapper.ToolDefinitionMapper;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class RbacServiceImplTest {

    @Mock
    private AppUserMapper userMapper;
    @Mock
    private AppRoleMapper roleMapper;
    @Mock
    private AppRolePermissionMapper rolePermissionMapper;
    @Mock
    private AppUserRoleMapper userRoleMapper;
    @Mock
    private ToolDefinitionMapper toolDefinitionMapper;
    @Mock
    private RbacAuditService auditService;

    private RbacServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new RbacServiceImpl(userMapper, roleMapper, rolePermissionMapper,
                userRoleMapper, toolDefinitionMapper, auditService);
    }

    @Test
    void loadPrincipalMergesPermissionsOfAllRoles() {
        when(userMapper.selectById(7L)).thenReturn(user("zhang", AppUser.STATUS_ENABLED));
        when(userRoleMapper.selectList(any())).thenReturn(List.of(binding(7L, "STAFF"), binding(7L, "APPROVER")));
        when(rolePermissionMapper.selectList(any()))
                .thenReturn(List.of(permission("STAFF", "booking:cancel"), permission("APPROVER", "expense:approve")));

        Optional<UserPrincipal> principal = service.loadPrincipal(7L);

        assertThat(principal).isPresent();
        assertThat(principal.get().uid()).isEqualTo(7L);
        assertThat(principal.get().username()).isEqualTo("zhang");
        assertThat(principal.get().roles()).containsExactlyInAnyOrder("STAFF", "APPROVER");
        assertThat(principal.get().permissions()).containsExactlyInAnyOrder("booking:cancel", "expense:approve");
    }

    @Test
    void disabledOrRemovedAccountsLoadNothing() {
        when(userMapper.selectById(1L)).thenReturn(user("a", 0));
        when(userMapper.selectById(2L)).thenReturn(null);

        assertThat(service.loadPrincipal(1L)).isEmpty();
        assertThat(service.loadPrincipal(2L)).isEmpty();
    }

    @Test
    void rolelessAccountLoadsWithEmptyRolesAndPermissions() {
        when(userMapper.selectById(3L)).thenReturn(user("c", AppUser.STATUS_ENABLED));
        when(userRoleMapper.selectList(any())).thenReturn(List.of());

        Optional<UserPrincipal> principal = service.loadPrincipal(3L);

        assertThat(principal).isPresent();
        assertThat(principal.get().roles()).isEmpty();
        assertThat(principal.get().permissions()).isEmpty();
    }

    @Test
    void rolesOfUserSkipsBlankRowsAndPermissionsOfRolesSkipsBlankRows() {
        when(userRoleMapper.selectList(any())).thenReturn(List.of(binding(7L, "STAFF"), binding(7L, " "), binding(7L, null)));
        when(rolePermissionMapper.selectList(any())).thenReturn(List.of(permission("STAFF", "booking:cancel"), permission("STAFF", " "), permission("STAFF", null)));

        assertThat(service.rolesOfUser(7L)).containsExactly("STAFF");
        assertThat(service.permissionsOfRoles(Set.of("STAFF"))).containsExactly("booking:cancel");
        assertThat(service.permissionsOfRoles(Set.of())).isEmpty();
    }

    @Test
    void listRolesIncludesPermissionsAndUserCount() {
        when(roleMapper.selectList(any())).thenReturn(List.of(role("ADMIN", 1), role("STAFF", 1)));
        when(rolePermissionMapper.selectList(any())).thenReturn(List.of(permission("ADMIN", "*")));
        when(userRoleMapper.selectList(isNull()))
                .thenReturn(List.of(binding(1L, "ADMIN"), binding(2L, "STAFF"), binding(3L, "STAFF")));

        List<RbacService.RoleView> roles = service.listRoles();

        assertThat(roles).hasSize(2);
        assertThat(roles.get(0).userCount()).isEqualTo(1L);
        assertThat(roles.get(1).userCount()).isEqualTo(2L);
        assertThat(roles.get(0).permissions()).containsExactly("*");
    }

    @Test
    void createRoleValidatesCodeNameAndUniqueness() {
        when(roleMapper.selectById("reviewer")).thenReturn(null);

        RbacService.RoleView created = service.createRole(new RbacService.RoleCommand("reviewer", "审核员", "报销审核"));

        assertThat(created.code()).isEqualTo("reviewer");
        assertThat(created.builtin()).isFalse();
        verify(roleMapper).insert(any(AppRole.class));
        verify(auditService).record(eq("role.create"), eq("role"), eq("reviewer"), any(), isNull());
        assertThatThrownBy(() -> service.createRole(new RbacService.RoleCommand("1bad", "x", "")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.createRole(new RbacService.RoleCommand("reviewer", " ", "")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void createRoleRejectsDuplicate() {
        when(roleMapper.selectById("reviewer")).thenReturn(role("reviewer", 0));

        assertThatThrownBy(() -> service.createRole(new RbacService.RoleCommand("reviewer", "审核员", "")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("角色已存在");
    }

    @Test
    void builtinRolesCannotBeUpdatedOrDeleted() {
        when(roleMapper.selectById("ADMIN")).thenReturn(role("ADMIN", 1));

        assertThatThrownBy(() -> service.updateRole("ADMIN", new RbacService.RoleUpdateCommand("改名", "")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("内置角色");
        assertThatThrownBy(() -> service.deleteRole("ADMIN"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("内置角色");
        verify(roleMapper, never()).deleteById(any());
    }

    @Test
    void customRoleInUseCannotBeDeleted() {
        when(roleMapper.selectById("reviewer")).thenReturn(role("reviewer", 0));
        when(userRoleMapper.selectCount(any())).thenReturn(2L);

        assertThatThrownBy(() -> service.deleteRole("reviewer"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("不能删除");
        verify(roleMapper, never()).deleteById(any());
    }

    @Test
    void unusedCustomRoleIsDeletedWithItsPermissions() {
        when(roleMapper.selectById("reviewer")).thenReturn(role("reviewer", 0));
        when(userRoleMapper.selectCount(any())).thenReturn(0L);

        service.deleteRole("reviewer");

        verify(rolePermissionMapper).delete(any());
        verify(roleMapper).deleteById("reviewer");
        verify(auditService).record(eq("role.delete"), eq("role"), eq("reviewer"), any(), isNull());
    }

    @Test
    void replacePermissionsRejectsInvalidCodesAndRecordsDiff() {
        when(roleMapper.selectById("STAFF")).thenReturn(role("STAFF", 1));
        when(rolePermissionMapper.selectList(any())).thenReturn(List.of(permission("STAFF", "booking:cancel")));

        assertThatThrownBy(() -> service.replacePermissions("STAFF", Set.of("Not A Code")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("权限码格式不合法");
        verify(rolePermissionMapper, never()).delete(any());

        service.replacePermissions("STAFF", Set.of("booking:list", "expense:*"));

        verify(rolePermissionMapper).delete(any());
        org.mockito.ArgumentCaptor<AppRolePermission> captor = org.mockito.ArgumentCaptor.forClass(AppRolePermission.class);
        verify(rolePermissionMapper, org.mockito.Mockito.times(2)).insert(captor.capture());
        assertThat(captor.getAllValues()).extracting(AppRolePermission::getPermissionCode)
                .containsExactlyInAnyOrder("booking:list", "expense:*");
        verify(auditService).record(eq("role.permissions.update"), eq("role"), eq("STAFF"), any(), any());
    }

    @Test
    void unknownRoleYieldsRoleNotFound() {
        when(roleMapper.selectById("GHOST")).thenReturn(null);

        assertThatThrownBy(() -> service.replacePermissions("GHOST", Set.of("admin:users")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("角色不存在");
    }

    @Test
    void permissionCatalogGroupsPlatformContractsAndStale() {
        when(toolDefinitionMapper.selectList(any())).thenReturn(List.of(
                tool("booking", "booking:cancel"), tool("booking", "booking:cancel"), tool("booking", "booking:list"),
                tool("expense", "expense:approve")));
        when(rolePermissionMapper.selectList(isNull())).thenReturn(List.of(
                permission("STAFF", "booking:cancel"), permission("STAFF", "booking:old")));

        RbacService.PermissionCatalogView catalog = service.permissionCatalog();

        assertThat(catalog.groups()).extracting(RbacService.PermissionGroup::key)
                .containsExactly("platform", "source:booking", "source:expense", "stale");
        RbacService.PermissionGroup platform = catalog.groups().get(0);
        assertThat(platform.permissions()).hasSize(PlatformPermission.values().length);
        assertThat(platform.permissions()).extracting(RbacService.PermissionItem::code)
                .contains("admin:users", "admin:rbac")
                .doesNotContain("admin:console");
        RbacService.PermissionGroup booking = catalog.groups().get(1);
        assertThat(booking.title()).isEqualTo("业务系统 · booking");
        assertThat(booking.permissions()).extracting(RbacService.PermissionItem::code)
                .containsExactly("booking:cancel", "booking:list");
        assertThat(booking.permissions().get(0).referencedByTools()).isEqualTo(2);
        RbacService.PermissionGroup stale = catalog.groups().get(3);
        assertThat(stale.permissions()).singleElement()
                .satisfies(item -> {
                    assertThat(item.code()).isEqualTo("booking:old");
                    assertThat(item.stale()).isTrue();
                });
    }

    private static AppUser user(String username, int status) {
        AppUser user = new AppUser();
        user.setId(7L);
        user.setUsername(username);
        user.setStatus(status);
        return user;
    }

    private static AppUserRole binding(long userId, String roleCode) {
        AppUserRole row = new AppUserRole();
        row.setUserId(userId);
        row.setRoleCode(roleCode);
        return row;
    }

    private static AppRole role(String code, int builtin) {
        AppRole role = new AppRole();
        role.setCode(code);
        role.setName(code);
        role.setDescription(code + " 描述");
        role.setBuiltin(builtin);
        role.setSeeded(1);
        return role;
    }

    private static AppRolePermission permission(String roleCode, String permissionCode) {
        AppRolePermission permission = new AppRolePermission();
        permission.setRoleCode(roleCode);
        permission.setPermissionCode(permissionCode);
        return permission;
    }

    private static ToolDefinition tool(String sourceKey, String requiredPermission) {
        ToolDefinition tool = new ToolDefinition();
        tool.setSourceKey(sourceKey);
        tool.setContractRequiredPermission(requiredPermission);
        return tool;
    }
```

（`effectiveRequiredPermission()` 优先取管理员覆盖 `permissionOverridden` + `requiredPermission`，否则取 `contractRequiredPermission`；helper 不设覆盖即走契约值。）

`RbacAuditServiceImplTest.java`：

```java
package io.github.renhaowan.platform.agent.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.renhaowan.platform.agent.auth.impl.RbacAuditServiceImpl;
import io.github.renhaowan.platform.agent.auth.entity.RbacAuditLog;
import io.github.renhaowan.platform.agent.auth.mapper.RbacAuditLogMapper;
import io.github.renhaowan.platform.common.PageQuery;
import io.github.renhaowan.platform.common.PageResult;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class RbacAuditServiceImplTest {

    @Mock
    private RbacAuditLogMapper mapper;

    @AfterEach
    void clear() {
        UserContext.clear();
    }

    @Test
    void recordCapturesActorFromContext() {
        UserContext.set(new UserPrincipal(1L, "admin", Set.of("ADMIN"), Set.of("*")));
        RbacAuditServiceImpl service = new RbacAuditServiceImpl(mapper);

        service.record("role.create", "role", "reviewer", "新建角色", null);

        ArgumentCaptor<RbacAuditLog> captor = ArgumentCaptor.forClass(RbacAuditLog.class);
        verify(mapper).insert(captor.capture());
        assertThat(captor.getValue().getActorUid()).isEqualTo(1L);
        assertThat(captor.getValue().getActorUsername()).isEqualTo("admin");
        assertThat(captor.getValue().getAction()).isEqualTo("role.create");
    }

    @Test
    void recordWithoutActorIsSkipped() {
        new RbacAuditServiceImpl(mapper).record("role.create", "role", "reviewer", "启动种子", null);

        verify(mapper, never()).insert(any());
    }

    @Test
    void pageMapsRowsAndTotal() {
        RbacAuditLog row = new RbacAuditLog();
        row.setId(9L);
        row.setActorUid(1L);
        row.setActorUsername("admin");
        row.setAction("role.delete");
        row.setTargetType("role");
        row.setTargetId("reviewer");
        row.setSummary("删除角色");
        when(mapper.selectCount(null)).thenReturn(1L);
        when(mapper.selectList(any())).thenReturn(List.of(row));

        PageResult<RbacAuditService.AuditView> result =
                new RbacAuditServiceImpl(mapper).page(PageQuery.of(1, 20));

        assertThat(result.total()).isEqualTo(1L);
        assertThat(result.items()).singleElement()
                .satisfies(view -> assertThat(view.actorUsername()).isEqualTo("admin"));
    }

    @Test
    void diffSerialisesBeforeAndAfter() {
        String detail = RbacAuditService.diff(Set.of("a:b"), Set.of("a:b", "a:c"));

        assertThat(detail).contains("before").contains("after").contains("a:c");
    }
}
```

`RbacAdminControllerTest.java` 整文件替换为：

```java
package io.github.renhaowan.platform.agent.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.renhaowan.platform.common.ApiResponse;
import io.github.renhaowan.platform.common.PageQuery;
import io.github.renhaowan.platform.common.PageResult;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

class RbacAdminControllerTest {

    private final RbacService rbacService = mock(RbacService.class);
    private final RbacAuditService auditService = mock(RbacAuditService.class);
    private final RbacAdminController controller = new RbacAdminController(rbacService, auditService);

    @Test
    void rolesAreServedWithPermissionsAndUserCount() {
        RbacService.RoleView view = new RbacService.RoleView(
                "STAFF", "员工", "仅业务工具", true, Set.of("booking:cancel"), 3);
        when(rbacService.listRoles()).thenReturn(List.of(view));

        ApiResponse<List<RbacService.RoleView>> response = controller.roles();

        assertThat(response.code()).isEqualTo(ApiResponse.OK_CODE);
        assertThat(response.data()).containsExactly(view);
    }

    @Test
    void permissionCatalogIsExposed() {
        RbacService.PermissionCatalogView catalog = new RbacService.PermissionCatalogView(List.of());
        when(rbacService.permissionCatalog()).thenReturn(catalog);

        assertThat(controller.permissions().data()).isEqualTo(catalog);
    }

    @Test
    void permissionsAreReplacedForTheGivenRole() {
        ResponseEntity<ApiResponse<Void>> response = controller.updatePermissions(
                "STAFF", new RbacAdminController.PermissionsBody(Set.of("booking:cancel")));

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        verify(rbacService).replacePermissions("STAFF", Set.of("booking:cancel"));
    }

    @Test
    void invalidPermissionCodeYields400() {
        doThrow(new IllegalArgumentException("权限码格式不合法：Bad"))
                .when(rbacService).replacePermissions("STAFF", Set.of("Bad"));

        ResponseEntity<ApiResponse<Void>> response = controller.updatePermissions(
                "STAFF", new RbacAdminController.PermissionsBody(Set.of("Bad")));

        assertThat(response.getStatusCode().value()).isEqualTo(400);
        assertThat(response.getBody().message()).contains("权限码格式不合法");
    }

    @Test
    void unknownRoleYields404() {
        doThrow(new IllegalArgumentException("角色不存在：GHOST")).when(rbacService)
                .replacePermissions("GHOST", Set.of("admin:users"));

        ResponseEntity<ApiResponse<Void>> response = controller.updatePermissions(
                "GHOST", new RbacAdminController.PermissionsBody(Set.of("admin:users")));

        assertThat(response.getStatusCode().value()).isEqualTo(404);
        assertThat(response.getBody().message()).contains("角色不存在");
    }

    @Test
    void roleCrudDelegatesAndMapsErrors() {
        RbacService.RoleView view = new RbacService.RoleView(
                "reviewer", "审核员", "报销审核", false, Set.of(), 0);
        when(rbacService.createRole(new RbacService.RoleCommand("reviewer", "审核员", "报销审核"))).thenReturn(view);
        when(rbacService.updateRole("reviewer", new RbacService.RoleUpdateCommand("审核员2", ""))).thenReturn(view);

        ResponseEntity<ApiResponse<RbacService.RoleView>> created = controller.createRole(
                new RbacAdminController.RoleCreateRequest("reviewer", "审核员", "报销审核"));
        assertThat(created.getStatusCode().value()).isEqualTo(200);
        assertThat(created.getBody().data().code()).isEqualTo("reviewer");

        ResponseEntity<ApiResponse<RbacService.RoleView>> updated = controller.updateRole(
                "reviewer", new RbacAdminController.RoleUpdateRequest("审核员2", ""));
        assertThat(updated.getStatusCode().value()).isEqualTo(200);

        ResponseEntity<ApiResponse<Void>> deleted = controller.deleteRole("reviewer");
        assertThat(deleted.getStatusCode().value()).isEqualTo(200);
        verify(rbacService).deleteRole("reviewer");

        doThrow(new IllegalArgumentException("内置角色不可删除：ADMIN")).when(rbacService).deleteRole("ADMIN");
        assertThat(controller.deleteRole("ADMIN").getStatusCode().value()).isEqualTo(400);
    }

    @Test
    void auditIsServedAsPage() {
        PageQuery page = PageQuery.of(1, 20);
        RbacAuditService.AuditView view = new RbacAuditService.AuditView(
                1L, 1L, "admin", "role.create", "role", "reviewer", "新建角色", null, null);
        when(auditService.page(page)).thenReturn(PageResult.of(List.of(view), 1, page));

        ApiResponse<PageResult<RbacAuditService.AuditView>> response = controller.audit(1, 20);

        assertThat(response.data().items()).containsExactly(view);
    }
}
```

- [ ] **Step 6: 跑相关测试**

Run: `mvn test -Dtest=RbacServiceImplTest,RbacAuditServiceImplTest,RbacAdminControllerTest,RbacSeederTest`
Expected: BUILD SUCCESS。若 `RbacSeederTest` 因构造器依赖审计服务/角色接口变化而失败，确认 `RbacSeeder` 只调 `replacePermissions`，无需改 mock；`replacePermissions` 写审计时上下文为空会跳过。

- [ ] **Step 7: 提交**

```bash
git add src/main/java/io/github/renhaowan/platform/agent/auth src/test/java/io/github/renhaowan/platform/agent/auth
git commit -m "feat(rbac): 支持自定义角色、权限目录分组与 RBAC 审计"
```

---

### Task 6: 用户多角色、权限管理者保护与 /api/v1/me

**Files:**
- Create: `agent-platform/src/main/java/io/github/renhaowan/platform/agent/auth/RbacGuard.java`
- Create: `agent-platform/src/main/java/io/github/renhaowan/platform/agent/auth/MeController.java`
- Modify: `agent-platform/src/main/java/io/github/renhaowan/platform/agent/auth/AppUserAdminService.java`
- Modify: `agent-platform/src/main/java/io/github/renhaowan/platform/agent/auth/impl/AppUserAdminServiceImpl.java`
- Modify: `agent-platform/src/main/java/io/github/renhaowan/platform/agent/auth/UserAdminController.java`
- Test: `RbacGuardTest.java`（新建）、`AppUserAdminServiceImplTest.java`、`UserAdminControllerTest.java`、`MeControllerTest.java`（新建）

**Interfaces:**
- Produces: `RbacGuard.assertDisableKeepsManager(long userId)`、`RbacGuard.assertRolesChangeKeepsManager(long userId, Set<String> newRoles)`；`AppUserAdminService.UserView(id, username, roles, roleNames, enabled, createdAt)`、`CreateCommand(username, password, roles)`、`setRoles(long userId, Set<String> roles, long actorUid)`；`MeController.MeView(uid, username, roles, permissions)`。
- Consumes: Task 5 的 `RbacAuditService`，Task 3 的 `AppUserRoleMapper`、`UserPrincipal.roles()`/`username()`。

- [ ] **Step 1: 新建 RbacGuard 与测试**

`RbacGuard.java`：

```java
package io.github.renhaowan.platform.agent.auth;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import io.github.renhaowan.platform.agent.auth.entity.AppRolePermission;
import io.github.renhaowan.platform.agent.auth.entity.AppUser;
import io.github.renhaowan.platform.agent.auth.entity.AppUserRole;
import io.github.renhaowan.platform.agent.auth.mapper.AppRolePermissionMapper;
import io.github.renhaowan.platform.agent.auth.mapper.AppUserMapper;
import io.github.renhaowan.platform.agent.auth.mapper.AppUserRoleMapper;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * "至少保留一个启用且能管理 RBAC 的用户"保护（按权限判定，不绑定角色名）。
 * 在停用用户、变更用户角色的变更前调用，模拟变更后的全量启用用户角色分配并校验。
 */
@Component
@RequiredArgsConstructor
public class RbacGuard {

    private final AppUserMapper userMapper;
    private final AppUserRoleMapper userRoleMapper;
    private final AppRolePermissionMapper rolePermissionMapper;

    public void assertDisableKeepsManager(long userId) {
        Map<Long, Set<String>> roles = enabledUserRoles();
        roles.remove(userId);
        assertManagerRemains(roles);
    }

    public void assertRolesChangeKeepsManager(long userId, Set<String> newRoles) {
        Map<Long, Set<String>> roles = enabledUserRoles();
        if (roles.containsKey(userId)) {
            roles.put(userId, newRoles == null ? Set.of() : new LinkedHashSet<>(newRoles));
        }
        assertManagerRemains(roles);
    }

    private void assertManagerRemains(Map<Long, Set<String>> userRoles) {
        Map<String, Set<String>> permissionsByRole = permissionsByRole();
        for (Set<String> roles : userRoles.values()) {
            for (String role : roles) {
                if (PermissionCodes.matchesAny(
                        permissionsByRole.getOrDefault(role, Set.of()),
                        PlatformPermission.ADMIN_RBAC.code())) {
                    return;
                }
            }
        }
        throw new IllegalArgumentException(
                "至少保留一个启用的用户拥有 " + PlatformPermission.ADMIN_RBAC.code() + " 权限");
    }

    private Map<Long, Set<String>> enabledUserRoles() {
        Set<Long> enabled = new LinkedHashSet<>();
        for (AppUser user : userMapper.selectList(
                new QueryWrapper<AppUser>().eq("status", AppUser.STATUS_ENABLED))) {
            enabled.add(user.getId());
        }
        Map<Long, Set<String>> result = new LinkedHashMap<>();
        for (AppUserRole row : userRoleMapper.selectList(null)) {
            if (row.getUserId() != null && enabled.contains(row.getUserId()) && row.getRoleCode() != null) {
                result.computeIfAbsent(row.getUserId(), k -> new LinkedHashSet<>()).add(row.getRoleCode());
            }
        }
        return result;
    }

    private Map<String, Set<String>> permissionsByRole() {
        Map<String, Set<String>> result = new LinkedHashMap<>();
        for (AppRolePermission row : rolePermissionMapper.selectList(null)) {
            if (row.getRoleCode() != null && row.getPermissionCode() != null) {
                result.computeIfAbsent(row.getRoleCode(), k -> new LinkedHashSet<>())
                        .add(row.getPermissionCode());
            }
        }
        return result;
    }
}
```

`RbacGuardTest.java`：

```java
package io.github.renhaowan.platform.agent.auth;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.when;

import io.github.renhaowan.platform.agent.auth.entity.AppRolePermission;
import io.github.renhaowan.platform.agent.auth.entity.AppUser;
import io.github.renhaowan.platform.agent.auth.entity.AppUserRole;
import io.github.renhaowan.platform.agent.auth.mapper.AppRolePermissionMapper;
import io.github.renhaowan.platform.agent.auth.mapper.AppUserMapper;
import io.github.renhaowan.platform.agent.auth.mapper.AppUserRoleMapper;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class RbacGuardTest {

    @Mock
    private AppUserMapper userMapper;
    @Mock
    private AppUserRoleMapper userRoleMapper;
    @Mock
    private AppRolePermissionMapper rolePermissionMapper;

    private RbacGuard guard() {
        return new RbacGuard(userMapper, userRoleMapper, rolePermissionMapper);
    }

    private static AppUser user(long id) {
        AppUser user = new AppUser();
        user.setId(id);
        user.setStatus(AppUser.STATUS_ENABLED);
        return user;
    }

    private static AppUserRole binding(long userId, String role) {
        AppUserRole row = new AppUserRole();
        row.setUserId(userId);
        row.setRoleCode(role);
        return row;
    }

    private static AppRolePermission permission(String role, String code) {
        AppRolePermission row = new AppRolePermission();
        row.setRoleCode(role);
        row.setPermissionCode(code);
        return row;
    }

    @Test
    void disablingLastCustomRoleRbacManagerIsRejected() {
        // 没有任何 ADMIN 角色，但 CUSTOM 角色拥有 admin:rbac——保护必须按权限而不是角色名
        when(userMapper.selectList(any())).thenReturn(List.of(user(1L), user(2L)));
        when(userRoleMapper.selectList(isNull())).thenReturn(List.of(binding(1L, "CUSTOM"), binding(2L, "STAFF")));
        when(rolePermissionMapper.selectList(isNull())).thenReturn(List.of(permission("CUSTOM", "admin:rbac")));

        assertThatThrownBy(() -> guard().assertDisableKeepsManager(1L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("admin:rbac");
    }

    @Test
    void disablingOneOfTwoManagersPasses() {
        when(userMapper.selectList(any())).thenReturn(List.of(user(1L), user(2L)));
        when(userRoleMapper.selectList(isNull())).thenReturn(List.of(binding(1L, "ADMIN"), binding(2L, "ADMIN")));
        when(rolePermissionMapper.selectList(isNull())).thenReturn(List.of(permission("ADMIN", "*")));

        assertThatCode(() -> guard().assertDisableKeepsManager(1L)).doesNotThrowAnyException();
    }

    @Test
    void wildcardAndPrefixWildcardCountAsRbacManager() {
        for (String granted : Set.of("*", "admin:*", "admin:rbac")) {
            when(userMapper.selectList(any())).thenReturn(List.of(user(1L)));
            when(userRoleMapper.selectList(isNull())).thenReturn(List.of(binding(1L, "OPS")));
            when(rolePermissionMapper.selectList(isNull())).thenReturn(List.of(permission("OPS", granted)));

            assertThatCode(() -> guard().assertDisableKeepsManager(1L)).as("granted=%s", granted)
                    .doesNotThrowAnyException();
        }
    }

    @Test
    void changingLastManagerRolesIsRejectedButNonLastPasses() {
        when(userMapper.selectList(any())).thenReturn(List.of(user(1L), user(2L)));
        when(userRoleMapper.selectList(isNull())).thenReturn(List.of(binding(1L, "CUSTOM")));
        when(rolePermissionMapper.selectList(isNull())).thenReturn(List.of(permission("CUSTOM", "admin:rbac")));

        assertThatThrownBy(() -> guard().assertRolesChangeKeepsManager(1L, Set.of("STAFF")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatCode(() -> guard().assertRolesChangeKeepsManager(2L, Set.of("STAFF")))
                .doesNotThrowAnyException();
        assertThatCode(() -> guard().assertRolesChangeKeepsManager(1L, Set.of("CUSTOM", "STAFF")))
                .doesNotThrowAnyException();
    }
}
```

- [ ] **Step 2: 改 AppUserAdminService 接口**

整文件替换为：

```java
package io.github.renhaowan.platform.agent.auth;

import io.github.renhaowan.platform.agent.auth.entity.AppUser;
import io.github.renhaowan.platform.common.PageQuery;
import io.github.renhaowan.platform.common.PageResult;
import java.time.LocalDateTime;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 平台用户管理（管理后台，/admin/users）：列表、创建、启停、分配角色（多角色）。
 * <p>用户密码一律 PBKDF2 摘要入库；角色变更与启停写入 RBAC 审计。
 * 安全护栏：不能停用/改角色自己；至少保留一个启用且拥有 admin:rbac（含通配）的用户。
 */
public interface AppUserAdminService {

    record UserView(Long id, String username, Set<String> roles, Set<String> roleNames,
                    boolean enabled, LocalDateTime createdAt) {
    }

    record CreateCommand(String username, String password, Set<String> roles) {
    }

    /** 分页 + 筛选用户：keyword 匹配用户名或用户 ID，role 筛选拥有该角色的用户，enabled 为启停状态。 */
    PageResult<UserView> page(PageQuery page, String keyword, String role, Boolean enabled);

    /** 创建启用的平台用户；用户名重复、角色不存在、参数非法抛 IllegalArgumentException。 */
    UserView create(CreateCommand command);

    /** 启停用户；用户不存在返回 empty。 */
    Optional<UserView> setEnabled(long userId, boolean enabled, long actorUid);

    /** 覆盖式设置用户角色集合；用户不存在返回 empty。 */
    Optional<UserView> setRoles(long userId, Set<String> roles, long actorUid);

    static UserView view(AppUser user, Set<String> roles, Map<String, String> roleNames) {
        Set<String> roleCodes = roles == null ? Set.of() : new LinkedHashSet<>(roles);
        Set<String> names = new LinkedHashSet<>();
        for (String code : roleCodes) {
            names.add(roleNames.getOrDefault(code, code));
        }
        return new UserView(user.getId(), user.getUsername(), roleCodes, names,
                user.getStatus() != null && user.getStatus() == AppUser.STATUS_ENABLED,
                user.getCreatedAt());
    }
}
```

- [ ] **Step 3: 重写 AppUserAdminServiceImpl**

整文件替换为：

```java
package io.github.renhaowan.platform.agent.auth.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import io.github.renhaowan.platform.agent.auth.AppUserAdminService;
import io.github.renhaowan.platform.agent.auth.RbacAuditService;
import io.github.renhaowan.platform.agent.auth.RbacGuard;
import io.github.renhaowan.platform.agent.auth.entity.AppRole;
import io.github.renhaowan.platform.agent.auth.entity.AppUser;
import io.github.renhaowan.platform.agent.auth.entity.AppUserRole;
import io.github.renhaowan.platform.agent.auth.mapper.AppRoleMapper;
import io.github.renhaowan.platform.agent.auth.mapper.AppUserMapper;
import io.github.renhaowan.platform.agent.auth.mapper.AppUserRoleMapper;
import io.github.renhaowan.platform.common.PageQuery;
import io.github.renhaowan.platform.common.PageResult;
import io.github.renhaowan.platform.common.QueryKeywords;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class AppUserAdminServiceImpl implements AppUserAdminService {

    private static final Pattern USERNAME_PATTERN = Pattern.compile("[A-Za-z0-9._-]{3,32}");
    private static final int MIN_PASSWORD_LENGTH = 8;
    private static final int MAX_PASSWORD_LENGTH = 128;

    private final AppUserMapper userMapper;
    private final AppRoleMapper roleMapper;
    private final AppUserRoleMapper userRoleMapper;
    private final RbacGuard rbacGuard;
    private final RbacAuditService auditService;

    @Override
    public PageResult<UserView> page(PageQuery page, String keyword, String role, Boolean enabled) {
        QueryWrapper<AppUser> query = new QueryWrapper<>();
        String k = QueryKeywords.normalized(keyword);
        if (!k.isEmpty()) {
            String like = QueryKeywords.likePattern(k.toLowerCase());
            Long uid = QueryKeywords.parseId(k);
            query.and(w -> {
                w.apply("LOWER(username) LIKE {0}", like);
                if (uid != null) {
                    w.or().eq("id", uid);
                }
            });
        }
        if (role != null && !role.isBlank()) {
            List<AppUserRole> bindings = userRoleMapper.selectList(
                    new QueryWrapper<AppUserRole>().eq("role_code", role.strip()));
            if (bindings.isEmpty()) {
                return PageResult.of(List.of(), 0, page);
            }
            List<Long> ids = bindings.stream().map(AppUserRole::getUserId).distinct().toList();
            query.in("id", ids);
        }
        if (enabled != null) {
            query.eq("status", enabled ? AppUser.STATUS_ENABLED : 0);
        }
        long total = QueryKeywords.countOf(userMapper.selectCount(query));
        if (total == 0) {
            return PageResult.of(List.of(), 0, page);
        }
        query.orderByAsc("id").last(page.limitClause());
        List<AppUser> users = userMapper.selectList(query);
        Map<Long, Set<String>> rolesByUser = rolesOf(users.stream().map(AppUser::getId).toList());
        Map<String, String> roleNames = roleNames();
        List<UserView> items = users.stream()
                .map(user -> AppUserAdminService.view(user,
                        rolesByUser.getOrDefault(user.getId(), Set.of()), roleNames))
                .toList();
        return PageResult.of(items, total, page);
    }

    @Override
    public UserView create(CreateCommand command) {
        if (command == null) {
            throw new IllegalArgumentException("请求不能为空");
        }
        String username = command.username() == null ? "" : command.username().strip();
        if (!USERNAME_PATTERN.matcher(username).matches()) {
            throw new IllegalArgumentException("用户名只允许字母、数字、点、下划线和连字符，长度 3-32");
        }
        String password = command.password();
        if (password == null || password.length() < MIN_PASSWORD_LENGTH || password.length() > MAX_PASSWORD_LENGTH) {
            throw new IllegalArgumentException("密码长度需在 8-128 字符之间");
        }
        Set<String> roles = requireRoles(command.roles());
        AppUser existing = userMapper.selectOne(new QueryWrapper<AppUser>().eq("username", username));
        if (existing != null) {
            throw new IllegalArgumentException("用户名已存在：" + username);
        }
        AppUser user = new AppUser();
        user.setUsername(username);
        user.setPasswordHash(PasswordHasher.hash(password));
        user.setStatus(AppUser.STATUS_ENABLED);
        user.setCreatedAt(LocalDateTime.now());
        try {
            userMapper.insert(user);
        } catch (DuplicateKeyException e) {
            throw new IllegalArgumentException("用户名已存在：" + username);
        }
        for (String roleCode : roles) {
            AppUserRole row = new AppUserRole();
            row.setUserId(user.getId());
            row.setRoleCode(roleCode);
            userRoleMapper.insert(row);
        }
        auditService.record("user.create", "user", String.valueOf(user.getId()),
                "创建用户 " + username + "，角色 " + roles, null);
        return AppUserAdminService.view(user, roles, roleNames());
    }

    @Override
    public Optional<UserView> setEnabled(long userId, boolean enabled, long actorUid) {
        AppUser user = userMapper.selectById(userId);
        if (user == null) {
            return Optional.empty();
        }
        if (!enabled) {
            if (userId == actorUid) {
                throw new IllegalArgumentException("不能停用当前登录账号");
            }
            rbacGuard.assertDisableKeepsManager(userId);
            user.setStatus(0);
            userMapper.updateById(user);
            auditService.record("user.disable", "user", String.valueOf(userId),
                    "停用用户 " + user.getUsername(), null);
        } else {
            user.setStatus(AppUser.STATUS_ENABLED);
            userMapper.updateById(user);
            auditService.record("user.enable", "user", String.valueOf(userId),
                    "启用用户 " + user.getUsername(), null);
        }
        Set<String> roles = rolesOf(List.of(userId)).getOrDefault(userId, Set.of());
        return Optional.of(AppUserAdminService.view(user, roles, roleNames()));
    }

    @Override
    public Optional<UserView> setRoles(long userId, Set<String> roles, long actorUid) {
        AppUser user = userMapper.selectById(userId);
        if (user == null) {
            return Optional.empty();
        }
        Set<String> normalized = requireRoles(roles);
        Set<String> before = rolesOf(List.of(userId)).getOrDefault(userId, Set.of());
        if (before.equals(normalized)) {
            return Optional.of(AppUserAdminService.view(user, before, roleNames()));
        }
        if (userId == actorUid) {
            throw new IllegalArgumentException("不能修改当前登录账号的角色");
        }
        rbacGuard.assertRolesChangeKeepsManager(userId, normalized);
        userRoleMapper.delete(new QueryWrapper<AppUserRole>().eq("user_id", userId));
        for (String roleCode : normalized) {
            AppUserRole row = new AppUserRole();
            row.setUserId(userId);
            row.setRoleCode(roleCode);
            userRoleMapper.insert(row);
        }
        auditService.record("user.roles.update", "user", String.valueOf(userId),
                "修改用户 " + user.getUsername() + " 的角色",
                RbacAuditService.diff(before, normalized));
        return Optional.of(AppUserAdminService.view(user, normalized, roleNames()));
    }

    private Set<String> requireRoles(Set<String> roleCodes) {
        if (roleCodes == null || roleCodes.isEmpty()) {
            throw new IllegalArgumentException("至少选择一个角色");
        }
        Set<String> normalized = new LinkedHashSet<>();
        for (String roleCode : roleCodes) {
            if (roleCode == null || roleCode.isBlank()) {
                continue;
            }
            String code = roleCode.strip();
            AppRole role = roleMapper.selectById(code);
            if (role == null) {
                throw new IllegalArgumentException("角色不存在：" + code);
            }
            normalized.add(code);
        }
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("至少选择一个角色");
        }
        return normalized;
    }

    private Map<Long, Set<String>> rolesOf(Collection<Long> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, Set<String>> result = new LinkedHashMap<>();
        for (AppUserRole row : userRoleMapper.selectList(
                new QueryWrapper<AppUserRole>().in("user_id", userIds))) {
            if (row.getUserId() != null && row.getRoleCode() != null) {
                result.computeIfAbsent(row.getUserId(), k -> new LinkedHashSet<>()).add(row.getRoleCode());
            }
        }
        return result;
    }

    private Map<String, String> roleNames() {
        Map<String, String> names = new HashMap<>();
        for (AppRole role : roleMapper.selectList(new QueryWrapper<AppRole>())) {
            if (role.getCode() != null) {
                names.put(role.getCode(), role.getName());
            }
        }
        return names;
    }
}
```

- [ ] **Step 4: 改 UserAdminController 与新建 MeController**

`UserAdminController.java` 整文件替换为：

```java
package io.github.renhaowan.platform.agent.auth;

import io.github.renhaowan.platform.common.ApiResponse;
import io.github.renhaowan.platform.common.PageQuery;
import io.github.renhaowan.platform.common.PageResult;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 平台用户管理（管理后台，admin:users）：列表、创建、启停、分配多角色。
 */
@RequiredArgsConstructor
@RestController
@RequestMapping("/admin/users")
@RequiresPermission("admin:users")
public class UserAdminController {

    public record CreateUserRequest(
            @NotBlank(message = "用户名不能为空") String username,
            @NotBlank(message = "密码不能为空")
            @Size(min = 8, max = 128, message = "密码长度需在 8-128 字符之间") String password,
            @NotEmpty(message = "角色不能为空") Set<String> roles) {
    }

    public record RolesRequest(@NotEmpty(message = "角色不能为空") Set<String> roles) {
    }

    private final AppUserAdminService userAdminService;

    @GetMapping
    public ApiResponse<PageResult<AppUserAdminService.UserView>> list(
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String role,
            @RequestParam(required = false) Boolean enabled) {
        return ApiResponse.ok(userAdminService.page(PageQuery.of(page, size), keyword, role, enabled));
    }

    @PostMapping
    public ApiResponse<AppUserAdminService.UserView> create(@RequestBody @Valid CreateUserRequest request) {
        return ApiResponse.ok(userAdminService.create(
                new AppUserAdminService.CreateCommand(request.username(), request.password(), request.roles())));
    }

    @PutMapping("/{id}/enabled")
    public ResponseEntity<ApiResponse<AppUserAdminService.UserView>> setEnabled(
            @PathVariable long id, @RequestParam boolean enabled) {
        long actorUid = currentUid();
        return userAdminService.setEnabled(id, enabled, actorUid)
                .map(view -> ResponseEntity.ok(ApiResponse.ok(view)))
                .orElseGet(() -> ResponseEntity.status(404).body(ApiResponse.error(404, "用户不存在：" + id)));
    }

    @PutMapping("/{id}/roles")
    public ResponseEntity<ApiResponse<AppUserAdminService.UserView>> setRoles(
            @PathVariable long id, @RequestBody @Valid RolesRequest request) {
        long actorUid = currentUid();
        return userAdminService.setRoles(id, request.roles(), actorUid)
                .map(view -> ResponseEntity.ok(ApiResponse.ok(view)))
                .orElseGet(() -> ResponseEntity.status(404).body(ApiResponse.error(404, "用户不存在：" + id)));
    }

    private static long currentUid() {
        UserPrincipal principal = UserContext.get();
        return principal == null ? -1L : principal.uid();
    }
}
```

`MeController.java`：

```java
package io.github.renhaowan.platform.agent.auth;

import java.util.Set;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** 当前登录用户的角色与权限：登录即可访问，供管理后台在路由切换时刷新权限快照。 */
@RestController
public class MeController {

    public record MeView(long uid, String username, Set<String> roles, Set<String> permissions) {
    }

    @GetMapping("/api/v1/me")
    public MeView me() {
        UserPrincipal principal = UserContext.get();
        return new MeView(principal.uid(), principal.username(),
                principal.roles(), principal.permissions());
    }
}
```

- [ ] **Step 5: 更新与新增测试**

`AppUserAdminServiceImplTest.java` 整文件替换为：

```java
package io.github.renhaowan.platform.agent.auth.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import io.github.renhaowan.platform.agent.auth.AppUserAdminService;
import io.github.renhaowan.platform.agent.auth.RbacAuditService;
import io.github.renhaowan.platform.agent.auth.RbacGuard;
import io.github.renhaowan.platform.agent.auth.entity.AppRole;
import io.github.renhaowan.platform.agent.auth.entity.AppUser;
import io.github.renhaowan.platform.agent.auth.entity.AppUserRole;
import io.github.renhaowan.platform.agent.auth.mapper.AppRoleMapper;
import io.github.renhaowan.platform.agent.auth.mapper.AppUserMapper;
import io.github.renhaowan.platform.agent.auth.mapper.AppUserRoleMapper;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class AppUserAdminServiceImplTest {

    @Mock
    private AppUserMapper userMapper;
    @Mock
    private AppRoleMapper roleMapper;
    @Mock
    private AppUserRoleMapper userRoleMapper;
    @Mock
    private RbacGuard rbacGuard;
    @Mock
    private RbacAuditService auditService;

    private AppUserAdminServiceImpl service() {
        return new AppUserAdminServiceImpl(userMapper, roleMapper, userRoleMapper, rbacGuard, auditService);
    }

    private static AppRole role(String code, String name) {
        AppRole role = new AppRole();
        role.setCode(code);
        role.setName(name);
        return role;
    }

    private static AppUser user(long id, String username, int status) {
        AppUser user = new AppUser();
        user.setId(id);
        user.setUsername(username);
        user.setStatus(status);
        user.setCreatedAt(LocalDateTime.now());
        return user;
    }

    private static AppUserRole binding(long userId, String roleCode) {
        AppUserRole row = new AppUserRole();
        row.setUserId(userId);
        row.setRoleCode(roleCode);
        return row;
    }

    @Test
    void createValidatesUsernameAndHashesPasswordAndBindsEveryRole() {
        when(roleMapper.selectById("STAFF")).thenReturn(role("STAFF", "员工"));
        when(roleMapper.selectById("reviewer")).thenReturn(role("reviewer", "审核员"));
        when(userMapper.selectOne(any(QueryWrapper.class))).thenReturn(null);
        when(roleMapper.selectList(any())).thenReturn(List.of(role("STAFF", "员工"), role("reviewer", "审核员")));

        AppUserAdminService.UserView view = service().create(
                new AppUserAdminService.CreateCommand("newbie", "password123", Set.of("STAFF", "reviewer")));

        ArgumentCaptor<AppUser> captor = ArgumentCaptor.forClass(AppUser.class);
        verify(userMapper).insert(captor.capture());
        assertThat(PasswordHasher.matches("password123", captor.getValue().getPasswordHash())).isTrue();
        ArgumentCaptor<AppUserRole> bindings = ArgumentCaptor.forClass(AppUserRole.class);
        verify(userRoleMapper, org.mockito.Mockito.times(2)).insert(bindings.capture());
        assertThat(bindings.getAllValues()).extracting(AppUserRole::getRoleCode)
                .containsExactlyInAnyOrder("STAFF", "reviewer");
        assertThat(view.roles()).containsExactlyInAnyOrder("STAFF", "reviewer");
        assertThat(view.roleNames()).containsExactlyInAnyOrder("员工", "审核员");
        assertThat(view.enabled()).isTrue();
        verify(auditService).record(eq("user.create"), eq("user"), any(), any(), eq(null));
    }

    @Test
    void createRejectsMissingRoleAndUnknownRole() {
        assertThatThrownBy(() -> service().create(
                new AppUserAdminService.CreateCommand("newbie", "password123", Set.of())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("至少选择一个角色");
        when(roleMapper.selectById("GHOST")).thenReturn(null);
        assertThatThrownBy(() -> service().create(
                new AppUserAdminService.CreateCommand("newbie", "password123", Set.of("GHOST"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("角色不存在");
    }

    @Test
    void createRejectsDuplicateUsernameAndBadPassword() {
        assertThatThrownBy(() -> service().create(
                new AppUserAdminService.CreateCommand("x", "password123", Set.of("STAFF"))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service().create(
                new AppUserAdminService.CreateCommand("newbie", "short", Set.of("STAFF"))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void disableRunsRbacGuardAndRecordsAudit() {
        when(userMapper.selectById(2L)).thenReturn(user(2L, "staff01", AppUser.STATUS_ENABLED));
        when(userRoleMapper.selectList(any())).thenReturn(List.of(binding(2L, "STAFF")));
        when(roleMapper.selectList(any())).thenReturn(List.of(role("STAFF", "员工")));

        Optional<AppUserAdminService.UserView> result = service().setEnabled(2L, false, 1L);

        assertThat(result).isPresent();
        assertThat(result.get().enabled()).isFalse();
        verify(rbacGuard).assertDisableKeepsManager(2L);
        verify(auditService).record(eq("user.disable"), eq("user"), eq("2"), any(), eq(null));
    }

    @Test
    void disablingSelfIsRejected() {
        when(userMapper.selectById(1L)).thenReturn(user(1L, "admin", AppUser.STATUS_ENABLED));

        assertThatThrownBy(() -> service().setEnabled(1L, false, 1L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("不能停用当前登录账号");
        verify(rbacGuard, never()).assertDisableKeepsManager(any(Long.class));
    }

    @Test
    void guardRejectionPropagatesWhenDisablingLastRbacManager() {
        when(userMapper.selectById(1L)).thenReturn(user(1L, "admin", AppUser.STATUS_ENABLED));
        doThrow(new IllegalArgumentException("至少保留一个启用的用户拥有 admin:rbac 权限"))
                .when(rbacGuard).assertDisableKeepsManager(1L);

        assertThatThrownBy(() -> service().setEnabled(1L, false, 99L))
                .isInstanceOf(IllegalArgumentException.class);
        verify(userMapper, never()).updateById(any());
    }

    @Test
    void setRolesReplacesBindingsRunsGuardAndRecordsBeforeAfterDiff() {
        when(userMapper.selectById(2L)).thenReturn(user(2L, "staff01", AppUser.STATUS_ENABLED));
        when(roleMapper.selectById("reviewer")).thenReturn(role("reviewer", "审核员"));
        when(userRoleMapper.selectList(any())).thenReturn(List.of(binding(2L, "STAFF")));
        when(roleMapper.selectList(any())).thenReturn(List.of(role("reviewer", "审核员")));

        Optional<AppUserAdminService.UserView> result = service().setRoles(2L, Set.of("reviewer"), 1L);

        assertThat(result).isPresent();
        assertThat(result.get().roles()).containsExactly("reviewer");
        verify(rbacGuard).assertRolesChangeKeepsManager(2L, Set.of("reviewer"));
        verify(userRoleMapper).delete(any());
        verify(auditService).record(eq("user.roles.update"), eq("user"), eq("2"), any(),
                org.mockito.ArgumentMatchers.contains("\"before\""));
    }

    @Test
    void setRolesRejectsSelfChangeAndUnchangedIsNoop() {
        when(userMapper.selectById(1L)).thenReturn(user(1L, "admin", AppUser.STATUS_ENABLED));
        when(roleMapper.selectById("STAFF")).thenReturn(role("STAFF", "员工"));
        when(roleMapper.selectById("reviewer")).thenReturn(role("reviewer", "审核员"));
        when(userRoleMapper.selectList(any())).thenReturn(List.of(binding(1L, "STAFF")));
        when(roleMapper.selectList(any())).thenReturn(List.of(role("STAFF", "员工"), role("reviewer", "审核员")));

        service().setRoles(1L, Set.of("STAFF"), 1L);
        verify(userRoleMapper, never()).delete(any());

        assertThatThrownBy(() -> service().setRoles(1L, Set.of("STAFF", "reviewer"), 1L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("不能修改当前登录账号的角色");
    }
}
```

`UserAdminControllerTest.java` 整文件替换为：

```java
package io.github.renhaowan.platform.agent.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.renhaowan.platform.common.ApiResponse;
import io.github.renhaowan.platform.common.PageQuery;
import io.github.renhaowan.platform.common.PageResult;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

class UserAdminControllerTest {

    private final AppUserAdminService service = mock(AppUserAdminService.class);
    private final UserAdminController controller = new UserAdminController(service);

    @AfterEach
    void clearContext() {
        UserContext.clear();
    }

    private static AppUserAdminService.UserView view(long id, Set<String> roles, boolean enabled) {
        return new AppUserAdminService.UserView(id, "user" + id, roles, roles, enabled, LocalDateTime.now());
    }

    @Test
    void listPassesPageAndFiltersAndCreateDelegatesRoles() {
        AppUserAdminService.UserView v = view(3L, Set.of("STAFF", "reviewer"), true);
        PageQuery page = PageQuery.of(2, 20);
        when(service.page(page, "new", "STAFF", true)).thenReturn(PageResult.of(List.of(v), 21, page));
        when(service.create(any())).thenReturn(v);

        ApiResponse<PageResult<AppUserAdminService.UserView>> listed =
                controller.list(2, 20, "new", "STAFF", true);
        assertThat(listed.data().items()).containsExactly(v);
        verify(service).page(page, "new", "STAFF", true);

        assertThat(controller.create(new UserAdminController.CreateUserRequest(
                "newbie", "password123", Set.of("STAFF", "reviewer"))).data()).isEqualTo(v);
        verify(service).create(new AppUserAdminService.CreateCommand(
                "newbie", "password123", Set.of("STAFF", "reviewer")));
    }

    @Test
    void mutationsUseCurrentUserAsActorAnd404WhenMissing() {
        UserContext.set(new UserPrincipal(1L, "admin", Set.of("admin"), Set.of("*")));
        AppUserAdminService.UserView v = view(2L, Set.of("STAFF"), false);
        when(service.setEnabled(2L, false, 1L)).thenReturn(Optional.of(v));
        when(service.setRoles(2L, Set.of("reviewer"), 1L)).thenReturn(Optional.empty());

        ResponseEntity<ApiResponse<AppUserAdminService.UserView>> enabled = controller.setEnabled(2L, false);
        assertThat(enabled.getStatusCode().value()).isEqualTo(200);
        assertThat(enabled.getBody().data().enabled()).isFalse();

        ResponseEntity<ApiResponse<AppUserAdminService.UserView>> missing = controller.setRoles(
                2L, new UserAdminController.RolesRequest(Set.of("reviewer")));
        assertThat(missing.getStatusCode().value()).isEqualTo(404);
        verify(service).setRoles(eq(2L), eq(Set.of("reviewer")), eq(1L));
    }
}
```

`MeControllerTest.java`：

```java
package io.github.renhaowan.platform.agent.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class MeControllerTest {

    @AfterEach
    void clear() {
        UserContext.clear();
    }

    @Test
    void returnsCurrentPrincipalIdentityAndPermissions() {
        UserContext.set(new UserPrincipal(7L, "zhang", Set.of("STAFF"), Set.of("booking:list")));

        MeController.MeView view = new MeController().me();

        assertThat(view.uid()).isEqualTo(7L);
        assertThat(view.username()).isEqualTo("zhang");
        assertThat(view.roles()).containsExactly("STAFF");
        assertThat(view.permissions()).containsExactly("booking:list");
    }
}
```

- [ ] **Step 6: 跑相关测试并全量测试**

Run: `mvn test -Dtest=RbacGuardTest,AppUserAdminServiceImplTest,UserAdminControllerTest,MeControllerTest`
Expected: BUILD SUCCESS。
Then: `mvn test`
Expected: BUILD SUCCESS（如 `ToolAccessServiceTest` 等仍传 `new UserPrincipal(uid, "STAFF", ...)` 已由便捷构造器兼容；若哪个测试引用了已删除的 `RbacService.ADMIN_*`/`knownPermissions()`，按新接口更新）。

- [ ] **Step 7: 提交**

```bash
git add src/main/java/io/github/renhaowan/platform/agent/auth src/test/java/io/github/renhaowan/platform/agent/auth
git commit -m "feat(rbac): 用户支持多角色并按权限保护最后的权限管理者"
```

---

### Task 7: 前端认证 store、权限刷新与路由/菜单权限码

**Files:**
- Modify: `agent-platform-admin-ui/src/stores/auth.js`
- Modify: `agent-platform-admin-ui/src/router.js`
- Modify: `agent-platform-admin-ui/src/components/NavMenu.vue`
- Modify: `agent-platform-admin-ui/src/layout/AdminLayout.vue`
- Modify: `agent-platform-admin-ui/src/views/LoginView.vue`

**Interfaces:**
- Consumes: Task 3 的登录响应 `{token, roles, permissions}`，Task 6 的 `GET /api/v1/me → {uid, username, roles, permissions}`。
- Produces: `auth.roles : string[]`、`setAuth({token,name,roles,permissions})`、`hasPerm(permission)`（支持 `*` 与 `前缀:*`）、`hasAnyPerm(permissions)`；路由 meta `perm` 使用新权限码（`admin:users`、`admin:models` 等）。

- [ ] **Step 1: 改 stores/auth.js**

整文件替换为：

```js
import { reactive } from 'vue'

const TOKEN_KEY = 'idt_admin_token'
const NAME_KEY = 'idt_admin_name'
const ROLES_KEY = 'idt_admin_roles'
const PERM_KEY = 'idt_admin_permissions'

/** 当前标签页正在查看的调试会话；随登录态一起清理，避免切换账号后沿用上一个账号的会话 */
export const CHAT_SESSION_KEY = 'idt_admin_chat_session'

function readList(key) {
  try {
    const parsed = JSON.parse(sessionStorage.getItem(key) || '[]')
    return Array.isArray(parsed) ? parsed : []
  } catch (_) {
    return []
  }
}

export const auth = reactive({
  token: sessionStorage.getItem(TOKEN_KEY) || '',
  name: sessionStorage.getItem(NAME_KEY) || '',
  roles: readList(ROLES_KEY),
  permissions: readList(PERM_KEY)
})

export function setAuth({ token, name, roles, permissions }) {
  auth.token = token || ''
  auth.name = name || ''
  auth.roles = Array.isArray(roles) ? roles : []
  auth.permissions = Array.isArray(permissions) ? permissions : []
  sessionStorage.setItem(TOKEN_KEY, auth.token)
  sessionStorage.setItem(NAME_KEY, auth.name)
  sessionStorage.setItem(ROLES_KEY, JSON.stringify(auth.roles))
  sessionStorage.setItem(PERM_KEY, JSON.stringify(auth.permissions))
}

export function clearAuth() {
  auth.token = ''
  auth.name = ''
  auth.roles = []
  auth.permissions = []
  sessionStorage.removeItem(TOKEN_KEY)
  sessionStorage.removeItem(NAME_KEY)
  sessionStorage.removeItem(ROLES_KEY)
  sessionStorage.removeItem(PERM_KEY)
  sessionStorage.removeItem(CHAT_SESSION_KEY)
}

function permMatches(granted, required) {
  if (!granted || !required) return false
  if (granted === '*' || granted === required) return true
  return granted.endsWith(':*') && required.startsWith(granted.slice(0, -1))
}

export function hasPerm(permission) {
  return auth.permissions.some(p => permMatches(p, permission))
}

export function hasAnyPerm(permissions) {
  return (permissions || []).some(p => hasPerm(p))
}
```

（`isAdmin` 已无使用方，删除；若构建报某处引用，改为 `hasAnyPerm` 对应权限码。）

- [ ] **Step 2: 改 router.js（权限码 + 路由切换刷新权限）**

`meta.perm` 映射改为：

```js
      { path: 'chat', component: ChatView, meta: { title: '对话调试' } },
      { path: 'users', component: UsersView, meta: { title: '用户管理', perm: 'admin:users' } },
      { path: 'rbac', component: RbacView, meta: { title: '角色权限', perm: 'admin:rbac' } },
      { path: 'mappings', component: MappingsView, meta: { title: '业务系统映射', perm: 'admin:mappings' } },
      { path: 'identities', component: IdentitiesView, meta: { title: '入站身份绑定', perm: 'admin:identities' } },
      { path: 'user-tokens', component: UserTokensView, meta: { title: '个人令牌绑定', perm: 'admin:user-tokens' } },
      { path: 'clients', component: ClientsView, meta: { title: '调用方', perm: 'admin:clients' } },
      { path: 'sources', component: SourcesView, meta: { title: '契约来源', perm: 'admin:sources' } },
      { path: 'tools', component: ToolsView, meta: { title: '工具目录', perm: 'admin:tools' } },
      { path: 'models', component: ModelsView, meta: { title: '模型配置', perm: 'admin:models' } }
```

`beforeEach` 替换为：

```js
router.beforeEach(async to => {
  if (to.meta.public) {
    return true
  }
  if (!auth.token) {
    return { path: '/login', query: { redirect: to.fullPath } }
  }
  try {
    const me = await request('/api/v1/me')
    setAuth({
      token: auth.token,
      name: me.username || auth.name,
      roles: me.roles || [],
      permissions: me.permissions || []
    })
  } catch (_) {
    if (!auth.token) {
      return { path: '/login', query: { redirect: to.fullPath } }
    }
  }
  if (to.meta.perm && !hasPerm(to.meta.perm)) {
    return '/chat'
  }
  return true
})
```

顶部 import 调整为 `import { auth, clearAuth, hasPerm, setAuth } from './stores/auth'` 与 `import { request } from './api/http'`（若 `clearAuth` 未用到则不加；注意 `router.js` 原本只被 `http.js` 引入，而 `http.js` 现在被 `router.js` 引入——ES module 循环调用只发生在运行时回调里，`request` 调用时机晚于模块初始化，安全）。

- [ ] **Step 3: 改 NavMenu.vue 权限码**

`allGroups` 改为：

```js
const allGroups = [
  {
    label: '工作台',
    items: [
      { to: '/chat', label: '对话调试', icon: ChatDotRound }
    ]
  },
  {
    label: '接入治理',
    items: [
      { to: '/sources', label: '契约来源', icon: Connection, perm: 'admin:sources' },
      { to: '/tools', label: '工具目录', icon: Tools, perm: 'admin:tools' },
      { to: '/mappings', label: '业务系统映射', icon: Share, perm: 'admin:mappings' },
      { to: '/identities', label: '入站身份绑定', icon: Postcard, perm: 'admin:identities' },
      { to: '/user-tokens', label: '个人令牌绑定', icon: Key, perm: 'admin:user-tokens' },
      { to: '/clients', label: '调用方', icon: Monitor, perm: 'admin:clients' },
      { to: '/models', label: '模型配置', icon: Cpu, perm: 'admin:models' }
    ]
  },
  {
    label: '账号与权限',
    items: [
      { to: '/users', label: '用户管理', icon: User, perm: 'admin:users' },
      { to: '/rbac', label: '角色权限', icon: Lock, perm: 'admin:rbac' }
    ]
  }
]
```

- [ ] **Step 4: 改 AdminLayout.vue 与 LoginView.vue**

`AdminLayout.vue` 中 `roleLabel` 改为：

```js
const roleLabel = computed(() => {
  const names = (auth.roles || []).map(r => ROLE_LABELS[r] || r)
  return names.length ? names.join('、') : '—'
})
```

（`ROLE_LABELS` 保留 `{ ADMIN: '管理员', STAFF: '员工' }`，其余角色显示编码。）

`LoginView.vue` 中 `setAuth` 调用改为：

```js
    setAuth({
      token: result.token,
      name: form.username.trim(),
      roles: result.roles,
      permissions: result.permissions
    })
```

- [ ] **Step 5: 构建检查**

Run（`agent-platform-admin-ui` 目录下）: `npm run build`
Expected: 构建成功。
Run: `grep -rn "admin:console\|admin:source'\|admin:tool'\|auth.role\b" src || true`
Expected: 无输出（`admin:source`/`admin:tool` 旧码已换成复数新码，`auth.role` 单值已换成 `auth.roles`；`RbacView.vue`、`UsersView.vue`、`IdentitiesView.vue` 在 Task 8 改，此时 grep 命中它们属预期，先只确认 `stores/`、`router.js`、`NavMenu.vue`、`AdminLayout.vue`、`LoginView.vue`、`http.js` 无旧码）。

- [ ] **Step 6: 提交（在 `agent-platform-admin-ui` 仓库）**

```bash
git add src/stores/auth.js src/router.js src/components/NavMenu.vue src/layout/AdminLayout.vue src/views/LoginView.vue
git commit -m "feat(rbac): 管理后台权限码切换为拆分后的平台权限并刷新权限快照"
```

---

### Task 8: 前端角色权限页、用户管理页与身份页适配

**Files:**
- Modify: `agent-platform-admin-ui/src/views/RbacView.vue`（重写）
- Modify: `agent-platform-admin-ui/src/views/UsersView.vue`
- Modify: `agent-platform-admin-ui/src/views/IdentitiesView.vue`

**Interfaces:**
- Consumes: `GET /admin/rbac/roles`（RoleView: code,name,description,builtin,permissions,userCount）、`POST/PUT/DELETE /admin/rbac/roles`、`GET /admin/rbac/permissions`（PermissionCatalogView: `{groups:[{key,title,sourceKey,permissions:[{code,name,description,source,referencedByTools,stale}]}]}`）、`GET /admin/rbac/audit?page=&size=`（AuditView）、`PUT /admin/users/{id}/roles {roles:[...]}`、`POST /admin/users {username,password,roles:[...]}`、`GET /admin/users → UserView.roles / roleNames`。
- Produces: 管理后台页面可用的角色管理、分组权限目录、审计页签、多角色用户管理。

- [ ] **Step 1: 重写 RbacView.vue**

整文件替换为：

```vue
<template>
  <div class="page-card">
    <div class="page-head">
      <div>
        <h1>角色权限</h1>
        <div class="sub">角色与权限按目录分组展示；保存后下一个请求生效。权限码支持 * 与前缀通配（如 booking:*）。</div>
      </div>
      <div>
        <el-button @click="load">刷新</el-button>
        <el-button v-if="activeTab === 'roles'" type="primary" @click="openCreateRole">新建角色</el-button>
      </div>
    </div>

    <el-alert v-if="loadError" :title="loadError" type="error" show-icon :closable="false" style="margin-bottom:12px" />

    <el-tabs v-model="activeTab">
      <el-tab-pane label="角色与权限" name="roles">
        <div v-loading="loading" class="role-grid">
          <div v-for="role in roles" :key="role.code" class="role-card">
            <div class="role-head">
              <div>
                <b class="role-name">{{ role.name }}</b>
                <span class="role-code mono" style="margin-left:6px">{{ role.code }}</span>
                <el-tag v-if="role.builtin" size="small" type="info" style="margin-left:6px">内置</el-tag>
                <span class="hint" style="margin-left:8px">{{ role.userCount }} 位用户</span>
              </div>
              <div>
                <el-button v-if="!role.builtin" size="small" @click="openEditRole(role)">编辑</el-button>
                <el-button v-if="!role.builtin" size="small" type="danger" plain @click="removeRole(role)">删除</el-button>
                <el-button type="primary" size="small" :loading="saving[role.code]"
                           :disabled="!dirty(role)" @click="save(role.code)">保存</el-button>
              </div>
            </div>
            <div v-if="role.description" class="hint" style="margin-bottom:10px">{{ role.description }}</div>

            <div v-for="group in catalogGroups" :key="group.key" class="perm-group-wrap">
              <div class="perm-group-title">
                {{ group.title }}
                <el-tag v-if="group.key === 'stale'" size="small" type="warning" effect="plain">已失效</el-tag>
              </div>
              <el-checkbox-group v-model="draft[role.code]" class="perm-group">
                <el-checkbox v-for="item in group.permissions" :key="item.code" :value="item.code">
                  <span class="mono">{{ item.code }}</span>
                  <span v-if="item.name" class="hint" style="margin-left:4px">（{{ item.name }}）</span>
                  <span v-if="item.referencedByTools" class="hint" style="margin-left:4px">
                    · {{ item.referencedByTools }} 个工具引用
                  </span>
                </el-checkbox>
              </el-checkbox-group>
            </div>

            <div class="add-row">
              <el-input v-model="custom[role.code]" size="small" placeholder="追加自定义权限码，如 booking:list"
                        @keyup.enter="addCustom(role.code)" />
              <el-button size="small" @click="addCustom(role.code)">追加</el-button>
            </div>
            <div v-if="extraCodes(role.code).length" class="hint" style="margin-top:8px">
              目录外权限：{{ extraCodes(role.code).join('、') }}
            </div>
          </div>
        </div>
      </el-tab-pane>

      <el-tab-pane v-if="hasPerm('admin:audit')" label="审计日志" name="audit">
        <div class="toolbar">
          <span class="hint">共 {{ auditTotal }} 条变更记录</span>
        </div>
        <el-table v-loading="auditLoading" :data="auditRows" empty-text="暂无审计记录">
          <el-table-column label="时间" width="170">
            <template #default="{ row }">{{ formatWhen(row.createdAt) }}</template>
          </el-table-column>
          <el-table-column prop="actorUsername" label="操作人" width="120" />
          <el-table-column prop="action" label="动作" width="190">
            <template #default="{ row }"><span class="mono">{{ row.action }}</span></template>
          </el-table-column>
          <el-table-column prop="summary" label="摘要" min-width="240" />
          <el-table-column prop="detail" label="详情" min-width="200" show-overflow-tooltip />
        </el-table>
        <div class="table-foot">
          <el-pagination
            v-if="auditTotal > 0"
            :current-page="auditPage"
            :page-size="auditSize"
            :page-sizes="[10, 20, 50]"
            :total="auditTotal"
            layout="total, sizes, prev, pager, next"
            @current-change="p => { auditPage = p; loadAudit() }"
            @size-change="s => { auditSize = s; auditPage = 1; loadAudit() }"
          />
        </div>
      </el-tab-pane>
    </el-tabs>

    <el-dialog v-model="roleDialog.open" :title="roleDialog.editing ? '编辑角色' : '新建角色'" width="460px">
      <el-form label-width="84px">
        <el-form-item label="角色编码" required>
          <el-input v-model="roleDialog.code" :disabled="roleDialog.editing"
                    placeholder="2-32 位字母/数字/下划线/连字符，字母开头" />
        </el-form-item>
        <el-form-item label="角色名称" required>
          <el-input v-model="roleDialog.name" placeholder="例如：报销审核员" />
        </el-form-item>
        <el-form-item label="描述">
          <el-input v-model="roleDialog.description" type="textarea" :rows="2" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="roleDialog.open = false">取消</el-button>
        <el-button type="primary" :loading="roleDialog.submitting" @click="submitRoleDialog">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { request, formatWhen } from '../api/http'
import { hasPerm } from '../stores/auth'

const roles = ref([])
const catalogGroups = ref([])
const loading = ref(false)
const loadError = ref('')
const draft = reactive({})
const original = reactive({})
const saving = reactive({})
const custom = reactive({})
const activeTab = ref('roles')

const auditRows = ref([])
const auditTotal = ref(0)
const auditPage = ref(1)
const auditSize = ref(20)
const auditLoading = ref(false)

const roleDialog = reactive({ open: false, editing: false, code: '', name: '', description: '', submitting: false })

const knownCodes = computed(() => new Set(
  catalogGroups.value.flatMap(g => g.permissions.map(p => p.code))
))

function dirty(code) {
  const a = [...(draft[code] || [])].sort().join('|')
  const b = [...(original[code] || [])].sort().join('|')
  return a !== b
}

function extraCodes(code) {
  return (draft[code] || []).filter(p => !knownCodes.value.has(p))
}

function addCustom(code) {
  const value = (custom[code] || '').trim()
  if (!value) return
  if (!draft[code]) draft[code] = []
  if (!draft[code].includes(value)) draft[code].push(value)
  custom[code] = ''
}

async function load() {
  loading.value = true
  loadError.value = ''
  try {
    const [roleList, catalog] = await Promise.all([
      request('/admin/rbac/roles'),
      request('/admin/rbac/permissions')
    ])
    roles.value = roleList || []
    catalogGroups.value = catalog?.groups || []
    for (const role of roles.value) {
      const perms = Array.isArray(role.permissions) ? [...role.permissions] : []
      draft[role.code] = perms
      original[role.code] = [...perms]
      custom[role.code] = ''
    }
  } catch (e) {
    loadError.value = e.message || '加载 RBAC 失败'
  } finally {
    loading.value = false
  }
}

async function loadAudit() {
  auditLoading.value = true
  try {
    const data = await request(`/admin/rbac/audit?page=${auditPage.value}&size=${auditSize.value}`)
    auditRows.value = data?.items || []
    auditTotal.value = data?.total || 0
  } catch (e) {
    ElMessage.error(e.message || '加载审计日志失败')
  } finally {
    auditLoading.value = false
  }
}

async function save(code) {
  saving[code] = true
  try {
    await request(`/admin/rbac/roles/${encodeURIComponent(code)}/permissions`, {
      method: 'PUT',
      body: { permissions: draft[code] || [] }
    })
    original[code] = [...(draft[code] || [])]
    ElMessage.success('权限已保存')
    await load()
  } catch (e) {
    ElMessage.error(e.message || '保存失败')
  } finally {
    saving[code] = false
  }
}

function openCreateRole() {
  roleDialog.editing = false
  roleDialog.code = ''
  roleDialog.name = ''
  roleDialog.description = ''
  roleDialog.open = true
}

function openEditRole(role) {
  roleDialog.editing = true
  roleDialog.code = role.code
  roleDialog.name = role.name
  roleDialog.description = role.description || ''
  roleDialog.open = true
}

async function submitRoleDialog() {
  roleDialog.submitting = true
  try {
    if (roleDialog.editing) {
      await request(`/admin/rbac/roles/${encodeURIComponent(roleDialog.code)}`, {
        method: 'PUT',
        body: { name: roleDialog.name.trim(), description: roleDialog.description }
      })
      ElMessage.success('角色已更新')
    } else {
      await request('/admin/rbac/roles', {
        method: 'POST',
        body: { code: roleDialog.code.trim(), name: roleDialog.name.trim(), description: roleDialog.description }
      })
      ElMessage.success('角色已创建')
    }
    roleDialog.open = false
    await load()
  } catch (e) {
    ElMessage.error(e.message || '保存角色失败')
  } finally {
    roleDialog.submitting = false
  }
}

async function removeRole(role) {
  try {
    await ElMessageBox.confirm(`确认删除角色「${role.name}」？该角色未被任何用户使用时才可删除。`, '删除角色', {
      type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消'
    })
  } catch (_) {
    return
  }
  try {
    await request(`/admin/rbac/roles/${encodeURIComponent(role.code)}`, { method: 'DELETE' })
    ElMessage.success('角色已删除')
    await load()
  } catch (e) {
    ElMessage.error(e.message || '删除角色失败')
  }
}

onMounted(async () => {
  await load()
  if (hasPerm('admin:audit')) await loadAudit()
})
</script>
```

说明：样式类 `perm-group-wrap`、`perm-group-title` 若现有 `<style>` 没有，补最小样式（`.perm-group-wrap { margin-bottom: 10px; } .perm-group-title { font-size: 12px; color: var(--el-text-color-secondary); margin-bottom: 4px; }`），原有 `role-grid/role-card/role-head/perm-group/add-row` 样式保留；`loadError` 声明已在上方脚本里为 `ref('')`。

- [ ] **Step 2: 改 UsersView.vue 为多角色**

模板改动：
- 角色列：

```vue
      <el-table-column v-if="visible.role" label="角色" min-width="240">
        <template #default="{ row }">
          <el-select :model-value="row.roles" multiple collapse-tags size="small" style="width:220px"
                     @change="val => changeRoles(row, val)">
            <el-option v-for="r in roleOptions" :key="r.code" :label="r.name" :value="r.code" />
          </el-select>
        </template>
      </el-table-column>
```

- 新建用户对话框：

```vue
        <el-form-item label="角色" required>
          <el-select v-model="create.roles" multiple style="width:100%">
            <el-option v-for="r in roleOptions" :key="r.code" :label="r.name" :value="r.code" />
          </el-select>
        </el-form-item>
```

脚本改动：
- `create` 初值改为 `reactive({ open: false, username: '', password: '', roles: ['STAFF'], submitting: false })`。
- `loadRoles()` 直接 `roles.value = await request('/admin/rbac/roles')`，`roleOptions.value = roles.value.map(r => ({ code: r.code, name: r.name }))`；catch 兜底保留 `[{ code: 'ADMIN', name: '管理员' }, { code: 'STAFF', name: '员工' }]`；默认选中：`if (!create.roles.some(code => roleOptions.value.some(r => r.code === code))) create.roles = [roleOptions.value[roleOptions.value.length - 1]?.code || 'STAFF']`。
- `submitCreate` 请求体改为 `body: { username: create.username.trim(), password: create.password, roles: create.roles }`，并在发送前校验 `if (!create.roles.length) return ElMessage.warning('请至少选择一个角色')`。
- `changeRole` 改为 `changeRoles(row, roles)`：

```js
async function changeRoles(row, roles) {
  if (!roles || !roles.length) {
    ElMessage.warning('至少保留一个角色')
    return
  }
  const same = [...(row.roles || [])].sort().join('|') === [...roles].sort().join('|')
  if (same) return
  const names = roles.map(code => (roleOptions.value.find(r => r.code === code) || {}).name || code)
  try {
    await ElMessageBox.confirm(`确认把「${row.username}」的角色改为「${names.join('、')}」？`, '修改角色', {
      type: 'warning', confirmButtonText: '确认修改', cancelButtonText: '取消'
    })
  } catch (_) {
    return
  }
  row._busy = true
  try {
    await request(`/admin/users/${row.id}/roles`, { method: 'PUT', body: { roles } })
    ElMessage.success('角色已更新')
    await load()
  } catch (e) {
    ElMessage.error(e.message || '修改角色失败')
  } finally {
    row._busy = false
  }
}
```

- `onMounted` 改为始终 `await loadRoles()`（后端 `GET /admin/rbac/roles` 允许 `admin:users` 或 `admin:rbac`），再 `await load()`。
- 页面底部提示文案改为「服务端保护：不能停用自己、不能修改自己的角色，且始终保持至少一个启用且拥有 admin:rbac 权限的用户。」
- 若原文件 import 了 `hasPerm` 且不再使用，移除该 import。

- [ ] **Step 3: 改 IdentitiesView.vue 的角色显示**

`<el-option ... :label="\`#${u.id} ${u.username}（${roleLabel(u.role)}...\`">` 改为基于 `u.roles`/`u.roleNames`：

```js
function roleLabel(user) {
  const names = (user.roleNames && user.roleNames.length ? user.roleNames : (user.roles || []))
  return names.length ? names.join('、') : '—'
}
```

模板中 `:label="\`#${u.id} ${u.username}（${roleLabel(u)}${u.enabled ? '' : '，已停用'}）\`"`。若 `ROLE_LABELS` 无其它引用可删除。

- [ ] **Step 4: 构建检查**

Run（`agent-platform-admin-ui` 目录下）: `npm run build`
Expected: 构建成功。
Run: `grep -rn "admin:console\|admin:source'\|admin:tool'\|auth\.role\b\|\.role\b" src || true`
Expected: 无命中旧权限码与单值 `auth.role`（`ChatView` 里消息 `m.role`、`roleLabel` 等业务字段除外）。

- [ ] **Step 5: 提交（在 `agent-platform-admin-ui` 仓库）**

```bash
git add src/views/RbacView.vue src/views/UsersView.vue src/views/IdentitiesView.vue
git commit -m "feat(rbac): 角色权限页支持角色管理与分组权限目录并适配用户多角色"
```

---

### Task 9: 文档同步与最终验证

**Files:**
- Modify: `agent-platform/docs/architecture/ARCHITECTURE.md`（§4 三道闸门 / 鉴权通道 / 状态位置中的 RBAC 描述）
- Modify: `agent-platform/docs/decisions/10-身份型JWT与RBAC.md`（标注部分被取代）
- Modify: `C:\Users\Lenovo\.claude\projects\D--projects-agent-platform-workspace\memory\project-agent-platform.md`（若其中描述了单角色/RBAC 现状——注意：按记忆规范，先读再改）
- Modify（工作区级，不属于任何仓库）：`D:\projects\agent-platform-workspace\CLAUDE.md` 的 RBAC/管理后台相关描述

**Interfaces:**
- Consumes: 前面全部任务完成的结果。

- [ ] **Step 1: 同步 ARCHITECTURE.md**

先读 `agent-platform/docs/architecture/ARCHITECTURE.md` 中「三道权限闸门」「鉴权通道」「状态存放位置」相关行，按以下事实改写（只改相关段落）：
- 管理端鉴权由 `AuthInterceptor` 按 `@RequiresPermission` 声明校验（默认所有 `/api/**`、`/admin/**` 需登录，`@Anonymous` 例外；`/admin` 漏标注解启动失败）；不再写「按 URI 映射权限码」。
- 权限码：平台 10 个 `admin:*` 登记在 `PlatformPermission`；业务权限来自工具契约/治理配置；`*` 与 `前缀:*` 通配。
- 角色模型：`app_user_role` 多角色 + 自定义角色 CRUD；权限目录 + 审计日志 `rbac_audit_log`。

- [ ] **Step 2: 同步决策 10**

在 `docs/decisions/10-身份型JWT与RBAC.md` 顶部标题下加一行状态说明：

```markdown
> 2026-12-21 更新：单角色（`app_user.role`）、不做角色 CRUD、管理端按 URL 前缀映射权限码这几项已被 `docs/superpowers/specs/2026-12-21-rbac-refactor-design.md` 取代；"JWT 只承载身份（uid + cid）、角色与权限每请求回库加载"继续有效，现为多角色（`app_user_role`）+ 前缀通配 + 注解声明式鉴权。
```

- [ ] **Step 3: 同步工作区 CLAUDE.md 与记忆**

- 在 `D:\projects\agent-platform-workspace\CLAUDE.md` 中搜索 `RBAC`、`app_user.role`、`admin:console`、`x-required-permission` 相关句子，把「单角色」「按 URI 映射权限码」「admin:console」等描述更新为本次重构后的事实（`app_user_role` 多角色、自定义角色、`PlatformPermission` 10 项、`@RequiresPermission`/`@Anonymous`、审计）。
- 处理 agent memory：读取 `C:\Users\Lenovo\.claude\projects\D--projects-agent-platform-workspace\memory\project-agent-platform.md`，若提及 RBAC 现状，更新为新事实（不要写代码级细节）。

- [ ] **Step 4: 最终全量验证**

Run（`agent-platform`）: `mvn test`
Expected: BUILD SUCCESS，全部测试通过。
Run（`agent-platform-admin-ui`）: `npm run build`
Expected:  build 成功。
Run（`agent-platform`）: `grep -rn "admin:console\|JwtAuthFilter\|app_user\.role\|user.getRole()\|setRole(" src/main/java src/main/resources || true`
Expected: 无输出。
Run（`agent-platform-admin-ui`）: `grep -rn "admin:console\|admin:source'\|admin:tool'\|auth\.role\b" src || true`
Expected: 无输出。

可选端到端冒烟（本地已起 PostgreSQL 与平台时；不必作为提交门槛）：起 `agent-platform` 后登录管理后台，验证
- `staff01` 访问 `/admin/users` 被 403；管理员在「角色权限」新建自定义角色并授予 `admin:users`，把某用户绑定后用该用户登录，可访问用户管理但访问「角色权限」被 403；
- 「角色权限」页角色可新建/编辑/删除，权限按平台管理/业务来源/已失效分组显示；
- 「用户管理」可多角色分配；停用/降角色导致无 `admin:rbac` 用户时接口返回 400；
- 「审计日志」页签能看到上述变更记录（操作人为当前管理员）。

- [ ] **Step 5: 提交文档（agent-platform 仓库）**

```bash
git add docs/architecture docs/decisions
git commit -m "docs(rbac): 同步注解式鉴权、多角色与权限目录说明"
```

---

## Self-Review 记录

- **Spec 覆盖**：数据模型（Task 3）、权限码与目录（Task 1/2/5）、鉴权注解与默认拒绝/启动校验（Task 4）、角色 CRUD + 审计（Task 5）、用户多角色 + 权限管理者保护 + `/api/v1/me`（Task 6）、前端 store/路由/菜单（Task 7）、前端 RbacView/UsersView/IdentitiesView（Task 8）、文档与验收（Task 9）。「已失效权限码标记」在 `permissionCatalog()`（Task 5）与 `RbacView` stale 分组（Task 8）。
- **命名一致性**：`RbacAuditService.diff`、`PermissionCatalogView.groups`、`RoleView.userCount`、`UserView.roles/roleNames`、`AppUserAdminService.setRoles`、`RbacGuard.assertDisableKeepsManager/assertRolesChangeKeepsManager`、`AuthInterceptor.HEADER_AUTHORIZATION/BEARER_PREFIX` 在各 Task 前后一致。
- **已知需实现时以源码为准的细节**：`ToolDefinition.effectiveRequiredPermission()` 的字段来源（Task 5 测试 helper）、`RbacSeederTest` 的 stub 组合、现有 `RbacView.vue` 的样式类名（保留原样式，仅新增两条分组样式）。
