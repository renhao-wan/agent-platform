# 业务系统接入规范

接入方不需要写任何 AI 代码：不引模型 SDK、不调 LLM、不感知 ReAct 循环、不知道工具被模型如何选择。

但这不是零配合。业务系统必须提供一份合格的 OpenAPI 契约（描述接口形状与失败语义）。"这个操作需要什么权限""是否要人工确认"可以在契约里用扩展字段提供建议声明，但不再要求业务系统改源码：没有声明时，管理员在平台工具目录配置治理策略即可生效。

这些声明不是自动出现的：springdoc 不会凭空生成 `x-required-permission`。能改源码的业务方可以加注解或手写契约；不能改源码的存量系统，由平台管理员在工具目录维护启用、权限与确认策略，契约只需要描述接口本身。

完全解耦做不到，也不应该追求：失败语义是业务方独有的知识。平台若靠关键词去猜（"取消"等于管理员、"审批"等于敏感），就把业务语义编码进了平台，接入第二个系统时必然猜错。权限码等治理配置由管理员显式设置，是平台配置数据，不是平台代码里的业务规则。

---

## 1. 边界：什么叫"对 AI 无感知"

| 业务系统需要做 | 业务系统不需要做 |
|---|---|
| 照常暴露 HTTP 接口与 `/v3/api-docs` | 引入 Spring AI / LangChain / 任何模型 SDK |
| 可选：在契约里声明权限码、确认标记作为建议默认值（§3.6 / §3.7） | 理解工具调用协议、SSE、ReAct |
| 用 HTTP 状态码表达失败（§3.8） | 为 AI 单独开一套接口 |
| 可选：校验服务凭证并按身份模式采信代表用户头（§3.9） | 维护"哪些角色能调哪些工具"，那在平台侧配置 |
| 可选：写操作做幂等（§3.10） | 感知平台的工具清单、对账周期、模型供应商 |

业务系统提供的是接口的元数据，不是 AI 的功能。这些元数据同时也是它对自己接口的正常描述，平台只是读取方；权限与确认的最终治理由平台管理员完成。

---

## 2. 平台如何接入

1. 准备 OpenAPI JSON 契约：能改源码的业务系统（如 Spring Boot 加 springdoc 默认路径 `/v3/api-docs`）可直接暴露；**不能改源码的存量后台（或契约端点未开放时），由接入方手工维护一份接口文档，上传到部署侧由 nginx 静态托管**（如 `http://gateway/contracts/<来源>.json`），不要求后台暴露或可达 OpenAPI 端点。
2. 平台登记一个来源：契约地址、调用基地址、用户身份模式、连接凭证与契约拉取认证方式（`none` / `reuse` / `dedicated`，见 §3.9）。契约静态托管时，调用基地址必须显式填真实后台地址（契约 URL 的 origin 是 nginx，不是业务后台）。
   - 启动种子：`platform.gateway.sources`（`application.yml`；敏感值仅本地演示明文配置，启动落库时加密）。
   - 运行时增删改：`POST/PUT/DELETE /admin/sources`（需要 `admin:sources` 权限）；凭证只写不回显，数据库存密文。
3. 平台立即抓取并做快照对账，把契约中的 operation 登记为工具（新工具默认禁用）；此后默认每 5 分钟对一次，也可 `POST /admin/sources/sync` 手工触发。
4. 管理员在工具目录启用需要的工具，并按需配置权限要求与人工确认（可跟随契约声明或显式覆盖）。
5. 员工在对话中让模型调用工具时，平台按生效的治理策略做执行点鉴权与确认，再转发给业务系统。

调用基地址：带来源接入时，平台使用契约 URL 的 origin（例如契约在 `http://booking:8090/v3/api-docs`，则调用 `http://booking:8090`），或来源里显式配置的 `base_url`。契约里的 `servers[0].url` 不会覆盖它，因为契约自称的主机名不可信，避免一份契约把平台转发指向任意地址。

---

## 3. 契约硬性要求

不满足本节的要求时，平台的行为见 §5。标「必须」的项是接入验收项。

### 3.1 可达性与格式

