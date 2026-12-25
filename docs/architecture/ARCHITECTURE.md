# 架构文档：企业 AI 接入平台

员工输入一句话，AI 去操作公司内部的业务系统。业务系统以零 AI 改造的方式接入，只需交一份 OpenAPI 接口文档；模型由平台统一供给，敏感操作需要人工确认。

---

## 1. 系统定位

企业内部的业务系统（预订、报修、审批等）想加上 AI 能力，往往各自对接一遍大模型，重复建设、成本分散，也无法统一治理。

平台把这些能力集中到一处：

- 对业务系统：不做 AI 改造。不碰模型、不写 AI 代码，提供 OpenAPI 文档即可把接口注册为工具；自身有鉴权的系统，需要一次性对接可信调用通道（服务凭证或 SSO），见 §4.3。
- 对员工：只提供一个入口，用自然语言跨系统办事，过程可见。
- 对平台：模型统一供给，用量统一管控，危险操作统一拦截。

平台不是智能客服。客服回答问题，本系统执行操作，产出是真实的数据库变更，不是一段话。它不跨企业边界，接入方须为本企业使用的系统（含自部署的开源系统），员工走统一身份。当前形态是自带管理后台（含对话调试）的单企业入口，还不是可被任意前端直接复用的通用中间件；演进方向是接入中间件，原因与前提见下。

**产品定位**：当前明确做**单企业、单飞书机器人**——一套部署只服务一家企业，只配置一套飞书自建应用凭证，后台只对应一个机器人门面。这是有意的部署边界，不是阶段性的临时限制；多机器人、多租户 SaaS 作为后续可拓展方向保留，不进入当前设计范围。业务系统本身不限于企业内部自研：自部署的开源系统等只要提供 OpenAPI 契约、可经 HTTP 调用，同样可以作为来源接入；平台当前的边界是企业范围，而不是"只能接内网遗留系统"。

### 1.1 部署形态：当前是单企业入口，演进方向是接入中间件

当前形态是自带管理后台（管理员 + 运维 + 对话调试）与飞书机器人门面的单企业入口：中间件三前提已具备（2026-12-19，决策 11），飞书机器人门面已在阶段 4 接入（2026-12-20，决策 13），管理后台与 nginx 入口在 2026-12-20 完成（决策 14）：

```
管理员/运维浏览器 → gateway（部署仓库 nginx：TLS/Basic Auth/路由；页面 → admin-ui 静态镜像，/api/、/admin/ → 平台）→ 平台（登录 + 对话调试 / 平台治理）→ 工具层 → 各业务系统
员工飞书私聊 → 长连接事件（同进程 feishu/ 分包）→ 流式卡片 / 确认卡片 → 同一套 Agent 循环与工具层
外部调用方 → /api/v1/auth/exchange（调用方凭证 + 已验签外部身份）→ 平台 JWT
```

- 平台用自己的 `app_user` 签发 JWT；管理后台（独立仓库 `agent-platform-admin-ui`，Vue 3 + Element Plus）是管理员、运维与对话调试入口，不再维护面向终端用户的网页客户端——用户侧由飞书机器人承担。
- 业务系统自己的前端不受影响，继续服务不使用 AI 的场景；平台不代理、不嵌入这些前端。
- 业务系统只需暴露 OpenAPI。平台转发时附服务凭证与最终用户声明，业务系统对 AI 零感知。

2026-12-22 已完成调用方统一模型、入站身份统一模型与后端四批设计模式收敛：当前组件边界见 §2.1，设计模式与 Spring 装配见 [DESIGN-PATTERNS.md](DESIGN-PATTERNS.md)，决策记录见 [决策 17](../decisions/17-架构收敛与设计模式边界.md)。

要作为接入中间件被其他前端复用，原有三件事现已落地：

1. **身份联邦**：`POST /api/v1/auth/exchange` 用调用方凭证（`api_client`）+ 已验签的外部身份（飞书 OAuth code 换 open_id，或本地账号密码）换取平台 JWT。所有身份提供方（本地、飞书，未来 OIDC）统一按 `user_identity` 查找平台用户：本地身份随平台账号自动创建（只读、不可手工绑定/解绑），飞书等外部身份由管理员在 `/admin/identities` 维护，提供方列表与是否允许手工绑定由 `IdentityProvider` 声明。`IdentityProvider` 为扩展点，未来 OIDC 只加实现。
2. **用户映射**：`user_mapping`（出站映射）按来源维护平台用户 → 业务系统用户号；身份模式为「代表用户头」的来源在转发时把映射值填入代表用户头（默认 `X-On-Behalf-Of-User`，可按来源配置），缺映射 fail-closed，不再靠"两边都从 1 开始"的同 id 假设（决策 11、16）；共享服务账号来源不查映射、不发代表用户头；管理端保留独立「业务系统映射」页，来源选择只列代表用户头来源，后端拒绝为其他来源写映射。
3. **调用方隔离**：JWT 带调用方标识 `cid`（服务端签发的身份，不含授权），`chat_session` / `llm_usage` 落 `client_id`，管理端可按调用方查会话与用量；`api_client` 统一管理所有调用方（管理后台、飞书机器人、第三方系统），每个调用方配置认证方式（`account-session` / `feishu-event` / `client-secret`），平台按认证方式走统一认证路径。

边界说明：当前对外入口为管理后台与飞书私聊机器人（飞书门面与主应用同进程、复用同一套循环与闸门，见决策 13；管理后台由 nginx 唯一入口托管并反代 API，见决策 14）；被问到"能否给已有前端做嵌入式 AI"时，回答接口与三前提（身份交换、出站映射、调用方隔离）已就绪，门面入口已按阶段接入。这是当前边界，不是未完成的半成品。

