# agent-platform

基于 Java / Spring Boot 3 的 AI 助手平台。后台服务提供一份 OpenAPI 文档，接口即可注册为大模型工具；Agent 运行时在越权拦截、敏感确认和上下文裁剪的约束下调用这些工具完成业务操作，推理过程通过 SSE 实时推送。

当前形态是自带管理后台与飞书机器人门面的单企业入口：管理后台（Vue 3 + Element Plus）只服务管理员、运维与对话调试，终端用户侧走飞书机器人；业务系统不做 AI 改造，面向已有多套存量业务系统的企业，验证"存量系统接 AI"的接入模式。产品定位是**单企业、单飞书机器人**——一套部署服务一家企业，只装配一套飞书自建应用凭证；多机器人、多租户 SaaS 属于后续可拓展方向，不在当前定位内。演进方向是 AI 接入中间件——身份联邦（`user_identity` + `/api/v1/auth/exchange`）、用户映射（`user_mapping`）、调用方隔离（`api_client` + JWT `cid`）三项前提已具备，飞书机器人门面已在阶段 4 接入（同进程长连接 + CardKit 流式卡片 + 确认卡片，见 [决策 13](docs/decisions/13-飞书门面.md)）。连接凭证与出站身份已分离（决策 16）：凭证加密存储（`CREDENTIAL_ENCRYPTION_KEY` 必填、支持密钥轮换），来源显式声明身份模式（代表用户头 / 共享服务账号 / 每用户令牌），出站策略支持 `none` / `static-header` / `form-login-token`（登录换令牌、内存缓存、401 刷新重试一次）与 `per-user-token`（飞书 `/bind` 一次性链接绑定个人令牌或可选 OAuth2 授权码绑定、401 失效/403 权限不足、不回退连接凭证），支持 OpenAPI 3 / Swagger 2.0 契约导入；其余能力属于明确的非目标，见 [docs/architecture/ARCHITECTURE.md §8](docs/architecture/ARCHITECTURE.md)。2026-12-22 已统一调用方与入站身份模型，并完成四批后端架构收敛（策略边界、转发管线、令牌状态与长服务拆分、执行链路与飞书适配整理），设计模式与当前组件见 [DESIGN-PATTERNS.md](docs/architecture/DESIGN-PATTERNS.md)。2026-12-23 收敛工具模型：业务工具与平台内置工具归一为同一种 `ToolDescriptor`，不再按类型拆分描述，也不保存触发关键词；`ToolSelectionService` 当前将全部启用工具放入同一候选通道全量下发，具体选择策略后续统一设计。2026-12-24 补齐删除生命周期：用户注销、已下线管理端来源彻底删除、自定义调用方删除均要求先停用/下线并做服务端级联保护，匿名用量与审计日志保留（见 [决策 21](docs/decisions/21-实体删除与生命周期分层.md)）。

管理后台工程在独立仓库 `agent-platform-admin-ui`（Vue 3 + Vite + Element Plus），镜像只托管静态页面；入口网关（TLS、Basic Auth、`/api/`、`/admin/` 反代、`/api/v1/chat` SSE 不缓冲）与 compose/监控/证书目录约定在独立部署仓库 `agent-platform-deploy`。本仓库只包含后端源码、测试与平台镜像构建，不托管静态页面，也不保存部署编排与服务器密钥，见 [决策 14](docs/decisions/14-管理后台与入口.md)。

## 架构

```
        浏览器管理后台（admin-ui 静态镜像）
             │ gateway（部署仓库 nginx 80/443）：TLS / Basic Auth / 路由
             │ 页面 → admin-ui；/api/、/admin/ → agent-platform（/api/v1/chat SSE 不缓冲）
             ▼
┌─────────────────────────────────────────────┐
│ agent-platform :8000（仅回环）               │
│                                             │
│  agent 模块（自研）                           │
│   ReAct 循环：规划→调工具→观察→反思→回答       │
│   上下文裁剪 / Token 打点 / 敏感操作确认        │
│         │ ToolGateway（进程内方法调用）        │
│  gateway 模块（工具层）                        │
│   OpenAPI→Tool 自动注册                       │
│   清单组装 · 执行点鉴权 · 泛化 HTTP 转发       │
└─────────┬───────────────────────────────────┘
          │ 泛化 HTTP 转发
          ▼
   业务系统（任意 OpenAPI 服务，契约可由业务系统提供或静态托管）
```

