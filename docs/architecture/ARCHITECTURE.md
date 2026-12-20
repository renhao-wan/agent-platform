# 架构文档：企业 AI 接入平台

员工输入一句话，AI 去操作公司内部的业务系统。业务系统以零 AI 改造的方式接入，只需交一份 OpenAPI 接口文档；模型由平台统一供给，敏感操作需要人工确认。

---

## 1. 系统定位

企业内部的业务系统（预订、报修、审批等）想加上 AI 能力，往往各自对接一遍大模型，重复建设、成本分散，也无法统一治理。

平台把这些能力集中到一处：

- 对业务系统：不做 AI 改造。不碰模型、不写 AI 代码，提供 OpenAPI 文档即可把接口注册为工具；自身有鉴权的系统，需要一次性对接可信调用通道（服务凭证或 SSO），见 §4.3。
- 对员工：只提供一个入口，用自然语言跨系统办事，过程可见。
- 对平台：模型统一供给，用量统一管控，危险操作统一拦截。

平台不是智能客服。客服回答问题，本系统执行操作，产出是真实的数据库变更，不是一段话。它不跨企业边界，接入方须为本公司内部系统，员工走统一身份。当前形态是自带管理后台（含对话调试）的单企业入口，还不是可被任意前端直接复用的通用中间件；演进方向是接入中间件，原因与前提见下。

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

要作为接入中间件被其他前端复用，原有三件事现已落地：

1. **身份联邦**：`POST /api/v1/auth/exchange` 用调用方凭证（`api_client`）+ 已验签的外部身份（飞书 OAuth code 换 open_id，或本地账号密码）换取平台 JWT；外部身份与平台用户的绑定存 `user_identity`（入站身份），管理员在 `/admin/identities` 维护。`IdentityProvider` 为扩展点，未来 OIDC 只加实现。
2. **用户映射**：`user_mapping`（出站映射）按来源维护平台用户 → 业务系统用户号；转发时 `X-On-Behalf-Of-User` 填映射值，缺映射 fail-closed，不再靠"两边都从 1 开始"的同 id 假设（决策 11）。
3. **调用方隔离**：JWT 带调用方标识 `cid`（服务端签发的身份，不含授权），`chat_session` / `llm_usage` 落 `client_id`，管理端可按调用方查会话与用量；`api_client` 管理外部调用方。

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
│     内部工具本地执行：recallHistory（会话记忆）· search_knowledge（RAG）│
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
   ↑ 业务系统零改造：不碰模型、不写 AI 代码，只需提供接口文档（并可用扩展字段声明权限要求）

   模型：平台统一供给（OpenAI 兼容协议，yml 配置可换供应商）→ 只有 ② 用它
   Embedding：SiliconFlow bge-m3（与 chat 模型分离，因为聊天供应商没有 embeddings 接口）
   基础设施：PostgreSQL（同一实例两个 database：工具注册/会话/用量/飞书会话映射在 agent_platform，知识向量在 knowledge，pgvector）
   可观测性（monitoring profile）：TraceIdFilter 生成 traceId → MDC 日志 + SSE 事件 + chat_message + 出站 X-Trace-Id
       Prometheus 抓 8081/actuator/prometheus → Alertmanager → 独立飞书转发器；Promtail → Loki → Grafana（决策 12）