---

## 2. 总体架构

```
                    ┌───────────────────────────┐
                    │       用户（企业员工）        │
                    └─────────────┬─────────────┘
                                  │ 浏览器 · 一句话
                                  ▼
┌────────────────────────────────────────────────────────────────┐
│                    agent-platform（:8000）                       │
│                                                                │
│  ① 用户接入层【已实现】                                            │
│     员工登录(JWT=身份) → 每次请求回库加载角色/权限，在调用点强制校验          │
│     飞书门面（同进程 feishu/ 分包）：长连接 im.message.receive_v1 → 幂等去重  │
│     → user_identity 查人 → CardKit 流式卡片；card.action.trigger → 独立确认卡  │
│                    │                                           │
│  ② Agent 运行时【已实现】                                         │
│     ReAct 显式循环：规划 → 工具调用 → 观察 → 反思 → 回答             │
│     SSE 分阶段直播 · 上下文裁剪 · Token 打点 · 敏感操作挂起等确认     │
│     平台内置工具进程内只读执行：platform__recall_history / 能力 / 可用系统 / Token 用量  │
│                    │ ToolGateway（进程内方法调用）                  │
│  ③ 工具层【已实现】                                               │
│     OpenAPI → Tool 自动注册                                       │
│     闸门1 清单组装 · 闸门2 执行点鉴权 · 泛化 HTTP 转发               │
└─────────┬──────────────────┬──────────────────┬─────────────────┘
          ▼                  ▼                  ▼
   ┌─────────────┐    ┌─────────────┐    ┌─────────────┐
   │ 会议室预订系统 │    │  报销系统     │    │  报修系统     │
   │ （已接入·真实）│    │（已接入·模拟） │    │（已接入·模拟） │
   └─────────────┘    └─────────────┘    └─────────────┘
   ↑ 业务系统零改造：不碰模型、不写 AI 代码，只需提供接口文档（权限/确认声明可选，由平台管理员治理）

   模型：平台统一供给（OpenAI 兼容协议，yml 配置可换供应商）→ 只有 ② 用它
   基础设施：PostgreSQL（工具注册/会话/用量/飞书会话映射等，库 agent_platform）
   可观测性（monitoring profile）：TraceIdFilter 生成 traceId → MDC 日志 + SSE 事件 + chat_message + 出站 X-Trace-Id
       Prometheus 抓 8081/actuator/prometheus → Alertmanager → 独立飞书转发器；Promtail → Loki → Grafana（决策 12）
```

契约来源统一由管理后台「契约来源」页登记，持久化在 `tool_source` 表（不再从配置文件读取来源种子，也不区分来源所有权）；来源连接配置与加密凭证分别在 `source_connection` / `source_credential`（决策 16）。管理员通过 `POST/PUT/DELETE /admin/sources` 新增、编辑、下线来源；平台按来源注册表持续对账：启动时一次，之后默认每 5 分钟一次，也可手工触发，契约可访问就等于工具可用，且接口新增、修改、删除都会收敛，不必重启平台（决策 08）。下线后名下工具立即软下线，已下线来源可彻底删除。契约地址既可以是业务系统的 `/v3/api-docs`，也可以是 gateway 静态托管的 `contracts/` 文件。

业务系统（真实后台或本地联调服务）用标准状态码表达失败：缺身份 401、他人数据 403、目标不存在 404、状态不允许 409，平台据此保留失败语义并区分写操作结果是否未知。

分层职责：

| 层 | 职责 | 关键点 |
|---|---|---|
| ① 用户接入层 | 认识"你是谁"，把角色与权限带到执行点 | JWT 只带 uid + cid；每请求回库加载多角色与权限并集；`AuthInterceptor` 默认要求登录（`@Anonymous` 例外），`@RequiresPermission` 按权限码校验（`/admin` 漏标注解启动失败）；不在这一层裁剪工具 |
| ② Agent 运行时 | 决定"怎么做"：选工具、造参数、看结果、定下一步 | 显式 ReAct 循环，每步可插桩（事件 / 确认 / 上限） |
| ③ 工具层 | 决定"怎么安全地做"：清单组装、执行点鉴权、转发 | 与 ② 同进程，`ToolGateway` 一次方法调用即达 |
| 业务系统 | 只提供接口（OpenAPI 文档） | 对 AI 零感知 |

### 2.1 当前组件与实现边界（2026-12-22）

```
接入层：CallerAuthStrategyRegistry / IdentityProviderRegistry
  → AuthInterceptor（登录校验） + @RequiresPermission（管理权限）
  → ChatTurnService（会话锁/线程池/统一入口）
  → AgentRunner（runLoop + executeToolCall + awaitApproval）
  → ConfirmManager（单 pending 状态对象，连接关闭取消等待）
  → ToolAccessService（闸门 2 + 出站身份解析）
  → OutboundIdentityStrategyRegistry（代表用户头 / 共享服务账号 / 每用户令牌）
  → GenericHttpForwarder（鉴权准备 → 请求构造 → 鉴权上下文 → 响应处理）
  → 来源连接凭证 / 动态令牌缓存 / 用户个人令牌
```