- 必须：契约地址可从平台访问，返回 OpenAPI 3.x 的 JSON。
- 必须：平台访问契约地址不需要业务系统的用户登录态。平台的「契约拉取认证」默认匿名（`none`），也可配置为复用调用连接凭证（`reuse`）或单独配置拉取凭证（`dedicated`），见 §3.9。
- 支持 `paths` 下的 `get` / `post` / `put` / `delete` / `patch`；其他方法和 `webhooks` 会被忽略。

### 3.2 工具名

- 平台生成的模型可见工具名固定为 `<来源命名空间>__<动作>`，例如 `booking__search_available_rooms`、`expense__create`。
- 动作优先取 `operationId`，缺失时用 `方法_路径` 兜底；统一转换为小写 `snake_case`，只保留 `[a-z0-9_]`，最长 64 个字符。超长或同一契约内归一化重名时追加 8 位稳定哈希。
- 不同来源可以有相同的 `operationId`（例如都叫 `create`），平台通过来源命名空间区分（`booking__create` 与 `expense__create`），不会再整份拒绝。
- 平台对账使用 HTTP 方法与归一化路径生成稳定接口身份（path 参数名归一为 `{}`）；`operationId` 改名只更新模型显示名，不丢失管理员已配置的启用、权限与确认状态。改接口路径或 HTTP 方法才会被视为新工具。
- 平台内置工具使用保留命名空间 `platform__...`（`platform__recall_history`、`platform__get_my_capabilities`、`platform__list_my_systems`、`platform__get_my_token_usage`），由 Agent 运行时经内置工具注册表本地执行，不经过业务系统；业务来源不能占用 `platform` 命名空间。
- 建议为每个 operation 写稳定、唯一、可读的 `operationId`：它不决定工具身份，但决定模型函数名的可读性。

### 3.3 描述

- 必须：`summary` 写成动作句，直接回答"这个接口做什么"。
  - 好：`"查询指定时间段可用的会议室"`、`"取消指定预订"`
  - 差：`"会议室接口"`、`"BookingController.cancel"`
- `summary` 就是工具描述，是模型选工具的主要依据。`description` 在 `summary` 缺失时兜底；两者都缺时退化为 `GET /api/v1/...`，能注册但基本选不准。
- 参数与请求体字段的 `description` 也会进入工具 schema。`enum` / `items` / `default` 等约束会随 schema 原样下发，但仍建议在 `description` 里写清枚举含义，模型读自然语言比读 JSON Schema 更稳。

### 3.4 路径参数

- path 模板参数必须写成 `{name}`，并在 `parameters` 中声明同名参数。
- 必须给 path 参数写 `"required": true`；否则平台不会把它放进工具的 `required` 列表，模型可能漏填，平台会以空字符串替换占位符，请求通常落成 404。
- 平台按参数名从模型给的 arguments 中取值并做 URL 编码。

### 3.5 工具 schema 的边界

平台把 operation 的参数与请求体合并成一个 JSON Schema 交给模型，边界如下：

| 项 | 平台行为 |
|---|---|
| `parameters`（无论 `in` 是 path / query / header / cookie） | 全部进入 schema；转发时非 body 方法的剩余参数一律拼进 query。因此不要用 header 参数作为业务输入 |
| `requestBody` | 只读取 `application/json`；`multipart/form-data`、表单、文件上传不支持 |
| 参数类型 | `schema` 整体保留（`type` / `format` / `description` / `enum` / `items` / `default` / 数值边界等）；也兼容 `content.application/json.schema` 形状 |
| `$ref` | 文档内 `#/components/...` 就地展开；自引用会截断成宽松 object，不会无限展开 |
| 参数校验 | 平台不校验参数是否满足 schema 或 required；参数不全时仍会发起请求。业务系统必须自己校验并返回 4xx |

### 3.6 权限声明（可选建议，闸门 2 的默认依据）

在需要权限的 operation 上可以声明扩展字段，作为管理员治理的默认值：

```yaml
x-required-permission: booking:cancel
```

- 权限码进入业务权限目录后与业务角色的 `app_business_role_permission.permission_code` 比对；建议用 `<系统>:<动作>` 命名（`booking:cancel`、`expense:approve`、`repair:assign`）。
- 平台兼容两种形状：
  - 裸值：`"x-required-permission": "booking:cancel"`（手写契约）。
  - springdoc 嵌套对象：`{"value": "booking:cancel"}`（`@Extension` 生成）。
