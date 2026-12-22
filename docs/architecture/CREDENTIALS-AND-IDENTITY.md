# 连接凭证与出站身份

> 面向平台维护者与业务系统接入方。先说明业务上的职责划分，再给出接口、数据模型和实现边界。

## 1. 先看业务：三个问题不要混在一起

平台调用业务系统时同时要回答三个问题：

| 问题 | 业务含义 | 存在哪里 |
|---|---|---|
| 谁在用平台？ | 平台用户身份，决定平台内能做什么 | `app_user`、`user_identity`；Web 与飞书归一到同一平台用户 |
| 平台怎么调用这个后台？ | 每个来源一份连接配置和凭证 | `source_connection` + `source_credential`，凭证加密存储 |
| 这次调用记在后台谁名下？ | 来源声明的出站身份模式 | `source_connection.identity_mode` 与每用户令牌表 `user_token` |

工具治理（启用、权限要求、人工确认）仍然留在工具目录，与凭证和出站身份分开。凭证轮换不需要重新对账，也不会复制到每个工具定义上。

## 2. 业务系统看到的三种身份

每个来源必须显式声明一种身份模式，不默认成共享账号。

| 身份模式 | 适用的后台 | 出站携带 | 调用前检查 | 后台看到的身份 |
|---|---|---|---|---|
| 代表用户头（`delegation-header`） | 接受服务凭证 + 代用户头 | 连接凭证 + 可配置的代表用户头 | 必须有用户映射，缺映射拒绝 | 真实用户 |
| 每用户令牌（`per-user-token`） | 支持个人 API Token / OAuth 用户授权 | 用户自己的令牌，替代连接凭证 | 该用户必须有有效令牌，缺失或失效拒绝，不回退 | 真实用户 |
| 共享服务账号（`shared-service-account`） | 只支持账号登录或单一凭证 | 仅连接凭证自带的共享身份 | 不查用户映射，不附代表用户头 | 共享账号；管理端标注“该后台不区分用户” |

### 代表用户头

- 代表用户头名是连接配置项，默认 `X-On-Behalf-Of-User`；后台使用 `X-User-Id` 等约定时可配置。
- 只有该模式查询 `user_mapping`。映射只存平台用户到业务系统用户号的对应关系，不存凭证；缺映射 fail-closed。

### 共享服务账号

- 该模式不是匿名：连接凭证（例如用专用账号登录换来的令牌）既是调用凭证也是后台身份。
- 平台仍按平台用户执行权限闸门、人工确认、traceId 与对话审计；业务后台记录只能记在共享账号名下。
- 管理端在来源与工具目录标注“该后台不区分用户”；写操作是否人工确认由管理员在工具治理中决定。

### 每用户令牌

- 独立存用户凭证，不复用用户映射语义。
- 调用前按“来源 + 当前平台用户”取令牌；缺失或失效直接拒绝，绝不回退到连接凭证或共享账号。

## 3. 连接凭证与认证策略

工具定义只保留归属来源，转发时按来源读取连接配置和凭证。`AuthStrategy` / `AuthStrategyRegistry` 是扩展点，输入为来源连接配置（公开配置 + 解密后的敏感配置）。

当前策略：

| 策略 | 用途 | 公开配置 | 敏感配置 |
|---|---|---|---|
| `none` | 显式匿名 | 无 | 无 |
| `static-header` | 固定请求头凭证 | `headerName` | `headerValue` |
| `form-login-token` | 账号密码登录换令牌 | 登录地址、请求格式、字段名、用户名、令牌 JSON 位置、刷新配置、过期与提前刷新秒数、令牌前缀等 | `password` |
| `per-user-token` | 当前平台用户的个人令牌 | `headerName`、`tokenPrefix` | `token`（运行时来自 `user_token`，不是来源连接凭证） |

通用规则：