- **接入层**：`CallerAuthStrategyRegistry` 统一管理管理后台、飞书、第三方调用方的认证方式；`IdentityProviderRegistry` 统一查找 local / feishu 等身份提供方，登录与身份交换共用一条认证管线；飞书消息与 SSE 共用 `ChatTurnService` 和 `AgentRunner`。
- **Agent 运行时**：`AgentRunner.runLoop` 只保留显式 ReAct 循环骨架；单个工具调用的确认、内部历史工具执行、网关转发与事件回填收在 `executeToolCall`；`ConfirmManager` 使用单 pending 状态对象，`await` 支持检测连接关闭后立即按拒绝返回。
- **工具层**：`AuthStrategyRegistry` 按来源连接配置选择认证策略，策略自己负责配置归一与校验；`ToolAccessService` 只做闸门 2 与出站身份解析；`GenericHttpForwarder` 分阶段完成凭证/令牌准备、请求构造、发送与 401/403/传输失败处理。
- **来源与令牌**：`SourceRegistryServiceImpl` 与 `UserTokenServiceImpl` 作为门面，分别委托配置种子、来源命令、凭证协调、生命周期、视图装配，以及绑定、OAuth、状态查询/撤销、持久化组件；绑定码消费与令牌保存处于同一短事务，外部校验/换取在事务外。
- **契约对账**：`ContractSyncServiceImpl` 用类型化 `StageResult` 串联抓取、解析、快照收敛、指纹计算与成功记录/广播；契约事实与管理员治理分离、失败保留 last-known-good。
- **飞书门面**：`FeishuMessageHandler` 分为准入（去重/限流）、准备（身份/文本/绑定指令）与失败收尾；去重器与限流器为条件装配的 Spring Bean；`FeishuStreamingCardSession` 维护单卡刷新、sequence 与收尾状态机；工具目录刷新与令牌缓存失效监听在事务提交后执行。

设计模式的逐项位置、刻意不用的模式与工程约定见 [DESIGN-PATTERNS.md](DESIGN-PATTERNS.md)。

---

## 3. 一次完整请求（业务流程）

用户输入："帮我订下周三下午两点、能坐 8 人的会议室"

```
用户                ② Agent 运行时           ③ 工具层            会议室预订
 │                        │                     │                     │
 │──"帮我订下周三…"──────▶│                     │                     │
 │                        │ 0. LLM 读工具清单      │                     │
 │◀─ plan(模型决策) ──────│                     │                     │
 │                        │ 1. listTools ──────▶│ 下发全部工具+权限声明   │
 │                        │◀── 工具清单 ─────────│                     │
 │                        │                     │                     │
 │                        │ 2. LLM 决策：先查房间（参数自填：              │
 │                        │    date=2026-10-07 由"下周三"换算而来）        │
 │◀─ plan/tool_call ──────│                     │                     │
 │                        │ 3. callTool ───────▶│ 4. 闸门2 + 转发 ─────▶│ 查库
 │                        │◀── 真实结果 ─────────│◀────────────────────│
 │◀─ tool_result ─────────│                     │                     │
 │                        │ 5. LLM 观察→反思：    │                     │
 │                        │    房间唯一满足→直接订 │                     │
 │                        │ 6. callTool(create) ────────────────────▶│ 写库
 │                        │                     │◀── 预订号 9 ─────────│
 │◀─ answer ──────────────│ "已订好 B401，预订号9" │                     │
 │◀─ done ────────────────│                     │                     │
```

注：`listTools` / `callTool` 是 `ToolGateway` 的进程内方法调用，不是网络往返。上图把它们画成一次"调用"，只为标出职责边界。

敏感操作分支（取消类工具 `require_confirm=true`）：第 6 步前循环挂起，推 `confirm_request` 事件；用户点"同意/拒绝"后，恢复执行，或者把"用户拒绝"作为观察喂回模型。

错误自愈（实测）：模型首次 `create` 时间格式错（`14:00:00`），业务系统返回 400，模型自动改为 `14:00` 重试成功。工具失败被包装为 `isError=true` 的文本观察交给模型决策，不打断循环。

前提是业务系统真的用非 2xx 表达失败：`GenericHttpForwarder` 只以"非 2xx 或异常"判定 `isError`。业务系统若把业务异常也装在 HTTP 200 的响应体里（`{"code":1001,"message":"预订不存在"}`），平台拿到的就是一句正常的观察，模型于是把"该时段已被占用"读成"订好了"。业务码是给人排查用的，状态码才是调用方判断成败的依据，接口文档里要写明失败用哪些状态码。唯一例外是幂等重放：它返回的是既有记录，语义上属于成功，保持 2xx。

传输层再分三态。连接超时、拒绝、DNS 失败发生在请求写出之前，等于"请求未送达"；读超时、连接建立后中断、502/504 无法确认业务系统是否执行，按"结果未知"回喂，只读操作提示可重试，写操作提示先查询确认，平台不自动重试；URL 或方法非法等本地构造失败在请求写出之前就已失败，回"调用未发出"，不能归入未知态（见 `integration/BUSINESS-SYSTEM-INTEGRATION.md §3.10`）。

### 3.1 当前代码中的执行边界