- 未声明时契约默认不要求权限；管理员可在工具目录把权限要求设为管理员设置，显式填写权限码或留空（全员可用）。管理员设置优先于契约声明，也可恢复跟随契约。
- 平台不会因为接口是写操作、或名字里有"取消/审批/删除"就自动加权限。这是有意的：平台不编码业务语义。
- "哪些业务角色拥有这个权限"不在契约里，也不在工具治理里：管理员在平台 `/admin/business-roles` 的矩阵里把业务权限码授予业务角色（该页需要平台权限 `admin:tool-permissions`）。平台角色只管理管理后台权限，不授予工具权限。业务系统不需要知道、也不应该硬编码"ADMIN 能取消"。
- 权限变化规则：新增权限码只进入目录、不自动授予；权限码改名时旧码进入「已失效」区；权限声明被删除时平台保留上次生效权限并标记「待管理员确认」（fail-closed），直到管理员在工具目录明确确认。

springdoc（与 meeting-booking 的写法一致）：

```java
@Operation(summary = "取消指定预订",
        extensions = {
                @Extension(name = "x-required-permission",
                        properties = @ExtensionProperty(name = "value", value = "booking:cancel")),
                @Extension(name = "x-require-confirm",
                        properties = @ExtensionProperty(name = "value", value = "true"))
        })
@PostMapping("/{id}/cancel")
public ApiResponse<BookingResponse> cancel(...) { ... }
```

### 3.7 敏感确认（可选建议，闸门 3 的默认依据）

```yaml
x-require-confirm: true
```

- 支持 `true`、`"true"`、`{"value": "true"}` 三种写法。
- `DELETE` 方法天然视为敏感，无需声明；其他方法契约里显式声明才作为建议默认值。
- 未声明时默认不需要确认；管理员可在工具目录把人工确认设为管理员设置并显式开关，优先于契约声明。
- 需要确认的操作，平台在执行前通过 SSE 推 `confirm_request` 给用户（飞书门面为确认卡片）；用户同意才转发，拒绝或超时视为拒绝（`isError` 文本回喂模型）。
- 幂等重放也走这条路径：模型重试一次写操作，用户会被再问一次。业务系统自己的幂等在 §3.10。

### 3.8 失败必须用 HTTP 状态码表达

平台只以 HTTP 状态码判断成功或失败：2xx 为成功，非 2xx 或网络异常为失败，并作为 `isError=true` 的观察回喂模型。

- 必须：业务失败返回 4xx/5xx，并在响应体中给出可读的错误信息。
- 不要把业务失败装在 HTTP 200 的响应体里（如 `{"code":1001,"message":"该时段已被占用"}`）。平台会把它当成功告诉模型，模型于是对用户说"订好了"。业务码可以保留给人排查，但状态码必须同时正确。
- 唯一例外：幂等重放返回的是既有记录，语义上属于成功，保持 2xx。

### 3.9 身份通道（可选但推荐）

平台把「平台怎么调用业务系统」与「调用记在后台谁名下」分开（详见 [连接凭证与出站身份](../architecture/CREDENTIALS-AND-IDENTITY.md)）。每个来源必须显式声明一种**用户身份模式**，连接凭证独立于工具定义加密存储：

| 身份模式 | 适用的后台 | 出站携带 | 平台调用前检查 | 后台看到的身份 |
|---|---|---|---|---|
| 代表用户头（`delegation-header`） | 接受服务凭证 + 代用户头 | 连接凭证 + 代表用户头（头名按来源配置，默认 `X-On-Behalf-Of-User`） | 必须有用户映射，缺映射拒绝 | 真实用户 |
| 共享服务账号（`shared-service-account`） | 只支持账号登录或单一凭证 | 仅连接凭证自带的共享身份 | 不查映射，不附代表用户头 | 共享账号；管理端标注"该后台不区分用户" |
| 每用户令牌（`per-user-token`） | 支持个人 API Token / 个人授权令牌 | 用户自己的令牌（按来源配置的头名与前缀，默认 `Authorization: Bearer <token>`），替代连接凭证 | 该用户必须有有效令牌，缺失/失效拒绝，不回退 | 真实用户 |