## 核心特性

1. **进程内工具调用**：Agent 与工具层同进程，越权校验、泛化转发、结果回喂都在一次方法调用内完成，不经过协议层，也没有网络跳转。
2. **零代码工具接入**：存量 OpenAPI 接口自动解析并注册为 Tool，path/query/body 参数转成 inputSchema，文档内的 `$ref` 就地展开给模型；新导入工具默认不启用，启用哪些工具、需要什么权限、是否人工确认由管理员在工具目录治理；平台内置工具在统一工具目录中只读展示（不可启停或编辑治理策略）。两类工具共用一种统一描述（名称、描述、参数 Schema、来源类型与模型可见权限要求），不保存触发关键词；业务工具的来源与治理信息留在管理接口的业务详情里。契约里的 `x-required-permission` / `x-require-confirm` 是可选的建议声明，没有声明或业务系统不能改源码时管理员仍可配置权限与确认，平台不猜测接口语义。业务后端需要满足的条件，以及不满足时平台的行为，见 [接入规范](docs/integration/BUSINESS-SYSTEM-INTEGRATION.md)。
3. **ReAct 显式循环**：按规划、执行、反思逐步推进，SSE 分阶段推送 plan / tool_call / tool_result / confirm_request / answer_delta / answer 事件（answer_delta 为模型流式正文增量，answer 为本轮最终回答定稿）。
4. **上下文工程**：上下文超出窗口时按滑动窗口与工具轨迹摘要混合裁剪，Token 用量全链路记录。
5. **轻量 RBAC 与三道权限闸门**：JWT 只带身份（uid + 调用方 cid），角色与权限在每次请求时回库加载，停用或降权在下一个请求生效；管理端提供角色-权限矩阵与工具治理（启用 / 权限要求 / 人工确认，管理员设置优先于契约声明）。三道闸门分别是清单组装、执行点鉴权和敏感操作人工确认。清单组装把能力与生效权限要求一并下发给模型，不按权限裁剪，否则模型会把权限问题答成能力问题；执行点鉴权是真正的安全边界；敏感操作需要人工二次确认。校验依据是代码里的用户权限集合，与模型输出无关。
6. **中间件三前提与出站身份**：出站映射 `user_mapping` 按来源把平台用户映射为业务系统用户号，仅「代表用户头」身份模式使用（无映射 fail-closed，不再依赖"同 id"假设；后端同时拒绝为非该模式来源写映射）；「共享服务账号」来源不查映射、不附代表用户头；「每用户令牌」来源用用户自行绑定的个人令牌替代连接凭证，用户在飞书发送 `/bind` 获取限时一次性链接并在受保护页面粘贴令牌，管理员只能查看状态/后台用户名并撤销；调用返回 401 标记失效并提示重新绑定、403 不标记失效，未绑定/失效绝不回退连接凭证。`api_client` 统一管理所有调用方（管理后台、飞书机器人、第三方系统），按认证方式（平台账号登录 / 飞书事件验签 / 调用方密钥）识别，并由 JWT 调用方标识 `cid` 让会话与用量按调用方隔离；`user_identity` 统一承接所有身份提供方：本地身份随平台账号自动创建（只读），飞书等外部身份按提供方扩展，`/api/v1/auth/exchange` 支持受信任的外部身份换取平台 JWT（`IdentityProvider` 扩展点已实现 local / feishu）。连接凭证按来源加密存储，密钥轮换幂等重加密；`form-login-token` 动态令牌只在内存按来源缓存并单飞、收到 401 刷新后重发原请求一次（403 不刷新、刷新失败 fail-closed），凭证更新或来源停用即失效。管理接口 `/admin/mappings`、`/admin/clients`、`/admin/identities`、`/admin/user-tokens`，见 [决策 11](docs/decisions/11-调用方隔离与身份联邦.md) 与 [连接凭证与出站身份](docs/architecture/CREDENTIALS-AND-IDENTITY.md)。
7. **可观测性**：每个请求生成 traceId 写入 MDC/日志、SSE 事件、`chat_message` 与出站请求头 `X-Trace-Id`，一个编号串起对话与排障；Prometheus 抓取 `8081/actuator/prometheus` 的业务指标，Alertmanager 规则经独立转发器推送到飞书机器人；Promtail → Loki 采集容器日志，Grafana 预置指标 + 日志看板。监控组件放在 compose 的 `monitoring` profile，端口只绑本机回环，见 [OBSERVABILITY.md](docs/architecture/OBSERVABILITY.md) 与 [决策 12](docs/decisions/12-可观测性落地.md)。
8. **飞书机器人门面**：与主应用同进程的 `feishu/` 分包，经官方 SDK 长连接订阅 `im.message.receive_v1` 与 `card.action.trigger`；入站事件按 `event_id`/`message_id` 幂等去重，按 `user_identity(provider=feishu)` 找平台用户、以 `client=feishu` 复用同一个 `AgentRunner` 与三道闸门；正文用 CardKit JSON 2.0 流式卡片（500ms 合并刷新、sequence 严格递增、结束后强制同步并关闭流式），敏感操作发独立确认卡片并在 3 秒内校验发起人 `open_id` 后恢复 `ConfirmManager`。未配置 `FEISHU_APP_ID`/`FEISHU_APP_SECRET` 时门面不装配，见 [决策 13](docs/decisions/13-飞书门面.md)。