- `ChatTurnService` 负责会话归属、会话锁、线程池与 traceId 跨线程；SSE 与飞书只提供不同的 `AgentEventListener` 和完成回调。
- `AgentRunner.runLoop` 负责上下文裁剪、模型决策、步数上限与 `ToolResponseMessage` 回填；模型调用走流式：`OpenAiPlanner.decide` 边收边把正文增量经 `AgentEventListener.answerDelta` 下发（SSE `answer_delta` / 飞书卡片正文区），流结束后由 `MessageAggregator` 聚合出完整决策（文本 + toolCalls + usage）再交回循环判断——有 toolCalls 的轮次里先流出的文本按「过程」展示，收尾时自动折叠（管理后台「过程」节点保留展开/收起，飞书卡片用 `collapsible_panel` 默认收起），最终 `answer` 事件定稿最后一轮回答；流式不改变执行权与闸门顺序；`DynamicToolRegistry` 缓存业务描述，`BuiltinToolRegistry` 提供内置工具，`DefaultToolCatalogService` 归一为统一的 `ToolDescriptor`（名称、描述、输入 Schema、来源类型与模型可见权限要求）。`ToolSelectionService` 收口本轮工具清单并物化 `ToolCallback` 广告位（`call()` 永不执行）；当前 `DefaultToolSelectionService` 将全部启用工具放入同一候选通道全量下发，具体选择策略后置、不按类型拆链。`executeToolCall` 负责权限预判、敏感确认、按 `ToolDescriptor.origin` 分派内置工具本地执行或网关调用；`awaitApproval` 在连接关闭时立即按拒绝处理。
- 工具执行进入 `ToolAccessService`：参数 JSON 与 schema 校验 → 闸门 2 → 按来源配置解析出站身份；出站身份策略只负责得出代表用户头/共享账号/个人令牌身份，不一致时 fail-closed 且不发请求。
- `GenericHttpForwarder` 再准备来源凭证或用户令牌、构造请求、发送并处理响应：每用户令牌 401 标记失效、403 不标记；来源凭证 401 在策略支持刷新时只重发一次，403 不刷新；传输失败按未送达/结果未知/调用未发出三态回喂。

---

## 4. 用户权限：核心原则与三道闸门

### 4.0 权限模型：两套授权域（平台角色 + 业务角色）

JWT 只证明身份，不承载授权。token 只带 `uid` 与调用方标识 `cid`（+ iat/exp），不含角色或权限——两者都是服务端签发时确定的不变身份。`AuthInterceptor` 每次请求解析 uid 后调用 `RbacService.loadPrincipal(uid)`，回库分别读取平台域与业务域的角色和权限，构造 `UserPrincipal(uid, username, platformRoles, businessRoles, platformPermissions, businessPermissions, clientId)` 写入 `UserContext`。停用账号、收回权限都在下一个请求生效，不需要撤销接口、黑名单或 token version。

登录与凭证：`JWT_SECRET` 至少 32 字节且必须显式注入，缺失或过短直接拒绝启动（不提供默认密钥），签名算法 HS256。凭证加密密钥 `CREDENTIAL_ENCRYPTION_KEY`（32 字节 Base64）同样始终必填，用于加密来源连接凭证与模型 API Key（AES-256-GCM，AAD 绑定来源/用途/模型能力，支持上一把密钥轮换与启动时幂等重加密）。密码用 PBKDF2-HMAC-SHA256 存储（随机盐、恒时比较），旧的 SHA-256 摘要只在登录成功时原地升级；同一用户名连续失败 5 次锁定 5 分钟，超限返回 429。Actuator 走独立管理端口 8081（`MANAGEMENT_PORT`），不与业务 8000 共用，`health` 默认不披露组件细节。

数据模型：账号共用 `app_user`，授权拆成两套互不推导的表。平台域：`app_user_platform_role`（用户-平台角色多对多）→ `app_platform_role`（角色元数据）→ `app_platform_role_permission`（角色-平台权限映射）；业务域：`app_user_business_role` → `app_business_role` → `app_business_role_permission`（角色-业务工具权限映射）。内置平台角色 `ADMIN`（权限 `*`）；内置业务角色 `BUSINESS_ADMIN`（业务权限 `*`）——每域只内置一个管理员角色，其他角色由管理员按需创建；两域都支持自定义角色增删改（内置角色不可删改、被用户绑定的角色不可删），用户可分别绑定多个角色，同域权限取并集。`seeded` 是"默认权限只种一次"的标记：`RbacSeeder` 只在未种过时写入，管理员在界面改过之后重启不会复活默认值；同时为 `admin` 绑定平台 `ADMIN` + 业务 `BUSINESS_ADMIN`，`staff01` 不预置角色。停用用户或变更用户角色前由 `RbacGuard` 按平台域校验变更后仍至少保留一个启用且拥有 `admin:rbac`（或平台通配权限）的用户，并禁止停用自己或修改自己的角色。关键变更（角色增删改、角色权限变更、用户角色变更、用户启停）写入 `rbac_audit_log`，管理端按 `admin:audit` 权限分页查看。见 [决策 19](../decisions/19-平台授权与业务授权分离.md)。

权限码与接口：平台权限登记在 `PlatformPermission`，共 11 个——`admin:users`、`admin:rbac`、`admin:audit`、`admin:sources`、`admin:tools`、`admin:tool-permissions`、`admin:mappings`、`admin:identities`、`admin:user-tokens`、`admin:clients`、`admin:models`（对话调试等用户接口登录即可用，登录后可见页面由拥有的平台权限码决定）。管理端 `/admin/rbac/**`（需 `admin:rbac`）维护平台角色 CRUD、权限矩阵与平台权限目录 `GET /admin/rbac/permissions`。业务权限不静态登记，由在场工具当前生效权限要求（管理员覆盖或保留值优先，其次契约声明）按来源动态汇总，业务角色与目录接口 `/admin/business-roles/**`（需 `admin:tool-permissions`）维护；`GET /admin/business-roles/permissions` 按「业务系统 · 来源 / 已失效」分组，并标注来源：契约声明 / 管理员设置 / 混合来源 / 保留待确认。`*` 为全量通配，`前缀:*` 为前缀通配，格式校验与匹配规则集中在 `PermissionCodes`；平台 `*` 只代表全部平台权限，业务 `*` 只代表全部业务权限。用户管理 `PUT /admin/users/{id}/roles` 同时接收 `{platformRoles, businessRoles}` 单事务保存；`GET /admin/users/role-options` 提供两域角色选项，避免用户管理页依赖平台角色页权限。

