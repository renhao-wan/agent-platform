# 设计模式与 Spring 装配总览

> 2026-12-22，2026-12-23 补充工具选择层与内置工具。本文记录当前后端（`agent-platform`）实际采用的设计模式和 Spring 特性边界。设计模式不是目标：只有能减少散落分支、明确扩展点、隔离变化或收口事务/事件时机时才引入；不为了凑齐 GoF 23 种模式而套模板。

## 1. 先看业务：平台里有哪些角色

外部用户、管理员、飞书私聊和第三方调用方进入平台后，大致经过四段：

```
调用方 / 浏览器管理后台 / 飞书机器人
        │ 通过身份提供方与调用方策略确认“谁在调用”
        ▼
ChatTurnService → AgentRunner（ReAct 循环）
        │ 规划、确认、执行工具、回填观察
        ▼
ToolAccessService（闸门 2）→ 出站身份策略 → GenericHttpForwarder
        │ 按来源选择连接凭证或用户个人令牌
        ▼
业务系统（OpenAPI 服务）
```

平台内有两类“变化点”：**接入侧**（调用方认证方式、身份提供方）和**转发侧**（来源连接凭证、出站身份、业务系统契约）。模式主要围绕这两类变化点，以及“事务内业务变更提交后刷新缓存”这一跨切面需求展开。

## 2. Spring 如何装配

### 2.1 IoC 与依赖注入

- **策略实现由 Spring 收集**：`AuthStrategyRegistry`、`CallerAuthStrategyRegistry`、`OutboundIdentityStrategyRegistry` 通过构造器注入 `List<...>` 自动注册；`IdentityProviderRegistry`、`AgentConfig` 也通过注入的提供方/工厂列表装配，不再写字符串 `switch` 或通过 `new` 拼接扩展点。
- **门面 Bean 保持接口稳定**：`UserTokenServiceImpl`、`SourceRegistryServiceImpl` 只做委托，实际用例由 `@Service` / `@Component` 子服务承担；`FeishuMessageHandler` 注入 `FeishuApi`、去重器、限流器、卡片服务与统一对话调度 `ChatTurnService`。
- **构造器注入与不可变依赖**：业务类使用 `private final` + 构造器注入或 `@RequiredArgsConstructor`，避免字段注入和静态单例；Spring Bean 默认单例，进程内确认项、限流窗口等运行态仍显式标注单实例假设。
- **配置与条件装配**：`@ConfigurationProperties` + `@ConfigurationPropertiesScan` 绑定 `platform.agent`、`platform.gateway`、`platform.feishu`、`platform.user-token` 等配置；`@Conditional(FeishuConfiguredCondition.class)` 控制飞书门面组件（含去重器与限流器）是否装配；`@ConditionalOnProperty` 控制启动对账、配置种子、凭证维护任务；`@Order` 控制启动顺序，`@PreDestroy` 关闭线程池/调度器。

### 2.2 AOP 与事务边界

- 多步写操作使用 `@Transactional`：来源新建/编辑/下线（`SourceCommandService`）、个人令牌绑定码消费与令牌保存（`UserTokenStore.replaceBindCode` / `commitBoundToken`）、OAuth 发起（`UserTokenOAuthService.startOAuth`），以及原有 RBAC/用户/密码/工具注册事务。
- **外部网络调用不放进数据库事务**：个人令牌粘贴校验、OAuth 换取令牌和向业务系统校验令牌都在事务外完成；校验通过后只把“消费一次性绑定码 + 保存加密令牌”放进 `commitBoundToken` 的短事务，失败时两者一起回滚。
- 没有为了“用 AOP”而写大量自定义 `@Aspect`：认证由 `AuthInterceptor` / `@RequiresPermission` 声明式守卫完成，指标由 Micrometer 显式打点，权限审计由服务显式写入 `rbac_audit_log`，这些在当前代码量下比隐式切面更直观。

### 2.3 Spring 事件与提交时机

平台用 `ApplicationEventPublisher` 发布两类领域事件：

- `ToolCatalogChangedEvent` → `DynamicToolRegistryImpl.onCatalogChanged` 重拉工具清单；
- `SourceCredentialChangedEvent` → `DynamicTokenCache.onCredentialChanged` 让动态令牌缓存立即失效。

两个监听器都使用：

```java
@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
```

事务内变更在提交后刷新，避免回滚后误清缓存；配置种子、定时契约对账、管理端手工触发等**没有事务的发布路径**由 `fallbackExecution = true` 立即执行，不会因为事务监听而漏掉事件。

## 3. 实际使用的设计模式