```

三个系统都在 `/v3/api-docs` 暴露契约，平台按来源注册表持续对账：启动时一次，之后默认每 5 分钟一次，也可手工触发。契约可访问就等于工具可用，且接口新增、修改、删除都会收敛，不必重启平台（决策 08）。来源清单存在 `tool_source` 表，`platform.gateway.sources` 只是启动种子，管理员可在运行时通过 `POST/PUT/DELETE /admin/sources` 增删改（决策 09 演进路径的第一步）。编辑过的来源归管理端所有，配置不再覆盖；移除来源会把它名下的工具软下线。

两个模拟系统用 WireMock 实现，只写 mappings 和一份 OpenAPI，不写业务代码。它们的作用是提供"同一用户在不同系统权限不同"的对照面（闸门 2 只有跨系统才有说服力），以及失败语义的对照面：它们和真实单体一样用标准状态码表达失败（缺身份 401、他人数据 403、目标不存在 404、状态不允许 409），而不是对任何输入都回 200。

分层职责：

| 层 | 职责 | 关键点 |
|---|---|---|
| ① 用户接入层 | 认识"你是谁"，把角色与权限带到执行点 | JWT 只带 uid；每请求回库加载 RBAC；`/admin/**` 按 URI 映射权限码；不在这一层裁剪工具 |
| ② Agent 运行时 | 决定"怎么做"：选工具、造参数、看结果、定下一步 | 显式 ReAct 循环，每步可插桩（事件 / 确认 / 上限） |
| ③ 工具层 | 决定"怎么安全地做"：清单组装、执行点鉴权、转发 | 与 ② 同进程，`ToolGateway` 一次方法调用即达 |
| 业务系统 | 只提供接口（OpenAPI 文档） | 对 AI 零感知 |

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

知识检索分支（平台内部工具）：问题涉及制度、流程、标准时，模型调用 `search_knowledge`。它与 `recallHistory` 同构，不进工具层、不过闸门 2，由 `AgentRunner` 本地执行：query 向量化，pgvector 相似度检索（权限过滤写进 SQL，无权内容不进候选集），命中块作为观察回填。检索失败同样只返回文本观察，不打断循环（[KNOWLEDGE-RAG.md](KNOWLEDGE-RAG.md)）。

错误自愈（实测）：模型首次 `create` 时间格式错（`14:00:00`），业务系统返回 400，模型自动改为 `14:00` 重试成功。工具失败被包装为 `isError=true` 的文本观察交给模型决策，不打断循环。

前提是业务系统真的用非 2xx 表达失败：`GenericHttpForwarder` 只以"非 2xx 或异常"判定 `isError`。业务系统若把业务异常也装在 HTTP 200 的响应体里（`{"code":1001,"message":"预订不存在"}`），平台拿到的就是一句正常的观察，模型于是把"该时段已被占用"读成"订好了"。业务码是给人排查用的，状态码才是调用方判断成败的依据，接口文档里要写明失败用哪些状态码。唯一例外是幂等重放：它返回的是既有记录，语义上属于成功，保持 2xx。

传输层再分三态。连接超时、拒绝、DNS 失败发生在请求写出之前，等于"请求未送达"；读超时、连接建立后中断、502/504 无法确认业务系统是否执行，按"结果未知"回喂，只读操作提示可重试，写操作提示先查询确认，平台不自动重试；URL 或方法非法等本地构造失败在请求写出之前就已失败，回"调用未发出"，不能归入未知态（见 `integration/BUSINESS-SYSTEM-INTEGRATION.md §3.10`）。

---

## 4. 用户权限：核心原则与三道闸门

### 4.0 权限模型：轻量 RBAC（单角色 + 角色-权限映射）

JWT 只证明身份，不承载授权。token 只带 `uid` 与调用方标识 `cid`（+ iat/exp），不含角色或权限——两者都是服务端签发时确定的不变身份，角色与权限才是可变的服务端状态。角色是可变的服务端状态，写进 token 就意味着降权要等 token 过期，而常见实现又会退化成不可撤回的字符串。`JwtAuthFilter` 每次请求解析 uid 后调用 `RbacService.loadPrincipal(uid)`，回库读 `app_user.status/role` 与 `app_role_permission`，构造 `UserPrincipal(uid, role, permissions, clientId)` 写入 `UserContext`。停用账号、收回权限都在下一个请求生效，不需要撤销接口、黑名单或 token version。

登录与凭证：`JWT_SECRET` 至少 32 字节且必须显式注入，缺失或过短直接拒绝启动（不提供默认密钥），签名算法 HS256。密码用 PBKDF2-HMAC-SHA256 存储（随机盐、恒时比较），旧的 SHA-256 摘要只在登录成功时原地升级；同一用户名连续失败 5 次锁定 5 分钟，超限返回 429。Actuator 走独立管理端口 8081（`MANAGEMENT_PORT`），不与业务 8000 共用，`health` 默认不披露组件细节。

数据模型：`app_user.role`（单角色）→ `app_role`（角色元数据）→ `app_role_permission`（角色-权限映射）。`app_role.seeded` 是"默认权限只种一次"的标记：`RbacSeeder` 只在未种过时写入，管理员在界面改过之后重启不会复活默认值。

权限码：`*` 为通配（ADMIN 默认持有）。平台内置 `admin:console` / `admin:source` / `admin:tool` / `admin:knowledge` / `admin:rbac`；业务侧自定义（`booking:cancel`、`expense:approve`、`repair:assign`）；知识块使用 `public` 或任意权限码。管理端提供角色-权限矩阵（查看、覆盖式保存），不做角色 CRUD 与用户角色分配。

权限粒度仍在操作上。业务系统在 OpenAPI operation 上声明 `x-required-permission`，对账写入 `tool_definition.required_permission`，执行点检查用户权限集合是否命中。平台依然不编码业务语义："取消要什么权限"由业务契约定义，"哪个角色拥有该权限"由管理员配置，删掉一个业务系统后平台逻辑无需改动。

仍然不做：多角色、角色继承、按来源分角色、强制下线。当前是单角色加全局权限集合。"同一用户在不同系统能做的事不同"仍由各系统对自己的操作声明不同权限码来表达，用户角色没变，变的是每个操作的门槛。按来源分配角色需要 `(user_id, source_key) -> role` 映射表，属于另一个产品形态，本项目明确不做（见 §8）。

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

- 接入鉴权：用户 JWT 一套打天下。`/api/v1/chat`、`/api/v1/confirm`、`/api/v1/tools`、`/api/v1/sessions/**` 校验 Bearer token；`/admin/**` 再按 URI 映射权限码：`/admin/rbac` → `admin:rbac`、`/admin/knowledge` → `admin:knowledge`、`/admin/sources` → `admin:source`、`/admin/tools` → `admin:tool`，其余 → `admin:console`（403 输出"需要 X 权限"）。没有第二套凭证体系。
- 闸门 1 与闸门 2：都在 `gateway/registry/ToolAccessService`，被 `InProcessToolGateway` 调用，也就是 `AgentRunner` 调工具时的必经之路。
- 闸门 3：`ConfirmManager` 挂起 + `POST /api/v1/confirm` 恢复（同意、拒绝、超时三态均已实测）。挂起状态与同会话串行化（`SessionLockRegistry`）都是单实例内存实现：多实例部署时确认可能落到 A、批准落到 B，只能等超时；需要多实例时换成共享存储加幂等键。
- 权限要求从哪来：业务系统在自己的 OpenAPI 里用扩展字段声明（`x-required-permission` / `x-require-confirm`），平台导入时读取。平台不猜测接口语义，"哪个接口要什么权限"是业务系统的契约，不是平台的业务知识。
- 角色权限从哪来：`app_role_permission`，管理端 `GET/PUT /admin/rbac/**` 维护；登录响应与每次鉴权都按当前映射解析。
- 业务调用身份：转发时按来源附服务级凭证 `X-Service-Key`，并带上 `X-On-Behalf-Of-User: {external_user_id}` 声明代表哪个最终用户——该值按工具来源从 `user_mapping` 查出，不是平台 uid；缺映射 fail-closed（不转发，回 `isError` 文本提示联系管理员），业务系统据此把数据记在本人名下（仅在服务凭证校验通过时才采信该头）。
- 出站映射与调用方：`user_mapping` / `user_identity` / `api_client` 三张表与 `/admin/mappings`、`/admin/identities`、`/admin/clients` 管理接口；`/api/v1/auth/exchange` 的信任边界与调用方隔离见决策 11。
- 飞书门面：长连接事件由 SDK 验签后得到 `open_id`，按 `user_identity(provider=feishu)` 找平台用户，以 `client=feishu` 进入同一个 `ChatTurnService` / `AgentRunner`；敏感确认发独立卡片，`card.action.trigger` 回调校验点击者 `open_id` 等于发起人后恢复 `ConfirmManager`；飞书会话映射存 `feishu_conversation`（私聊按 `open_id` 维度），见决策 13。
- "零改造"的准确边界：指业务系统不写任何 AI 代码、对模型零感知，仍只需暴露 OpenAPI；但若它自身有鉴权，平台请求会被对方 401，需要一次性的身份通道适配（服务凭证分支或 SSO / 令牌交换），且 `x-required-permission` / `x-require-confirm` 需业务方显式声明。这是"零 AI 改造"，不是"零改造"。接入要求与验收清单见 [BUSINESS-SYSTEM-INTEGRATION.md](../integration/BUSINESS-SYSTEM-INTEGRATION.md)。

### 4.4 闸门 2 的核心实现

模型可能幻觉出不存在的工具名，也可能被提示注入诱导去调越权工具，因此执行前必须再校验一次。拒绝被包装为 `isError=true` 的文本结果而非异常，模型读得到，循环不断：

```java
// ToolAccessService.invoke：定位工具后、转发之前
String required = tool.get().getRequiredPermission();
if (required != null && !required.isBlank() && !user.hasPermission(required)) {
    return new ToolCallResult(true, "权限不足：需要 " + required + " 权限");
}
```

`UserPrincipal.hasPermission` 命中规则只有一条：`permissions.contains("*") || permissions.contains(required)`。

两道闸门的共同约定是失败永不抛异常，一律返回文本观察（`ToolCallResult.isError`）。这是 ReAct 循环能"看到失败并自己决定下一步"的前提。

### 4.5 一次越权尝试的完整流转

普通员工请求取消 3 号预订（`cancel` 要求 `booking:cancel`）。模型在清单里看得到该工具，描述里已标注权限要求，仍照常发起调用；`ToolAccessService.invoke` 发现 STAFF 权限集合不含该码，返回 `isError=true` 的"权限不足"；模型据此向用户转述，而不是把权限问题说成能力问题。若权限已授予，则继续走闸门 3 的人工确认。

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
- 平台统一供给：OpenAI 兼容协议，`yml` 配置供应商（默认 DeepSeek，`LLM_BASE_URL` / `LLM_MODEL` / `LLM_API_KEY` 三个环境变量一改即切厂商）。
- Embedding 独立配置（默认 SiliconFlow `BAAI/bge-m3`）。聊天供应商不提供 embeddings 接口，两者不能共用同一组凭证；未配置 key 时知识库整体不装配；外部调用带 3s/20s 超时与指数退避重试（仅可恢复错误），用量按模型计入 `knowledge_usage`。
- 演进路径：单模型（现状）→ 模型配置入库热切换 → 按接入方或场景路由不同模型（触发条件：成本分摊或需求分化）。

## 6. 关键设计决策（详见 docs/decisions/）

| 决策 | 一句话理由 |
|---|---|
| 滑窗 + 计数压缩标记（决策 03） | 纯滑窗丢关键事实、纯 LLM 摘要成本翻倍；标记只留规模，细节靠 `recallHistory` 调回。裁剪收益与代价的实测数字见 [README 性能数据](../../README.md#性能数据) |
| 工具前置路由接口先行、默认休眠（决策 04） | 工具数未达阈值时整链休眠、全量直通，规模化前零开销，规模化后自动启用 |
| 会话记忆用内部工具调回而非 RAG（决策 05） | 对话消息短碎、上下文依赖强，嵌入质量天然差；把 RAG 推迟到规模证明它必要的时刻 |
| 进程内工具调用，删除 MCP 协议层与自环（决策 06） | 自环理由只有"预留拆分部署"且从未兑现，代价是每次调用多一跳网络、异常跨协议层 |
| 权限要求与工具来源从业务契约读取（决策 07） | 权限码和敏感度由业务方声明、契约启动时自动拉取，平台不编码业务语义，接入方零改平台 |
| JWT 只证明身份，授权每次回库（决策 10） | 角色和权限是可变的服务端状态；写进 token 意味着降权要等过期，且无法撤回 |
| 调用方隔离与身份联邦（决策 11） | `cid` 是调用方身份不是授权；出站映射替代同 id 假设且无映射 fail-closed；exchange 只接受已验签外部身份 + 有效调用方凭证 |
| 契约按来源做快照对账（决策 08） | 每轮拿契约推导的期望状态与库内状态收敛：新增、更新、软下线；`present` 与人工 `enabled` 分离，失败保留 last-known-good |
| 来源静态配置 + 主动轮询（决策 09） | 变更源不在业务进程内，推模型要求业务改造；拉模型天然自愈。发现层与对账层解耦，演进路径见决策 09 |
| 知识库 RAG 与会话记忆分治（KNOWLEDGE-RAG.md） | 对话历史短碎、上下文依赖强，语义检索收益低；制度文档长且有结构，适合按标题切块加向量检索 |
| 可观测性落地（决策 12） | traceId 走 MDC 不引入 OTel；指标沿用 Micrometer 并开启直方图桶；告警转发器独立于平台进程；Loki + Promtail 保留 7 天；监控组件走 `monitoring` profile 且只绑回环，见 [OBSERVABILITY.md](OBSERVABILITY.md) |
| 飞书门面（决策 13） | 同进程 `feishu/` + 官方 `oapi-sdk-java` 长连接；抽 `AgentEventListener` + `ChatTurnService` 让管理后台对话调试与飞书复用同一套循环；事件幂等去重 + 私聊会话映射；CardKit 节流合并 + sequence 严格递增 + 独立确认卡片（3 秒内内存应答、校验发起人），见 [决策 13](../decisions/13-飞书门面.md) |
| 管理后台与 nginx 入口（决策 14） | 只保留管理后台（管理员/运维/对话调试），用户侧走飞书；前端独立仓库 `agent-platform-admin-ui`（Vue 3 + Element Plus，静态镜像），部署编排与入口网关在独立部署仓库 `agent-platform-deploy`（nginx 网关管 TLS/Basic Auth、反代 `/api/`、`/admin/` 与 SSE 不缓冲）；删除 Caddy 与后端静态页，补齐 `/admin/users`，见 [决策 14](../decisions/14-管理后台与入口.md) |

## 7. 实测数据

统一维护在 [README 性能数据](../../README.md#性能数据)：SSE 并发、Token 裁剪收益、自动化测试数量与方法说明。

## 8. 非目标：不做成生产级通用网关

本项目只把"存量系统接入 AI"这一条路径做透，下列能力明确不做：

- 契约导入策略（tag 过滤、内部接口排除、导入审批）：当前全量导入、新工具默认启用。
- 异构鉴权（用户 token 透传、Cookie/Session、OAuth2、mTLS）：当前只支持每来源一个静态服务凭证。
- 多实例运行态（确认项、会话锁、登录限流、对账选主）：当前均为单实例实现。
- 多角色、按来源角色。
- OIDC / 企业 SSO 的完整对接：`IdentityProvider` 扩展点与 `user_identity` / exchange 通道已具备，本轮实现 `local` 与 `feishu`，OIDC 只加实现。
- 工具级审计与限流、多租户知识库。
- 分布式链路追踪与 ELK 日志栈：不上 Jaeger/Tempo/SkyWalking、不上 ELK（4G 服务器带不动）；traceId 只在平台内贯通并透传到出站边界，见 [OBSERVABILITY.md](OBSERVABILITY.md)。

每补一项都会牵出配套流程（审批 UI、凭证缓存、共享状态、用户映射），项目会从"接入模式演示"变成半成品通用网关。对外不要声称"任意 OpenAPI 零改造接入"，准确说法是"零 AI 代码加一次性的身份通道适配"。