- `per-user-token`（每用户令牌）：后台支持个人 API Token / 个人授权令牌时，用用户自己的令牌**替代**连接凭证（不叠加）；平台在绑定时用该令牌 GET `userTokenVerifyUrl` 校验并从 `userTokenUsernameJsonPath` 读取后台用户名。用户通过飞书 `/bind` 一次性链接在受保护页面粘贴令牌，或在来源配置了 OAuth 客户端（授权地址、令牌地址、Client ID、Client Secret、可选 Scope）后点击授权走 OAuth2 授权码流程（回调地址为 `{PLATFORM_PUBLIC_BASE_URL}/api/v1/user-tokens/oauth/callback`，需在业务系统 OAuth 应用里登记），管理员只能看状态/用户名和撤销，不能查看原文或代录；调用返回 401 标记失效并提示重新绑定，403 不标记失效按权限不足返回，缺失/失效绝不回退连接凭证。
- 连接认证由 `AuthStrategy` 扩展点按来源凭证策略生成鉴权材料：支持 `static-header`（如 `X-Service-Key`，头名在公开配置、值加密存储）、`form-login-token`（用账号密码登录换取令牌，令牌只缓存在平台内存，按来源单飞；支持自定义登录字段、JSON 令牌位置、令牌前缀、过期与提前刷新、可选刷新接口；收到 401 时刷新令牌并重发原请求一次，403 不刷新，二次 401 或登录/刷新失败 fail-closed）、`per-user-token`（每用户令牌按来源配置的头名与前缀注入，默认 `Authorization: Bearer <token>`）与 `none`（显式匿名）；凭证缺失、无法解密或策略失败一律 fail-closed，不发送未鉴权请求。返回给模型的错误文本只到「系统 X 未配置连接凭证 / 连接凭证无法解密 / 连接凭证不可用，请联系管理员」或每用户令牌的绑定/失效提示这一层，不暴露内部地址、策略细节与异常栈。
- 契约拉取认证与调用认证分开：`none`（默认匿名）/ `reuse`（复用调用连接凭证）/ `dedicated`（独立拉取凭证，单独加密存储）。拉取失败保留 last-known-good。

| 请求头 / 参数 | 来源 | 业务系统应做什么 |
|---|---|---|
| 连接凭证生成的头（如 `X-Service-Key`，按来源配置） | 平台来源连接凭证（静态头策略） | 校验它；只有校验通过才放行平台调用 |
| 代表用户头（默认 `X-On-Behalf-Of-User: {external_user_id}`，仅代表用户头模式） | 平台按工具来源在 `user_mapping` 查到的业务系统用户号 | 仅在校验连接凭证之后才采信；据此把数据记在真实用户名下 |
| 个人令牌头（默认 `Authorization: Bearer <token>`，仅每用户令牌模式；头名与前缀可在来源配置） | 用户在受保护绑定页自行粘贴或通过 OAuth2 授权码流程获得的业务系统个人令牌 | 按令牌识别真实用户；令牌无效返回 401（平台标记失效），令牌有效但无权限返回 403（平台不标记失效） |

- 业务系统必须校验连接凭证，否则任何人都能绕过平台直接调接口；平台无法替业务系统兜这个底。
- 若业务系统要求逐用户的真实身份，可选择「连接凭证 + 代表用户头」或「每用户令牌」，而不是只靠一个共享账号。
- 契约兼容 OpenAPI 3 与 Swagger 2.0（`in: body` 请求体、`host/basePath/schemes`、参数顶层 `type/default/enum` 等）。
- 代表用户头的值是**业务系统自己的用户号**（出站映射），不一定是数字——可以是工号、手机号等字符串（VARCHAR）；平台按来源维护映射，管理员通过 `/admin/mappings` 单条维护或 CSV 批量导入。后台使用自定义用户头（如 `X-User-Id`）时，在来源上配置代表用户头名即可。
- **无映射 fail-closed（仅代表用户头模式）**：平台不会退回平台 uid，也不会转发请求；该次工具调用返回 `isError=true` 文本「未配置业务系统「X」的账号映射，请联系管理员」，ReAct 循环继续。
- 共享服务账号模式不查映射也不发送代表用户头；平台侧的权限闸门、人工确认、traceId 与对话审计仍按平台用户执行，但业务系统自己的记录只能记在共享账号名下，是否开放写操作由管理员在工具治理中显式决定。
- 每用户令牌模式下业务系统需额外提供一个用于校验个人令牌并返回当前用户信息的只读接口（配置为 `userTokenVerifyUrl`，返回 JSON 中的用户名位置配置为 `userTokenUsernameJsonPath`）：平台绑定时用它验证令牌有效性，不会保存无效令牌。
- 业务系统不采信代表用户头时，所有操作会记在业务系统的共享账号下，"查询我的预订"这类接口就查不到真实数据。