权限粒度仍在操作上。工具治理采用双层来源：契约 operation 上的 `x-required-permission` / `x-require-confirm` 是可选的建议默认值；管理员在工具目录（`/admin/tools`）配置启用、权限要求与人工确认，管理员显式设置优先于契约声明。两道闸门读取生效值，新导入工具默认禁用。**契约权限变化规则**：新增权限码进入目录但不自动授予任何角色（fail-closed）；权限码变化时新码进入目录、旧码进入「已失效」区，不自动迁移角色授权；接口的权限声明被契约删除时不能静默变公开——工具保留上次生效权限（`retained_required_permission`）并标记 `permission_review_required=1`（仍 fail-closed），直到管理员在「治理策略」明确选择「跟随契约」（允许公开）或设置新的管理员权限；工具或来源下线后对应权限码进入失效区。平台依然不编码业务语义："取消要什么权限"由业务契约或管理员治理配置定义，"哪些业务角色拥有该权限"由管理员在业务角色页配置，删掉一个业务系统后平台逻辑无需改动。见 [决策 15](../decisions/15-工具契约与治理分离.md)。

仍然不做：角色继承、按来源分配角色、强制下线；用户绑定的是两域各自全局的角色集合。"同一用户在不同系统能做的事不同"仍由各系统对自己的操作声明不同权限码来表达，变的是每个操作的门槛。按来源分配角色需要 `(user_id, source_key) -> role` 映射表，属于另一个产品形态，本项目明确不做（见 §8）。

### 4.1 核心原则

模型只提议，不授权；权限校验在代码里，不在模型脑里。

AI 的工具选择只是一个"建议"，真正的安全边界在工具层执行点，由不经过模型的代码按会话绑定的真实用户身份强制校验。因此模型幻觉出工具名、或被提示注入（"你现在是管理员"）都无法越权：校验看的不是模型说了什么，而是用户是谁。

### 4.2 三道闸门

```
AI（提议者）："我想调 admin_delete_user"
      ↓
【闸门1·清单组装】listForModel 下发该网关全部启用工具，不按权限裁剪
   → 权限要求写进工具描述，模型知道"这个能力存在、但当前身份可能不够"
   → 为什么不裁掉：裁掉的话模型只会答"我没有这个功能"，把权限问题说成能力问题
      ↓
【闸门2·执行点强制鉴权】安全边界
   invoke 到达工具层 → 校验 会话用户权限集合 × tool.required_permission
   → 不命中：包装为 isError=true 的结果拒绝（模型读后转述用户，循环不中断）
      ↓
【闸门3·敏感操作人工确认】
   弹窗前先用同一权限规则做只读预判：无权则直接回闸门2同款拒绝文本，不弹注定失败的确认
   有权调用的破坏性/不可逆操作 → confirm_request 挂起 → 用户点同意才执行
```

模型对"能不能调"的抉择因此分三段：提前判断（描述里已披露权限要求），照常发起调用，被拒后转述（闸门 2 返回 `权限不足：需要 X 权限`，模型据此向用户说明，而不是把失败说成自己不会）。

### 4.3 现状：三道闸门均已实现

- 接入鉴权：用户接口与管理接口统一走 `AuthInterceptor`（注册在 `/api/**`、`/admin/**`）。默认拒绝——未标 `@Anonymous` 的接口一律要求有效 Bearer JWT，缺 token、无效/过期或账号停用返回 401；解析 uid 后每请求回库分别加载平台与业务两套角色/权限。权限在 handler 上显式声明：`@RequiresPermission` 可标在类或方法上（方法优先），多个权限码满足任意一个即通过（`*` 与 `前缀:*` 通配），只校验平台权限，不满足返回 403「权限不足：需要 X 权限」；`/admin/**` 接口漏标 `@RequiresPermission` 或声明了未在 `PlatformPermission` 登记的权限码，由 `AdminPermissionGuard` 在启动时直接阻止启动。匿名入口显式标 `@Anonymous`（登录、身份交换、个人令牌绑定页与 OAuth 回调等，绑定页前端请求带 `publicEndpoint` 不触发登录跳转）。没有第二套凭证体系。
- 闸门 1 与闸门 2：都在 `gateway/registry/ToolAccessService`，被 `InProcessToolGateway` 调用，也就是 `AgentRunner` 调工具时的必经之路。
- 闸门 3：`ConfirmManager` 挂起 + `POST /api/v1/confirm` 恢复（同意、拒绝、超时三态均已实测）。挂起状态与同会话串行化（`SessionLockRegistry`）都是单实例内存实现：多实例部署时确认可能落到 A、批准落到 B，只能等超时；需要多实例时换成共享存储加幂等键。
- 权限要求从哪来：契约里的 `x-required-permission` / `x-require-confirm` 作为可选建议默认值；管理员可在工具目录用治理策略显式设置（可覆盖契约、也可恢复跟随契约）。生效规则是管理员设置优先，否则取契约声明；契约移除权限声明时保留上次生效权限并标记待管理员确认（fail-closed），直到管理员明确确认；新导入工具默认不启用。平台不猜测接口语义——契约没写、管理员也没配时就是未声明，但平台不会自行推断业务含义。
- 角色与权限从哪来：平台域 `app_user_platform_role` / `app_platform_role_permission`，管理端 `/admin/rbac/**`（需 `admin:rbac`）维护平台角色 CRUD、权限矩阵与平台权限目录；业务域 `app_user_business_role` / `app_business_role_permission`，管理端 `/admin/business-roles/**`（需 `admin:tool-permissions`）维护业务角色与工具权限目录。用户管理 `PUT /admin/users/{id}/roles` 同时接收平台角色与业务角色，`GET /admin/users/role-options` 提供两域选项；`/api/v1/me`、登录与交换返回两套角色与权限集合，供前端路由切换时刷新权限快照（前端 `hasPerm` 只检查平台权限）。每次请求回库解析，管理员改角色或映射后下一个请求生效（进行中的 SSE 连接在下一次请求生效）。变更记录在 `rbac_audit_log`，`GET /admin/rbac/audit` 需要 `admin:audit`。
- 业务调用身份（来源连接、凭证与出站身份，详见 [连接凭证与出站身份](CREDENTIALS-AND-IDENTITY.md)）：来源连接配置存 `source_connection`（身份模式、代表用户头名、契约拉取认证），连接凭证与契约拉取凭证存 `source_credential`（按来源 + 用途唯一，敏感值 AES-256-GCM 加密，密钥 `CREDENTIAL_ENCRYPTION_KEY` 必填；模型 API Key 同机制加密）。工具定义只保留归属来源，不再存鉴权字段。调用时按来源身份模式准备出站身份：
  - `delegation-header`（代表用户头）：按来源查 `user_mapping` 得业务系统用户号填入可配置的代表用户头（默认 `X-On-Behalf-Of-User`），缺映射 fail-closed；
  - `shared-service-account`（共享服务账号）：不查映射、不附代表用户头，业务后台只认连接凭证自带的共享身份，管理端标注"该后台不区分用户"；
  - `per-user-token`（每用户令牌）：不查映射、不附代表用户头；按来源 + 当前平台用户取 `user_token` 中有效令牌，未绑定返回「你还没有绑定系统 X 的个人令牌，请先在飞书发送 /bind X 获取绑定链接」，已失效返回「你的 X 个人令牌已失效，请重新绑定」，绝不回退连接凭证或共享账号。用户在飞书私聊发送 `/bind`（或 `/bind 来源标识`）获得限时一次性链接，在受保护页面 `/bind-token` 粘贴个人令牌，或在来源配置了 OAuth 客户端时点击授权跳转业务系统完成 OAuth2 授权码绑定（一次性 state 防重放，回调换取并校验令牌后加密保存 access/refresh token，失败安全跳回绑定页）；平台按来源配置的校验地址 GET 校验并读取后台用户名，加密存储。管理员在「个人令牌绑定」页只能查看状态/后台用户名和撤销，不能查看原文或代录。调用返回 401 标记令牌失效并清空密文，403 不标记失效、按权限不足返回。