| 模式 | 位置 | 解决的业务/技术问题 | 说明 |
|---|---|---|---|
| Strategy（策略） | `CallerAuthStrategy`（账号登录 / 飞书事件 / 调用方密钥）、`IdentityProvider`（local / feishu）、`AuthStrategy`（none / static-header / form-login-token / per-user-token）、`OutboundIdentityStrategy`（代表用户头 / 共享服务账号 / 每用户令牌）、`ToolSelector`、`ToolSelectionStrategy`（`LexicalToolSelector` 等词面/按需选择） | 把认证方式、身份来源、凭证形态、出站身份、业务工具路由和按需选择的变化关在各自实现里 | 策略自己负责配置归一与校验；调用点只依赖接口，不比较业务字符串 |
| Registry（注册表） | `CallerAuthStrategyRegistry`、`IdentityProviderRegistry`、`AuthStrategyRegistry`、`OutboundIdentityStrategyRegistry`、`BuiltinToolRegistry` | 按编码查找策略并集中处理“重复注册 / 缺失实现”的启动失败 | 与 Spring `List<T>` 注入配合，新增实现只需加 Bean |
| Factory（工厂） | `ToolSelectorFactory` / `WattAiToolSelectorFactory`，由 `AgentConfig` 组装路由链 | 路由节点按配置名称创建，缺少密钥就跳过该节点而不是让整个应用失败 | 工厂名称重复或未知配置在启动时报错 |
| Chain of Responsibility（责任链） | `ToolSelectorChain`（业务工具路由） | 业务工具达到阈值后启用路由、节点可弃权/失败并回落业务全量 | 输入输出都是 `BusinessToolDescriptor`；内置工具的本地词面选择由 `ToolSelectionStrategy<BuiltinToolDescriptor>` 单独实现，未命中返回空集、不随业务链回落全量 |
| Adapter（适配器） | `LarkFeishuApi` 适配官方 `oapi-sdk-java`；`GenericHttpForwarder` + `AuthStrategy` 把平台工具调用适配为业务系统 REST；`IdentityProvider` 把外部身份适配为平台用户 | 隔离外部 SDK、HTTP、凭证格式和身份协议差异 | 业务系统始终对 AI 零感知 |
| Facade（门面） | `UserTokenServiceImpl`、`SourceRegistryServiceImpl` | 对外保持原接口，内部把绑定/OAuth/状态、配置种子/来源命令/凭证协调拆开 | 避免一个长类同时承担查询、事务、校验和事件发布 |
| Observer（观察者） | Spring 事件 + `DynamicToolRegistryImpl`、`DynamicTokenCache` 监听器 | 来源或工具治理变更后，其他进程内组件无需被调用方显式通知即可刷新 | 提交后触发，见 §2.3 |
| Proxy（代理） | Spring AOP/CGLIB 事务代理 | 把事务边界与业务方法分离 | 只对跨 Bean 的 public 方法生效；测试里直接 `new` 不经过代理，因此事务语义由集成测试或真实运行环境承担 |
| State（轻量状态） | `ConfirmManagerImpl` 的单个 `Pending` 状态对象；`FeishuStreamingCardSession` 的打开/合并刷新/收尾状态；`UserTokenStore` 的统一失效路径 | 减少“两张表分别清理”“状态与未来分开更新”“多处拼相近 SQL”的漂移 | 当前没有引入额外的 State 接口/状态类层次，保持轻量 |
| Template Method 思想（组合式骨架） | `ContractSyncServiceImpl.reconcile`：抓取 → 解析 → 快照收敛 → 指纹 -> 成功后记录/广播；`CredentialReencryptService` 的表/列规则流水线 | 固定主流程，异常分支和表差异由阶段结果/规则描述 | 用 `StageResult` 和组合实现，不建立抽象基类继承树 |
| Singleton（单例） | Spring 容器管理的单实例 Bean；进程内的 `ConfirmManager`、`SessionLockRegistry`、飞书去重/限流窗口 | 保持单实例内存一致性 | 多实例运行态是明确的非目标，见 [ARCHITECTURE.md §8](ARCHITECTURE.md) |

### 3.1 刻意不套用的模式

- GoF 23 中的 Abstract Factory、Bridge、Composite、Decorator、Flyweight、Interpreter、Iterator、Mediator、Memento、Visitor 当前没有需要它们解决的变化点，不强行引入。
- `FeishuCardTemplates` 仍用局部 `Map` 构造卡片 JSON，没有为了“像 Builder”而抽一层复杂的流式 Builder；等卡片结构真的出现大量可选组合时再抽。
- 领域 DTO、事件、命令和响应优先使用 Java `record` 或显式构造器，不用 Lombok Builder/AllArgsConstructor 伪装不可变对象。

## 4. 四批架构收敛记录（2026-12-22）

1. **第 1 批：收口策略边界**
   - `AuthStrategy` 接管公开/敏感配置的归一和校验，`SourceRegistryServiceImpl` 不再维护各策略的字段分支；
   - `CallerAuthStrategy` 接管调用方密钥生成、摘要和常量时间比较，`ApiClientServiceImpl` 只编排用例；
   - 工具路由从字符串 `switch` 改为 `ToolSelectorFactory` 注册。