### 3.10 幂等与网络三态

一次转发不是简单的成功或失败，平台按三态处理：

| 态 | 判定 | 回喂给模型的文本 |
|---|---|---|
| 成功 | 2xx | 响应体原样 |
| 明确失败 | 连接超时、连接拒绝、DNS 失败、路由不可达；4xx / 5xx（502、504 除外）；请求构造阶段的本地失败（URL 或方法非法等） | `请求未送达…可稍后重试`、`backend responded {status}` 或 `调用未发出…` |
| 结果未知 | 读超时、连接建立后中断；502 / 504 | `结果未知…`；只读操作提示可重试，写操作提示先查询确认 |

- 本地构造失败不算结果未知：URL 非法、HTTP 方法非法、请求体序列化失败都发生在请求写出之前，不存在"上游可能已执行"的问题。把它归入未知态会让模型去做一次没有必要的查询。
- 平台的连接超时 2s、读超时 10s。读超时不是"没执行"：请求可能已经写出并在业务系统落库，只是响应丢了。把它当失败会让模型直接重试，造成重复写入。
- 写操作遇到未知态，平台不自动重试，回喂"请求可能已执行，不要直接重试，请先调用查询类工具核实状态"；平台不指定具体查询工具，那是业务语义。
- 平台不发送幂等键。写操作要防重复，必须由业务系统从操作语义派生幂等键（meeting-booking 的做法：`SHA-256(user|room|date|start|end|title)`，唯一索引兜底）。幂等重放返回既有记录并保持 2xx。
- 没有幂等的写操作，在网络重发或模型仍选择重试时可能产生重复数据；5xx 且已部分写入的情况由业务系统自己的事务边界负责。

### 3.11 响应体

- 建议返回 JSON；平台不解析业务结构，原样作为观察交给模型。非 JSON 文本也能工作，但模型更难判断结果。
- 响应超过 8KB 会截断。列表接口请分页，不要把整库倒给模型。

---

## 4. 建议项（影响效果，不影响注册）

| 建议 | 原因 |
|---|---|
| 为每个 operation 写清晰的 `summary` 和参数描述 | 直接决定模型选工具与造参数的准确率 |
| 枚举值写进 `description` | schema 里的 `enum` 会原样下发，但自然语言描述更利于模型理解取值含义 |
| 列表接口分页、响应精简 | 8KB 截断，且 token 成本随响应线性增长 |
| 写操作幂等 | 模型重试是常态 |
| 接口名与业务动作一一对应，不要一个接口塞多种操作 | 模型按工具粒度决策，复合接口会迫使它多走一步 |
| 在业务系统仓库加契约测试（如 meeting-booking 的 `OpenApiContractTest`） | 防止重构时注解丢失、权限声明变空。平台对账会记 `PERMISSION_REMOVED` / `PERMISSION_CHANGED` 告警，但业务仓库自己的 CI 能更早发现 |
| 变更权限码时同步通知平台管理员 | 平台会告警 `PERMISSION_CHANGED`，但授权矩阵要人来改 |

---

## 5. 不满足规范时，平台实际会怎样

### 5.1 已有兜底