- 来源未配置连接凭证、凭证无法解密或策略不可用时一律 fail-closed，不再静默匿名。
- 凭证只放 `source_credential`；工具表不再保存鉴权列。
- 切换策略必须重新提供敏感值；同策略编辑时敏感值留空表示保留旧密文。
- 管理接口只返回策略类型、公开配置与“是否已配置敏感值”，不返回原文或密文。
- 读取凭证摘要时区分「未配置」与「配置损坏/无法解密」；损坏状态会在管理端来源列表与绑定页明确提示，并允许管理员重新录入覆盖。

### `form-login-token` 动态令牌

- 公开配置包含登录地址、请求格式（JSON / 表单）、账号字段名、密码字段名、用户名、令牌 JSON 位置、刷新接口、刷新令牌字段名与 JSON 位置、过期时间、提前刷新秒数、令牌前缀（默认 `Bearer `，空串表示原始令牌）。
- 登录与刷新响应支持点路径与数组下标（如 `data.accessToken`、`data.items[0].token`）。
- 令牌只在内存按 `sourceKey:purpose` 缓存，按来源单飞；到期前按 `refreshAheadSeconds` 主动换新：配置了刷新接口且缓存中有刷新令牌时优先调用刷新接口，否则重新登录。
- 来源凭证更新、来源禁用或删除时缓存立即失效（代数递增，在途旧结果不会回填）；`SourceCredentialChangedEvent` 由 `DynamicTokenCache` 在 `@TransactionalEventListener(phase = AFTER_COMMIT, fallbackExecution = true)` 中消费：事务内提交后失效，无事务发布路径立即失效。
- 登录或刷新失败 fail-closed 并丢弃旧令牌；401 刷新与提前换新共用该规则，刷新接口留空表示刷新即重新登录。

### 401 与刷新重试

由 `GenericHttpForwarder` 编排，不在 `AuthStrategy.apply()` 内处理：

1. 策略生成鉴权材料并发送请求；
2. 收到 401 且策略支持刷新时调用 `AuthStrategy.refresh`（按来源单飞，并发 401 共享同一次刷新）；
3. 用新鉴权材料重建请求并重发同一请求一次（请求体可重用，代表用户头与 `X-Trace-Id` 语义不变）；
4. 第二次仍 401 则 fail-closed；403 不触发刷新；
5. 读超时、连接中断、502/504 仍按“结果未知”处理，不自动重试。

`none` / `static-header` 不支持刷新；`per-user-token` 也不刷新，收到 401 直接走令牌失效流程。刷新失败返回给模型的文本只到“系统 X 的连接凭证不可用，请联系管理员”，不包含内部地址、策略细节或异常栈。

## 4. 每用户令牌

### 4.1 用户看到的两条绑定路径

用户在飞书私聊发送 `/bind`（或 `/bind 来源标识`，也识别“绑定令牌”）：

- 平台生成 32 字节随机码的一次性链接 `{PLATFORM_PUBLIC_BASE_URL}/bind-token?code=...`；
- 只存随机码 SHA-256 摘要，默认 10 分钟过期，使用一次即失效；同一用户同一来源重新发送会作废旧链接；
- `/bind` 指令不进入对话循环，不创建流式卡片。

打开链接后，绑定页提供两种方式，二者共用 `user_token` 表与失效流转：

1. **粘贴个人令牌**：用户在页面粘贴令牌，平台校验后保存。
2. **OAuth2 授权码授权**：来源配置了 OAuth 客户端时，页面显示“通过业务系统账号授权绑定”按钮，跳转业务系统授权页完成授权。

### 4.2 粘贴个人令牌

- `GET /api/v1/user-tokens/bind/{code}` 检查绑定码并返回来源、平台用户名、已有后台用户名、状态与是否可走 OAuth；
- `POST /api/v1/user-tokens/bind/{code}` 接收令牌：
  1. 按来源配置的 `userTokenVerifyUrl` 发起 GET，按 `userTokenHeaderName` / `userTokenPrefix` 附加令牌；
  2. 按 `userTokenUsernameJsonPath` 读取后台用户名；
  3. 2xx 且读到用户名才加密保存；
  4. 校验失败不消耗绑定码；