2. **第 2 批：出站身份与转发管线**
   - 新增 `OutboundIdentityMode`、`OutboundIdentityStrategy`、`OutboundIdentityStrategyRegistry` 与三种身份策略实现；
   - `ToolAccessService` 只保留闸门 2 与身份解析，转发前校验身份模式与来源配置一致；
   - `GenericHttpForwarder` 拆成鉴权准备、请求构造、鉴权上下文、发送、响应处理几个阶段，保留 401 刷新一次/403 不刷新、每用户令牌绝不回退连接凭证、传输三态等不变量。
3. **第 3 批：令牌状态与长服务拆分**
   - `UserTokenServiceImpl` 拆为 `UserTokenBindingService`、`UserTokenOAuthService`、`UserTokenStateService`、`UserTokenStore`、`UserTokenOAuthSupport`；绑定码消费 + 令牌保存加事务，401 标记失效与管理员撤销共用统一失效路径；
   - `SourceRegistryServiceImpl` 拆为 `SourceConfigSeedService`、`SourceCommandService`、`SourceCredentialCoordinator`、`SourceLifecycleService`，`SourceViewAssembler` 独立负责视图装配；
   - `ContractSyncServiceImpl` 用类型化 `StageResult` 替代 `String[]` 状态标志，抽成固定对账骨架。
4. **第 4 批：核心执行与飞书适配整理**
   - `AgentRunner` 抽出 `executeToolCall` / `awaitApproval`；
   - `ConfirmManagerImpl` 收敛为单个 pending 状态对象，并支持连接关闭时立即取消确认等待；
   - `CredentialReencryptService` 改为表规则 + 列规则的泛型重加密流水线；
   - `FeishuMessageHandler` 拆分准入、准备和失败收尾；`LarkFeishuApi` 统一 SDK 调用异常包装；`FeishuUserRateLimiter` 周期清理空闲用户窗口；`FeishuEventDeduplicator` 与 `FeishuUserRateLimiter` 改为 Spring Bean；事件监听改为提交后触发。

5. **2026-12-23：工具选择层补实、内置工具与公共最小工具描述**
   - `ToolDescriptor` 作为 sealed 公共接口只保留名称/描述/参数 Schema/来源类型；`BusinessToolDescriptor` 与 `BuiltinToolDescriptor` 分别承载来源/权限/确认与内置选择关键词，类型特有字段不混入公共模型；`ToolCatalogService`（`DefaultToolCatalogService`）分别提供业务/内置候选，并只为入选工具物化 `ToolCallback` 广告位；
   - `ToolSelectionService` 收口本轮工具清单：业务工具继续走 `ToolSelectorChain`（`BusinessToolDescriptor`），内置工具经 `ToolSelectionStrategy<BuiltinToolDescriptor>`（`LexicalToolSelector`）本地按需筛选，未命中不进入模型上下文；兜底规则属于选择策略，可替换为后续检索/延迟加载策略；
   - `BuiltinTool` + `BuiltinToolRegistry` 统一声明与进程内执行，首批 `recallHistory`、`getMyCapabilities`、`listMySystems`、`getMyTokenUsage`，不再在 `AgentRunner` 中无条件追加 `recallHistory`；
   - 内置工具名称登记到 `PlatformToolNames.RESERVED`，业务契约不能占用；内置工具不写工具表、不参与契约同步和来源凭证转发；执行分派按 `ToolDescriptor.origin` 区分；
   - 管理后台统一入口 `GET /admin/tools` 仅返回公共字段 + 嵌套 `business` / `builtin` 详情，前端按类型切换列（全部公共列+摘要、业务治理列、内置关键词/参数列），避免在一张表和公共模型中堆可空字段。

## 5. 不变量与工程约定

重构不能破坏以下边界（详见 [ARCHITECTURE.md §4](ARCHITECTURE.md)）：

- 闸门 2 是唯一安全边界；缺映射、缺凭证、缺个人令牌、凭证解密失败一律 fail-closed；
- 每用户令牌缺失/失效绝不回退来源连接凭证，401 标记失效、403 不标记；
- 契约事实与管理员治理分离，契约同步失败保留 last-known-good；
- JWT 只证明身份，授权每请求回库；身份显式跨线程传递；
- 工具失败不抛异常，由模型读取 `isError` 观察自行决策。

工程约定：

- Spring Bean 用构造器注入；DTO/命令/事件用 `record`；Lombok 用于 `@Slf4j`、`@RequiredArgsConstructor` 与配置/实体访问器，敏感实体不依赖 `@Data` 自动生成的 `toString()` 输出密文；
- 事务不跨外部 HTTP/SDK 调用；需要提交后刷新的领域事件使用 `@TransactionalEventListener(AFTER_COMMIT, fallbackExecution = true)`；
- 平台代码不写业务关键词或业务角色判断，业务语义通过契约声明或管理员治理配置提供。

## 6. 相关文档

- [当前架构与三道权限闸门](ARCHITECTURE.md)
- [连接凭证与出站身份](CREDENTIALS-AND-IDENTITY.md)
- [可观测性落地](OBSERVABILITY.md)
- [决策 17：架构收敛与设计模式边界](../decisions/17-架构收敛与设计模式边界.md)