## 快速开始

本仓库只包含后端源码与镜像构建，不包含 compose 与服务器编排；完整运行环境由独立部署仓库 `agent-platform-deploy` 统一管理（compose、监控、入口网关、TLS 与部署流程）。

```bash
# 1. 本地构建两个应用镜像（或直接使用 GHCR 已发布镜像）
cd ../agent-platform && docker build -t agent-platform:local .
cd ../agent-platform-admin-ui && docker build -t agent-platform-admin-ui:local .

# 2. 在部署仓库配置 .env（.env 已 gitignore，照 .env.example 复制一份）
cd ../agent-platform-deploy && cp .env.example .env
#    编辑 .env，填入 JWT_SECRET（至少 32 字节）：openssl rand -base64 48
#    CREDENTIAL_ENCRYPTION_KEY（32 字节 Base64）必填：openssl rand -base64 32；加密业务系统连接凭证与模型 API Key
#    对话模型在启动后到管理后台「模型配置」填写（可保存多份，支持测试连接与主备降级），存数据库即时生效
#    需要飞书机器人门面/身份交换时填 FEISHU_APP_ID / FEISHU_APP_SECRET；留空则飞书门面不装配
#    每用户令牌绑定链接的根地址可选填 PLATFORM_PUBLIC_BASE_URL（生产填用户可达域名，默认 http://localhost）
#    DB_PASSWORD 必填（compose 用 :? 校验）：生产用强密码 openssl rand -base64 24；PostgreSQL 5433 只绑回环
#    GRAFANA_ADMIN_PASSWORD 必填（compose 会校验全部服务，即使暂不启用监控）：用作 Grafana 管理员 admin 的密码

# 3. 起 PostgreSQL(5433，业务库 agent_platform) + agent-platform(8000，仅回环)
#    + admin-ui(静态页面，仅内网) + gateway(nginx 80/443，唯一公网入口)
docker compose up -d

# 4. 浏览器打开 http://localhost/ 登录管理后台（对话调试 + 用户/RBAC/映射/身份/个人令牌绑定/调用方/来源/工具/模型配置）
# 4.1 可选：前端本地开发在独立前端仓库 agent-platform-admin-ui 中执行 npm run dev（Vite 代理 /api、/admin 到 8000）

# 5. 可选：同时起可观测性组件（Prometheus / Alertmanager / 飞书转发器 / Loki / Promtail / Grafana）
docker compose --profile monitoring up -d
# Grafana: http://127.0.0.1:3000（账号 admin / 你设置的密码，仅本机回环）
# 飞书告警需在 .env 配 FEISHU_WEBHOOK_URL（及关键词/签名），详见 docs/architecture/OBSERVABILITY.md
```

种子账号：`admin/admin123`（平台角色 ADMIN、业务角色 BUSINESS_ADMIN）、`staff01/staff123`（无预置角色）。