- 页面与接口不回显令牌原文、密文或校验细节。

绑定码校验失败或过期统一提示回飞书重新发送 `/bind`。

### 4.3 OAuth2 授权码绑定

来源页可配置 OAuth 客户端，存 `source_credential` 的 `oauth-client` 用途，策略类型 `oauth2-code`：

- 公开配置：`authorizeUrl`、`tokenUrl`、`clientId`、可选 `scope`；
- 敏感配置：`clientSecret`，加密存储且只写不回显；编辑时留空保留旧密钥；全部字段留空表示关闭并删除已有 OAuth 配置。

流程：

1. `GET /api/v1/user-tokens/oauth/authorize?code=<绑定码>` 校验绑定码、来源身份模式与 OAuth 配置；
2. 生成 32 字节随机 `state`，只存 SHA-256 摘要到 `user_token_oauth_state`，有效期同绑定码；同一用户同一来源重新发起会作废旧 state；
3. 302 跳转 `authorizeUrl?response_type=code&client_id=...&redirect_uri=...&state=...&scope=...`，其中 `redirect_uri` 固定为 `{PLATFORM_PUBLIC_BASE_URL}/api/v1/user-tokens/oauth/callback`；
4. `GET /api/v1/user-tokens/oauth/callback?state=&code=&error=`：
   - 校验并原子消费 state，无效、过期或重放一律拒绝；
   - provider 返回 `error` 或缺少授权码时安全失败；
   - 用授权码向 `tokenUrl` POST 表单：`grant_type=authorization_code`、`code`、`redirect_uri`、`client_id`、`client_secret`，解析 `access_token` 与可选 `refresh_token`；
   - 复用 `UserTokenVerifier` 校验 access token 并读取后台用户名；校验失败按错误分类处理：配置不完整或上游暂不可用保留原因并提示稍后重试/联系管理员，只有令牌本身无效才提示重新发起绑定；
   - 原子消费绑定码（令牌校验失败不消耗绑定码）；
   - 加密保存 access token 与 refresh token；
   - 成功 302 回 `/bind-token?oauth=success&sourceKey=...&username=...`；失败回 `/bind-token?oauth=error&message=...`，文案不含内部地址、客户端密钥、授权码或令牌。

OAuth 回调只用于获取和校验令牌；业务调用仍走 `per-user-token` 策略按配置的头名/前缀注入令牌，当前不做自动刷新。

### 4.4 令牌存储、调用与失效

`user_token` 以“来源 + 平台用户”唯一：

- 加密保存 access token，可选加密保存 refresh token；
- 记录后台用户名、状态（`ACTIVE` / `INVALID`）、失效原因、校验与变更时间；
- 失效或管理员撤销时清空密文；
- 密钥轮换重加密覆盖用户令牌和刷新令牌。

调用时：

- 有效令牌由 `PerUserTokenAuthStrategy` 按来源配置注入请求；
- 未绑定给模型的提示为“你还没有绑定系统 X 的个人令牌，请先在飞书发送 /bind X 获取绑定链接”；
- 已失效提示为“你的 X 个人令牌已失效，请重新绑定”；
- 业务系统返回 **401**：标记失效、清空密文、提示重新绑定，不重试、不刷新、不回退连接凭证；
- 业务系统返回 **403**：不标记失效，按“权限不足：业务系统返回 403”返回，表示令牌有效但无权限；
- 只失效本次实际使用的那份令牌，避免并发重新绑定后旧请求的 401 覆盖新令牌。

### 4.5 用例拆分与事务边界（2026-12-22）