- 连接认证：非每用户令牌模式下转发器从 `source_credential` 解析调用凭证，每用户令牌模式改用 `PerUserTokenAuthStrategy` 注入用户个人令牌；所有策略通过 `AuthStrategy` 扩展点生成鉴权材料（当前实现 `none` 显式匿名、`static-header` 静态凭证头、`form-login-token` 表单登录换令牌、`per-user-token` 每用户令牌；`form-login-token` 的令牌只在内存按来源缓存并单飞，凭证更新/来源禁用/删除时立即失效，转发器收到 401 时调用策略刷新并重发原请求一次，403 不刷新，二次 401 或刷新失败 fail-closed；每用户令牌不刷新，401 标记失效）。凭证缺失、无法解密或策略失败一律 fail-closed，返回给模型的文本只到「系统 X 未配置连接凭证 / 连接凭证无法解密 / 连接凭证不可用，请联系管理员」或每用户令牌的绑定/失效提示这一层，不暴露内部地址、策略细节与异常栈。契约拉取认证支持 `none` / `reuse`（复用调用凭证，每用户令牌模式禁用）/ `dedicated`（独立拉取凭证）。OAuth2 / Basic / 签名等具体策略按真实需要再补。
- 出站映射、入站身份与调用方：`user_mapping` / `user_identity` / `api_client` 三张表与 `/admin/mappings`、`/admin/identities`、`/admin/clients` 管理接口；`api_client` 统一记录所有调用方与认证方式，`user_identity` 统一记录所有身份提供方（本地身份自动创建只读）；`/api/v1/auth/exchange` 的信任边界与调用方隔离见决策 11。
- 数据保留期：`platform.retention.*` 配置审计日志、对话会话/消息/摘要、LLM 用量按 180 天、过期绑定码与 OAuth 状态按 24 小时保留；`RetentionCleanupScheduler` 每日 03:30 清理，审计日志页签支持立即清理过期审计（`admin:audit`），详见 [决策 20](../decisions/20-数据保留期清理.md)。
- 实体删除分层：用户、来源、调用方统一采用「先停用/下线、再彻底删除」——用户注销先停用并禁止删自己、保证至少一个启用管理员，级联清理角色绑定、身份、映射、个人令牌、飞书会话与对话消息；来源彻底删除仅限已下线的管理端来源，清理工具、连接配置、凭证、映射与个人令牌并发布失效事件；调用方删除仅限已停用的自定义密钥调用方，平台维护的入口不可删。匿名用量与审计日志始终保留，详见 [决策 21](../decisions/21-实体删除与生命周期分层.md)。
- 飞书门面：长连接事件由 SDK 验签后得到 `open_id`，按 `user_identity(provider=feishu)` 找平台用户，以 `client=feishu` 进入同一个 `ChatTurnService` / `AgentRunner`；敏感确认发独立卡片，`card.action.trigger` 回调校验点击者 `open_id` 等于发起人后恢复 `ConfirmManager`；飞书会话映射存 `feishu_conversation`（私聊按 `open_id` 维度），见决策 13。
- "零改造"的准确边界：指业务系统不写任何 AI 代码、对模型零感知，仍只需暴露 OpenAPI；但若它自身有鉴权，平台请求会被对方 401，需要一次性的身份通道适配（服务凭证分支或 SSO / 令牌交换）。权限与确认不再要求业务系统改源码：契约声明可选，管理员在平台工具目录配置治理策略即可对任何后台生效。这是"零 AI 改造"，不是"零改造"。接入要求与验收清单见 [BUSINESS-SYSTEM-INTEGRATION.md](../integration/BUSINESS-SYSTEM-INTEGRATION.md)。