本仓库的 `Dockerfile` 多阶段构建自带 jar。管理后台镜像由独立前端仓库 `agent-platform-admin-ui` 的 `Dockerfile`（node:22-alpine 构建 dist → nginx:1.27-alpine 纯静态托管）构建；入口网关（TLS、Basic Auth、`/api/` 与 `/admin/` 反代、SSE 缓冲策略）在部署仓库 `agent-platform-deploy` 的 `gateway/` 中维护。部署细节见部署仓库的 `README.md`。

可选：起三个业务系统（会议室预订 :8090，报销 :8091 与报修 :8092 是两个 WireMock 模拟后端），用于演示跨系统聚合和不同系统之间的权限差异：

```bash
cd ../business-systems && docker compose up -d --build
# 再以 ADMIN 身份登录。平台启动时会自动拉取三个系统的契约并登记到工具目录，无需手工导入；
# 新工具默认禁用，请在管理后台「工具目录」启用需要的工具并配置权限/人工确认治理策略
# 之后默认每 5 分钟重新对账，接口新增/修改/删除会自动收敛（也可 POST /admin/sources/sync 立即触发）
# 来源本身可在运行时增删改：POST/PUT/DELETE /admin/sources（yml 里的 sources 只是启动种子）
```

部署方案（服务器尚未上线）：后端、前端、部署编排分属三个仓库（`agent-platform`、`agent-platform-admin-ui`、`agent-platform-deploy`），应用仓库由 Actions 测试并推送镜像到 GHCR，部署仓库手动触发、按版本 tag 拉取镜像并同步运行时配置，见部署仓库 `agent-platform-deploy` 的 `README.md`。

## 设计决策记录