| 情况 | 平台行为 |
|---|---|
| 未配置当前用户到该来源的账号映射（仅代表用户头模式） | fail-closed：不转发，返回 `isError=true` 文本「未配置业务系统「X」的账号映射，请联系管理员」，循环不中断 |
| 来源缺连接信息或未配置连接凭证 | fail-closed：不转发，返回 `isError=true` 文本「系统 X 未配置连接凭证，请联系管理员」 |
| 凭证无法解密（密钥不匹配/密文损坏） | fail-closed：不转发，返回 `isError=true` 文本「系统 X 的连接凭证无法解密，请联系管理员」；管理端来源页显示凭证不可用，需重新录入 |
| 每用户令牌未绑定 / 已失效 | fail-closed：不转发，分别返回「你还没有绑定系统 X 的个人令牌，请先在飞书发送 /bind X 获取绑定链接」/「你的 X 个人令牌已失效，请重新绑定」；绝不回退连接凭证或共享账号 |
| 每用户令牌调用返回 401 / 403 | 401 标记该用户令牌失效（清空密文）并提示重新绑定，不重试；403 不标记失效，按权限不足返回给模型 |
| 登录换令牌失败 / 刷新失败 / 刷新后仍 401 | fail-closed：返回 `isError=true` 文本「系统 X 的连接凭证不可用，请联系管理员」；不把内部地址、字段名或异常栈返回给模型 |
| 业务回调返回 403 | 不触发令牌刷新；每用户令牌模式下不标记令牌失效，按权限不足返回给模型 |
| 共享服务账号来源 | 不查映射、不附代表用户头，仅凭连接凭证调用；管理端来源页与工具目录标注"共享账号" |
| 契约抓取失败或解析失败 | 来源状态记 `FAILED` 与 `last_error`；保留上一版工具与指纹（last-known-good），不软下线任何工具，启动流程也不中断 |
| 某次对账后接口从契约消失 | 工具 `present=0` 软下线，不删行；重新出现时复活，人工启用与治理策略保留 |
| 新接口首次出现在契约中 | 登记到工具目录但默认禁用，管理员在工具目录启用并配置治理策略后才对模型开放 |
| 同一契约内接口身份重复或归一化模型名重复 | 整份契约放弃，状态 `CONFLICT`，保留上一版；不会写出半新半旧状态 |
| 不同来源出现相同 `operationId` | 正常并存：模型名自动加来源命名空间（如 `booking__create` / `expense__create`） |
| 不同来源异常产生相同模型名（如来源键规范化后撞名） | 整份契约放弃并标记 `CONFLICT`，保护网关内模型名唯一 |
| 权限被收紧、撤销或变更，端点变化，新增必填参数，参数类型变化 | 记 `PERMISSION_RESTRICTED` / `PERMISSION_REMOVED` / `PERMISSION_CHANGED` / `ENDPOINT_CHANGED` / `REQUIRED_PARAM_ADDED` / `PARAM_TYPE_CHANGED`，写管理端与 `platform.contract.breaking` 指标；只告警，不阻断 |
| 后端超时、非 2xx、返回非 JSON | 统一包装为 `isError=true` 的文本观察，循环不中断 |
| 响应过大 | 截断到 8KB |
| 业务系统短暂不可用 | 下一次对账自动重试；已注册工具保持可用（调用时会失败并回喂模型） |
| 管理员误操作 | 工具可人工停用（`PUT /admin/tools/{id}/enabled`）或调整治理策略（`PUT /admin/tools/{id}/policy`），来源可软下线（`DELETE /admin/sources/{key}`）；契约对账不会覆盖人工治理状态 |

### 5.2 平台不兜底的地方（必须由业务方保证）

| 缺口 | 现状 | 为什么平台不做 |
|---|---|---|
| 未声明权限且管理员未配置 | 能注册、能调用，生效权限要求为空（全员可用）；管理员可在工具目录设置权限，或停用该工具 | 平台只按契约声明或管理员治理配置判断，不猜测"这个操作该要什么权限" |
| HTTP 200 装业务失败 | 平台当成功回喂模型，模型会向用户报告成功 | 识别响应体里的业务码需要理解每个系统的响应格式，且与"平台不编码业务语义"冲突 |
| 业务系统不校验服务凭证 | 平台照常附加凭证，但对端忽略；接口可被绕过平台直接调用 | 这是业务系统自身的鉴权缺口，平台无法从外部强制 |
| 不采信 `X-On-Behalf-Of-User` | 所有操作落在系统账号名下 | 平台只能声明"代表谁"，是否采信是业务侧的安全决策 |
| 未做幂等 | 模型重试可能产生重复写入 | 幂等键必须由业务语义派生，平台不知道"什么算同一笔操作" |
| 参数不全或类型错误 | 平台不校验，照常转发 | schema 只是给模型的说明书；真正的入参校验属于业务系统 |