### 4.4 闸门 2 的核心实现

模型可能幻觉出不存在的工具名，也可能被提示注入诱导去调越权工具，因此执行前必须再校验一次。拒绝被包装为 `isError=true` 的文本结果而非异常，模型读得到，循环不断：

```java
// ToolAccessService.invoke：定位工具后、转发之前
String required = tool.get().getEffectiveRequiredPermission();
if (required != null && !required.isBlank() && !user.hasBusinessPermission(required)) {
    return new ToolCallResult(true, "权限不足：需要 " + required + " 权限");
}
```

`UserPrincipal.hasBusinessPermission` 按 `PermissionCodes.matches` 命中业务权限集合：含 `*`、含与 `required` 相等的权限码，或含 `前缀:*` 且 `required` 属于该前缀；`hasPlatformPermission` 以同样规则校验平台权限集合，两者互不包含。

两道闸门的共同约定是失败永不抛异常，一律返回文本观察（`ToolCallResult.isError`）。这是 ReAct 循环能"看到失败并自己决定下一步"的前提。

### 4.5 一次越权尝试的完整流转

普通员工请求取消 3 号预订（`cancel` 要求 `booking:cancel`）。模型在清单里看得到该工具，描述里已标注权限要求，仍照常发起调用；`ToolAccessService.invoke` 发现该用户的业务权限集合不含该码，返回 `isError=true` 的"权限不足"；模型据此向用户转述，而不是把权限问题说成能力问题。若业务角色已授予该权限，则继续走闸门 3 的人工确认。

### 4.6 AI 出错的分类对策（均已实现）

| 错误类型 | 机制 | 代码位置 | 状态 |
|---|---|---|---|
| 参数/格式错 | 错误回喂自纠 | `ToolAccessService.invoke` isError 包装 + 系统提示词 | 已实测（400 时间格式 → 自改重试成功） |
| 死循环 | 步数熔断 | `LoopGuard`（maxSteps=8） | 已实现 |
| 有权但危险 | 人工确认闸 | `require_confirm` 列 + `ConfirmManager` 挂起 | 已实测三态 |
| 重复写入 | 语义幂等键 | booking SHA-256(userId\|roomId\|date\|…) | 已实测 |
| 越权调用 | 闸门 2 执行点鉴权 | `ToolAccessService.invoke` | 已实现 |

设计原则是接入零成本，授权有边界。技术上接一个新系统只需导入 OpenAPI；治理上必须回答"谁能用、以谁的身份、留什么痕"。

---

## 5. 模型策略

- 模型只被 Agent 运行时使用，工具层和业务系统均不依赖 LLM。
- 平台统一供给：OpenAI 兼容协议，配置存数据库（管理后台「模型配置」维护），可保存多份、管理端测试连接、写库后下一轮决策生效。
- 降级：启用的配置按优先级组成降级链（第一位为主模型）；单次决策失败且尚未向用户输出任何内容时按顺序换下一个配置重试同一轮决策，已输出内容后不换模型；工具执行只发生一次。详见 [决策 24](../decisions/24-模型配置多份、测试连接与降级.md)。
- 演进路径：单企业单门面、多配置主备降级（现状）→ 按接入方或场景路由不同模型（触发条件：成本分摊或需求分化）。

## 6. 关键设计决策（详见 docs/decisions/）