关键取舍（裁剪、路由、记忆、进程内调用、契约授权与对账、来源轮询、身份型 JWT）的一句话索引在 [ARCHITECTURE.md §6](docs/architecture/ARCHITECTURE.md#6-关键设计决策详见-docsdecisions)；完整背景与备选方案见 [docs/decisions/](docs/decisions/)。

当前后端的设计模式、Spring IoC/依赖注入/事务/事件边界以及 2026-12-22 四批架构收敛记录见 [DESIGN-PATTERNS.md](docs/architecture/DESIGN-PATTERNS.md)，对应决策见 [决策 17](docs/decisions/17-架构收敛与设计模式边界.md)；当前组件与请求路径见 [ARCHITECTURE.md §2.1 / §3.1](docs/architecture/ARCHITECTURE.md)。

业务系统接入需要满足的完整契约要求、失败语义、身份通道，以及不满足规范时平台的实际行为，见 [docs/integration/BUSINESS-SYSTEM-INTEGRATION.md](docs/integration/BUSINESS-SYSTEM-INTEGRATION.md)。

项目亮点的设计论证分散在本文、`docs/architecture/` 与 `docs/decisions/` 中；面向面试的追问材料属于个人工作区，不随仓库发布。

不熟悉 Spring AI 的读者，建议先了解 ChatClient、Message 与 Tool Calling 的基本概念，再读本仓库的架构文档。

## 部署边界

当前只支持单实例。敏感确认的挂起状态（`ConfirmManager`）和同会话串行化（`SessionLockRegistry`）都保存在进程内存中：多实例部署时，确认请求可能落到 A 实例、用户的批准落到 B 实例，A 上的循环只能等到超时并视为拒绝；同一会话的并发请求也可能被不同实例同时放行。需要多实例时，把两者换成共享存储加幂等键（确认 token 落库、按会话加分布式锁），并同步调整 `docs/decisions/08-契约快照对账.md` 中定时对账的互斥假设。

当前飞书门面同样是单实例实现：长连接客户端、事件去重（TTL 内存表）、每用户入站限流、确认卡片的发起人登记都保存在进程内存；需要多实例时，去重/限流/确认登记需换共享存储，并只让一个实例持有长连接（或改用公网回调 + 负载均衡）。飞书私聊会话映射落库在 `feishu_conversation`，会话历史仍以 `client=feishu` 存在 `chat_session`/`chat_message`。

当前的运行态（确认挂起、同会话锁、登录限流、部分对账互斥）是单实例内存实现；可观测性组件（`monitoring` profile）同样按单实例设计：Promtail 采集本机 Docker 容器日志、Loki 本地文件存储、Prometheus/Alertmanager 单副本，告警消息经独立转发器送到飞书。

Actuator（`health` / `prometheus`）在独立管理端口 8081，不与业务共用 8000；宿主机只绑定回环 `127.0.0.1:8081`（`MANAGEMENT_PORT_BINDING` 可覆盖），Prometheus 经 compose 内网按服务名 `agent-platform:8081` 抓取，不暴露公网。

## 性能数据

| 指标 | 数值 | 方法 |
|---|---|---|
| SSE 并发长连接 | 40 并发 200/200，P50 1.03s / P95 1.32s / P99 1.35s（分位差 <330ms，无线程饥饿） | 并发压测，每请求含：数据库会话落库 + 进程内工具层查询 + 上游调用与错误事件回传 |
| Token 裁剪收益 | 30 轮长会话总 Token 降 31.8%（166,656 → 113,716）；单次调用 prompt 末轮降 78.6%（7860 → 1684）；代价是裁剪导致遗忘、多出 20 次重查（阈值需按场景调优，见决策 03） | 开/关裁剪 A/B 实测（qwen-turbo，usage 全量记录） |
| 敏感操作确认 | confirm_request → 人工授权 → 执行 → CANCELLED 全链路实测 | LLM 驱动 cancel 工具的真实会话 |

> 前两行由一次性实验脚本测得，脚本未随仓库发布；数字是当时的实测结果，仓库不提供复现入口。

## 技术栈

Java 17 · Spring Boot 3.4 · Spring AI 1.1（OpenAI 兼容协议）· MyBatis-Plus · PostgreSQL 16 · SSE · 飞书开放平台 `oapi-sdk-java` · Vue 3 · Vite · Element Plus · nginx · WireMock · Prometheus · Alertmanager · Loki · Promtail · Grafana · Docker Compose

## 测试

```bash
mvn test    # 666 项，覆盖：转发拼装与网络三态（未送达 / 结果未知 / 调用未发出）、凭证加密与轮换重加密（含用户令牌/刷新令牌）、来源连接与身份模式（代表用户头 / 共享服务账号 / 每用户令牌）、契约拉取认证（none / reuse / dedicated）、表单登录换令牌策略（登录缓存 / 刷新接口 / 并发单飞 / 事件失效 / 失败 fail-closed）、401 刷新重试一次与 403 不刷新、每用户令牌（绑定校验 / 一次性绑定码摘要与过期 / 令牌加密与失效 / 401 标记失效 / 403 不标记 / 不回退连接凭证 / 管理端不可见令牌 / 飞书 /bind 指令 / OAuth2 授权码回调与一次性 state / 令牌端点表单与脱敏失败）、OpenAPI 解析与 $ref 展开、参数约束保真、工具命名与稳定接口身份（来源命名空间 / 64 字符与哈希 / 同名来源隔离 / operationId 改名保留治理）、契约自动注册、来源注册表与快照对账、工具治理策略（新工具默认禁用、管理员覆盖与契约建议、同步不覆盖治理状态）、统一工具目录（单一描述模型、全量候选与回调物化、统一管理入口与业务嵌套视图）、调用方统一模型（认证方式策略能力 / 凭证摘要 / 调用方隔离 / 按调用方查会话用量）、入站身份统一模型（本地身份自动供应与只读 / 飞书等外部身份绑定与解绑 / 身份交换信任边界）、RBAC（身份加载 / 权限映射 / /admin URI 判定 / 用户管理自锁与最后管理员保护）、密码哈希与登录限流、出站映射（无映射 fail-closed / CSV 导入）、裁剪策略、循环三态（执行 / 同意 / 拒绝 / 超步数 / 连接关闭取消等待）、越权拦截、首批内置工具（历史检索 / 能力 / 可用业务系统 / 本人 Token 用量）、SSE 保活与消息校验、端到端自愈、会话锁、traceId 贯通（过滤器 / SSE 事件 / chat_message / 出站头）与业务指标计数、飞书门面（事件去重与限流 Bean / 会话映射 / 消息接入 / 流式卡片节流与 sequence / 确认卡片回调 / SDK endpoint 与请求体）

cd ../agent-platform-admin-ui && npm ci && npm run build    # 管理后台生产构建（独立前端仓库，仅验证编译与打包）
```