- `UserTokenServiceImpl` 作为门面，内部拆为绑定（`UserTokenBindingService`）、OAuth（`UserTokenOAuthService`）、状态查询/撤销（`UserTokenStateService`）、持久化（`UserTokenStore`）与 OAuth 配置读取（`UserTokenOAuthSupport`）。
- 绑定码消费与加密令牌保存放在 `UserTokenStore.commitBoundToken` 的同一短事务；粘贴令牌校验、OAuth 换取令牌、业务系统校验令牌都在事务外完成，校验失败不消耗绑定码。
- 业务系统 401 标记失效与管理员撤销共用 `UserTokenStore.invalidate` 更新路径；绑定/撤销后的刷新、失效原因与密文清理规则只在持久化边界维护。

### 4.6 每用户令牌来源配置

`source_connection` 中每用户令牌相关字段：

- `userTokenHeaderName`：默认 `Authorization`；
- `userTokenPrefix`：默认 `Bearer `，空串表示原始令牌；
- `userTokenVerifyUrl`：绑定时（粘贴或 OAuth 回调）校验令牌并读取后台用户名的地址；
- `userTokenUsernameJsonPath`：后台用户名的 JSON 路径。

约束：

- `per-user-token` 模式不使用来源连接凭证；创建或更新时不接受 `invokeCredential`；
- 切到该模式时删除旧的来源连接凭证；
- 契约拉取认证只能是 `none` 或 `dedicated`；
- 从该模式切回其他模式必须重新配置连接凭证。

## 5. 契约拉取认证

来源连接单独声明契约拉取认证方式：

| 模式 | 行为 |
|---|---|
| `none`（默认） | 匿名拉取 |
| `reuse` | 复用调用连接凭证（每用户令牌模式禁用） |
| `dedicated` | 单独配置一份拉取凭证（独立策略与凭证行） |

契约抓取与业务调用走同一策略链，只产出认证头或查询参数；拉取失败保留 last-known-good，不软下线已有工具。

## 6. 加密与密钥管理

- 算法：AES-256-GCM，每条密文独立随机 IV。
- AAD 绑定用途与归属：`source-credential:<sourceKey>:<purpose>`、`ai-model:<capability>`、`user-token:<sourceKey>:<userId>`、`user-refresh-token:<sourceKey>:<userId>`，防止密文跨来源或跨用途搬用。
- 密钥：`CREDENTIAL_ENCRYPTION_KEY`（32 字节 Base64）与 `JWT_SECRET` 同口径必填，缺失或长度不合法拒绝启动；测试使用固定测试 key。
- 支持 `CREDENTIAL_ENCRYPTION_KEY_PREVIOUS`：解密先试当前密钥再试上一把；启动时幂等批量重加密旧密文。重加密期间新写入使用当前密钥，可不停服轮换。
- 模型 API Key 与用户令牌使用同一套加密机制；模型配置只写不回显，存量明文在读取时原地迁移。
- 解密失败 fail-closed，管理端提示重新录入；日志只记来源、用途与通用错误，不输出密文、密钥或明文。

## 7. 数据模型

| 表 | 作用 |
|---|---|
| `source_connection` | 来源身份模式、代表用户头名、契约拉取认证方式、每用户令牌注入与校验配置 |
| `source_credential` | 按“来源 + 用途”唯一保存策略类型、公开配置、敏感配置密文、版本与更新时间；用途为 `invoke` / `contract-fetch` / `oauth-client` |
| `user_token` | 每用户令牌密文、可选刷新令牌密文、后台用户名、状态、失效原因与时间戳；来源 + 平台用户唯一 |
| `user_token_bind_code` | 一次性绑定码摘要、来源、平台用户、过期时间与使用时间 |
| `user_token_oauth_state` | OAuth 一次性 state 摘要、绑定码 id、来源、平台用户、过期时间与使用时间 |

`tool_definition` 与 `tool_source` 已删除旧鉴权列；旧库存量凭证由启动迁移加密写入 `source_credential` 后删除旧列。工具契约指纹不包含鉴权配置，凭证轮换不需要重新对账。

## 8. 管理端配置