### 5.3 可观测入口（排障时看哪里）

- `GET /admin/sources`：每个来源的 `status`、`last_error`、`tool_count`、上次新增/更新/下线数、`staleTools`、`breakingChanges`，以及 `identityMode` / `onBehalfHeaderName` / `contractFetchMode` 与连接凭证的策略类型、公开配置、是否已配置敏感值（不回显任何敏感值）。
- `GET /admin/tools`：全部工具（含已下线或已停用），可看到生效的 `requiredPermission` / `requireConfirm`、对应的契约声明、是否由管理员覆盖，以及 `present` / `enabled` 状态。
- `PUT /admin/tools/{id}/policy`：更新启用状态、权限要求（contract/manual）与人工确认（contract/manual）。
- 指标：`platform.contract.sync{result}`、`platform.contract.sync.duration`、`platform.contract.breaking{type}`。
- 日志：对账完成或失败、破坏性变更、权限拒绝（`权限不足：需要 X 权限`）。

---

## 6. 接入验收清单

契约

- [ ] `/v3/api-docs` 可匿名访问，返回 OpenAPI 3.x JSON
- [ ] 每个 operation 建议有稳定可读的 `operationId`（缺失时按方法+路径生成模型名）
- [ ] 没有占用平台保留命名空间（`platform__...`）
- [ ] 每个 operation 的 `summary` 是动作句
- [ ] path 参数声明了 `required: true`
- [ ] 请求体是 `application/json`（无文件上传或表单）
- [ ] 没有用 header 参数承载业务输入
- [ ] （可选）需要权限的 operation 在契约里声明 `x-required-permission`
- [ ] （可选）需要人工确认的 operation 在契约里声明 `x-require-confirm`（DELETE 可省略）
- [ ] 业务失败返回 4xx/5xx，而不是 200 加业务码
- [ ] 幂等重放保持 2xx

运行时

- [ ] 确定业务系统的用户身份模式：支持「服务凭证 + 代表用户头」选 `delegation-header`，只有单一共享凭证选 `shared-service-account`
- [ ] 代表用户头模式下业务系统校验连接凭证，校验通过后才采信代表用户头（默认 `X-On-Behalf-Of-User`，或平台侧配置的自定义头名）
- [ ] 共享服务账号模式下平台在来源页与工具目录标注"该后台不区分用户"，按需在工具治理中限制写操作
- [ ] 写操作具备幂等性
- [ ] 列表接口分页，单响应小于 8KB
- [ ] 平台侧已在 `/admin/rbac` 为权限码配置角色映射

平台侧

- [ ] `POST /admin/sources` 登记来源（显式选择身份模式、连接认证策略与契约拉取认证方式）并首次对账成功（`status=OK`）
- [ ] `GET /admin/tools` 核对工具列表：新工具默认禁用，含义符合预期
- [ ] 在工具目录启用需要的工具，并按需配置权限要求与人工确认（契约没有声明时由管理员设置）
- [ ] 仅代表用户头模式：在 `/admin/mappings`（或 CSV 导入）为测试用户配置该来源的业务系统用户号
- [ ] 用无权账号实测：模型收到"权限不足"而非"工具不存在"
- [ ] 对敏感工具实测 `confirm_request` 链路

---

## 7. 参考实现

| 系统 | 用途 | 契约位置 |
|---|---|---|
| `business-systems/meeting-booking` | 真实 Spring Boot 单体，用 springdoc `@Extension` 声明权限与确认 | `/v3/api-docs` |
| `business-systems/expense` | WireMock stub，手写契约（裸值扩展字段） | `__files/openapi.json`，经 `/v3/api-docs` 暴露 |
| `business-systems/repair` | 同上 | 同上 |

`meeting-booking` 的 `OpenApiContractTest` 是契约测试的范例：它断言 `x-required-permission` / `x-require-confirm` 的实际形状，注解一旦丢失，业务仓库自己的 CI 就会失败。