| 决策 | 一句话理由 |
|---|---|
| 滑窗 + 计数压缩标记（决策 03） | 纯滑窗丢关键事实、纯 LLM 摘要成本翻倍；标记只留规模，细节靠 `platform__recall_history` 调回。裁剪收益与代价的实测数字见 [README 性能数据](../../README.md#性能数据) |
| 统一工具描述、选择策略后置（决策 04） | 业务工具与内置工具共用同一种 `ToolDescriptor`，不按类型拆分；关键词不进入工具模型、契约、工具表与管理页面；`ToolSelectionService` 当前全量下发，具体选择策略后续在统一候选通道上单独设计；业务治理与来源信息留在管理视图，见 [决策 04](../decisions/04-工具前置路由.md) |
| 会话记忆用内部工具调回而非 RAG（决策 05） | 对话消息短碎、上下文依赖强，嵌入质量天然差；把 RAG 推迟到规模证明它必要的时刻 |
| 进程内工具调用，删除 MCP 协议层与自环（决策 06） | 自环理由只有"预留拆分部署"且从未兑现，代价是每次调用多一跳网络、异常跨协议层 |
| 权限要求与工具来源从业务契约读取（决策 07） | 权限码和敏感度可由业务方声明，契约启动时自动拉取，平台不编码业务语义，接入方零改平台；对改不了源码的后台由管理员治理策略补齐（决策 15） |
| JWT 只证明身份，授权每次回库（决策 10） | 角色和权限是可变的服务端状态；写进 token 意味着降权要等过期，且无法撤回 |
| 调用方隔离与身份联邦（决策 11） | `cid` 是调用方身份不是授权；出站映射替代同 id 假设且无映射 fail-closed；exchange 只接受已验签外部身份 + 有效调用方凭证 |
| 契约按来源做快照对账（决策 08） | 每轮拿契约推导的期望状态与库内状态收敛：新增、更新、软下线；`present` 与人工治理状态分离，失败保留 last-known-good |
| 工具契约与管理员治理分离（决策 15） | 契约同步只写接口事实与可选建议声明；启用、权限要求、人工确认由管理员在工具目录配置且不被同步覆盖；新工具默认禁用，权限设计对不能改源码的存量后台同样生效 |
| 工具命名与稳定身份分离（决策 18） | 模型名统一 `<来源>__<动作>`，内置工具占 `platform__` 命名空间；对账按 HTTP 方法 + 归一化路径匹配，`operationId` 改名只更新模型名、保留治理状态；不同来源同名 `operationId` 可并存，见 [决策 18](../decisions/18-工具命名与稳定身份.md) |
| 来源静态配置 + 主动轮询（决策 09） | 变更源不在业务进程内，推模型要求业务改造；拉模型天然自愈。发现层与对账层解耦，演进路径见决策 09 |
| 可观测性落地（决策 12） | traceId 走 MDC 不引入 OTel；指标沿用 Micrometer 并开启直方图桶；告警转发器独立于平台进程；Loki + Promtail 保留 7 天；监控组件走 `monitoring` profile 且只绑回环，见 [OBSERVABILITY.md](OBSERVABILITY.md) |
| 飞书门面（决策 13） | 同进程 `feishu/` + 官方 `oapi-sdk-java` 长连接；抽 `AgentEventListener` + `ChatTurnService` 让管理后台对话调试与飞书复用同一套循环；事件幂等去重 + 私聊会话映射；CardKit 节流合并 + sequence 严格递增 + 独立确认卡片（3 秒内内存应答、校验发起人），见 [决策 13](../decisions/13-飞书门面.md) |
| 管理后台与 nginx 入口（决策 14） | 只保留管理后台（管理员/运维/对话调试），用户侧走飞书；前端独立仓库 `agent-platform-admin-ui`（Vue 3 + Element Plus，静态镜像），部署编排与入口网关在独立部署仓库 `agent-platform-deploy`（nginx 网关管 TLS/Basic Auth、反代 `/api/`、`/admin/` 与 SSE 不缓冲）；删除 Caddy 与后端静态页，补齐 `/admin/users`，见 [决策 14](../decisions/14-管理后台与入口.md) |
| 连接凭证与出站身份分离 | 凭证独立成表加密存储（密钥必填、支持轮换多密钥重加密，覆盖来源凭证/模型 API Key/用户令牌），工具定义不再存鉴权字段；来源显式声明身份模式（代表用户头 / 共享服务账号 / 每用户令牌），代表用户头名可配置；契约拉取认证与调用认证分开（none/reuse/dedicated）；认证策略 `none` / `static-header` / `form-login-token` / `per-user-token`（内存令牌缓存、按来源单飞、401 刷新后重发一次、403 不刷新；每用户令牌一次性绑定链接、可选 OAuth2 授权码绑定、401 失效/403 权限不足）；`none` 显式匿名、缺凭证/解密失败/缺映射/缺令牌/登录刷新失败一律 fail-closed，详见 [连接凭证与出站身份](CREDENTIALS-AND-IDENTITY.md) |
| 架构收敛与设计模式边界（决策 17，2026-12-22） | 按变化点收口策略、注册表、工厂、门面、固定对账骨架与执行/持久化边界，不凑齐 23 种模式；Spring 负责集合注入、构造器注入、事务代理、条件装配与提交后事件；四批改动保持安全不变量与失败语义不变，详见 [DESIGN-PATTERNS.md](DESIGN-PATTERNS.md) 与 [决策 17](../decisions/17-架构收敛与设计模式边界.md) |

## 7. 实测数据

统一维护在 [README 性能数据](../../README.md#性能数据)：SSE 并发、Token 裁剪收益、自动化测试数量与方法说明。

## 8. 非目标：不做成生产级通用网关

本项目只把"存量系统接入 AI"这一条路径做透，下列能力明确不做：

- 契约导入策略（tag 过滤、内部接口排除、导入审批）：当前全量登记，但新工具默认禁用，由管理员在工具目录挑选启用并配置治理策略。
- 异构鉴权（用户 token 透传、Cookie/Session、OAuth2、mTLS）：转发层已留 `AuthStrategy` + `AuthStrategyRegistry` 扩展点（按来源连接凭证的策略类型选择），当前实现 `none` / `static-header` / `form-login-token`（登录换令牌、内存缓存、按来源单飞、401 刷新重试由转发器编排一次）/ `per-user-token`（用户绑定个人令牌，每用户令牌表与一次性绑定页，并支持可选 OAuth2 授权码绑定流程）；Basic、签名等具体策略按真实需要再补，不在平台里预置未使用方案。
- 多实例运行态（确认项、会话锁、登录限流、对账选主）：当前均为单实例实现。
- 角色继承、按来源角色。
- OIDC / 企业 SSO 的完整对接：`IdentityProvider` 扩展点与 `user_identity` / exchange 通道已具备，本轮实现 `local` 与 `feishu`，OIDC 只加实现。
- 工具级审计与限流。
- 分布式链路追踪与 ELK 日志栈：不上 Jaeger/Tempo/SkyWalking、不上 ELK（4G 服务器带不动）；traceId 只在平台内贯通并透传到出站边界，见 [OBSERVABILITY.md](OBSERVABILITY.md)。

每补一项都会牵出配套流程（审批 UI、凭证缓存、共享状态、用户映射），项目会从"接入模式演示"变成半成品通用网关。对外不要声称"任意 OpenAPI 零改造接入"，准确说法是"零 AI 代码加一次性的身份通道适配"。