- **契约来源页**：新建来源必须显式选择身份模式与连接认证策略；代表用户头可编辑头名；共享账号显示“该后台不区分用户”；每用户令牌模式显示令牌头名、前缀、校验地址、用户名 JSON 路径及可选 OAuth 配置，并隐藏来源连接凭证、禁用 `reuse`。
- **凭证表单**：公开字段明文显示，敏感字段只写不回显，支持替换或清空；连接凭证与独立拉取凭证共用 `CredentialFields` 组件。
- **个人令牌绑定页**（`/admin/user-tokens`）：查看来源、平台用户、后台用户名、状态与失效原因，支持撤销；管理员不能查看令牌原文，也不能代录。
- **公开绑定页**（`/bind-token`）：凭一次性绑定码访问，不要求管理员登录，匿名请求不触发登录跳转。
- **工具目录页**：只展示治理配置（启用、权限要求、人工确认），不再展示或编辑凭证。

来源配置种子的缺省约定为“代表用户头 + `static-header` + 无拉取认证”；`per-user-token` 不适合用简单配置文件种子表达，通过管理端配置。

## 9. 一次调用的完整链路

1. 确认平台用户身份、平台权限与人工确认；
2. 定位工具与来源连接配置；
3. 按身份模式准备出站身份：
   - 代表用户头：查 `user_mapping`，缺映射 fail-closed，附配置头名；
   - 共享服务账号：不查映射、不附代表用户头；
   - 每用户令牌：按来源 + 当前平台用户取有效令牌，缺失或失效 fail-closed；
4. 准备鉴权材料：非每用户令牌模式从 `source_credential` 取连接凭证并走对应策略；每用户令牌模式走 `PerUserTokenAuthStrategy`；
5. 附加 `X-Trace-Id` 发送请求；401 按策略处理刷新（仅 `form-login-token`）或标记失效（仅 `per-user-token`）；
6. 所有失败返回可读的 `isError` 文本给模型，不中断 ReAct 循环；模型侧错误只到“连接凭证不可用 / 无法解密 / 个人令牌未绑定或失效”这一层，内部详情只进入脱敏日志。

## 10. 相关接口速查

| 接口 | 说明 |
|---|---|
| `GET /admin/sources`、`POST /admin/sources`、`PUT /admin/sources/{key}` | 来源连接模式与凭证配置（凭证只写不回显） |
| `DELETE /admin/sources/{key}`、`POST /admin/sources/sync` | 来源下线与手工对账 |
| `GET /admin/user-tokens`、`DELETE /admin/user-tokens/{sourceKey}/{userId}` | 管理端查看绑定与撤销 |
| `GET /api/v1/user-tokens/bind/{code}`、`POST /api/v1/user-tokens/bind/{code}` | 公开绑定页检查与粘贴个人令牌 |
| `GET /api/v1/user-tokens/oauth/authorize`、`GET /api/v1/user-tokens/oauth/callback` | OAuth2 授权跳转与回调 |
| 飞书私聊 `/bind [来源标识]` | 生成一次性绑定链接 |

## 11. 边界与验收口径

- 任何管理接口、绑定接口、页面或日志不返回凭证原文、密文、密钥、授权码或令牌。
- 缺失密钥、解密失败、缺连接凭证、缺映射、令牌未绑定或失效均 fail-closed。
- 共享服务账号不查映射、不附代表用户头；代表用户头模式头名可配置。
- 契约拉取三种认证模式生效且失败保留 last-known-good。
- `CREDENTIAL_ENCRYPTION_KEY` 缺失拒绝启动，测试使用固定 key。
- 密钥轮换重加密覆盖来源凭证、拉取凭证、OAuth 客户端密钥、模型 API Key、用户令牌与刷新令牌。
- OAuth 回调校验一次性 state、换取并校验令牌后加密保存；失败安全跳回绑定页，不泄露内部地址、密钥、授权码或令牌。
- 真实 OAuth 后台联调需在业务系统注册重定向地址 `{PLATFORM_PUBLIC_BASE_URL}/api/v1/user-tokens/oauth/callback`；当前自动化测试覆盖授权码换取、错误处理与一次性 state 流转。
