# 演示环境部署

> 当前未启用。两个仓库的 deploy workflow 只支持手动触发，服务器尚未初始化。
> 启用时按本文完成服务器初始化、`.env` 与 GitHub Secret，再到 Actions 手动运行。

一台云服务器（大陆）跑两套 compose，公网只暴露 80/443：**admin-ui（nginx）是唯一公网入口**，托管管理后台 SPA 并把 `/api/`、`/admin/` 反代到 `agent-platform:8000`（平台端口只绑回环）；Basic Auth 可选，只作用于管理后台页面。有域名后可用 certbot / acme.sh 申请证书，把证书放进 `deploy/certs` 并重启 `admin-ui` 即自动切 HTTPS；暂时没有域名时用 `http://服务器IP/`。飞书机器人门面采用长连接，阶段 0.2 已用 `oapi-sdk-java` 2.8.7 实测长连接 + 卡片回调通过，因此只需平台**出站**访问 `open.feishu.cn:443`，不需要公网回调；若未来改用不支持的 SDK 或形态，再按 ROADMAP 备选方案在 nginx 放行回调路径与 443 入站。

```
GitHub Actions
  ├─ agent-platform-admin-ui 仓库：前端路径变更或手动触发 → npm ci + npm run build → 推送管理后台 nginx 镜像
  ├─ agent-platform 仓库：mvn test → 推送平台镜像；手动触发 deploy workflow（输入 admin_ui_tag）→ 同步 compose/运行配置 → 拉取两个镜像启动
  └─ business-systems 仓库：mvn test → 推送 meeting-booking 镜像；同步 stub 与 compose

服务器只保留运行文件，不 clone 任何仓库：
  /opt/idtp/agent-platform/   docker-compose.yml  knowledge/  monitoring/  docker/postgres-init/
                               deploy/certs/  deploy/acme-webroot/  .env
  /opt/idtp/business-systems/ docker-compose.yml  expense/  repair/
```

平台镜像、管理后台 nginx 镜像（前端 dist + nginx 配置由其独立仓库构建并打进镜像）与 `meeting-booking` 镜像都由 Runner 构建、推 GHCR，服务器只 `pull`；两个 WireMock stub 没有业务代码，直接把 `expense/`、`repair/` 目录同步过去。部署编排（compose、监控、证书目录约定、部署文档）统一留在 `agent-platform` 仓库，App 仓库不各自维护一份服务器配置。

## 1. 服务器初始化

安全组入站只开 22（限定来源 IP）和 80/443（签发与续期 Let's Encrypt 证书必须放通 80；有域名后启用 443）。出站放通 `open.feishu.cn:443`（飞书长连接与 Open API，机器人门面/身份交换需要；不需要入站回调时不必暴露额外端口）。

> Docker 发布端口会直接写 iptables，绕过 ufw/firewalld；网络边界必须落在云安全组。

```bash
curl -fsSL https://get.docker.com | sh -s -- --mirror Aliyun
apt install -y rsync
docker compose version

mkdir -p /opt/idtp/agent-platform/deploy/certs /opt/idtp/agent-platform/deploy/acme-webroot \
         /opt/idtp/agent-platform/knowledge /opt/idtp/agent-platform/docker/postgres-init \
         /opt/idtp/agent-platform/monitoring
mkdir -p /opt/idtp/business-systems
```

不需要 git，也不需要 Java / Maven / Node / nginx。

## 2. 平台 `.env`

`/opt/idtp/agent-platform/.env`（`chmod 600`）：

```dotenv
LLM_API_KEY=...
LLM_MODEL=deepseek-flash
LLM_BASE_URL=https://api.deepseek.com
JWT_SECRET=...                      # openssl rand -base64 48
EMBEDDING_API_KEY=...               # 留空则不启用知识库
# 没有域名就留空：nginx 在 80 提供 HTTP；填域名并把证书放进 deploy/certs 后自动启用 HTTPS
DEMO_DOMAIN=
# Basic Auth 可选：两个都非空才启用，只拦管理后台页面（API 仍走 Bearer JWT）
# BASIC_AUTH_USER=demo
# BASIC_AUTH_HASH='$apr1$...'       # 单引号！哈希里的 $ 会被 compose 当作变量插值
# 入口端口与平台端口（平台 8000 只绑回环，公网只经 nginx）
# HTTP_PORT_BINDING=80:80
# HTTPS_PORT_BINDING=443:443
# APP_PORT_BINDING=127.0.0.1:8000:8000
# PG_PORT_BINDING=127.0.0.1:5433:5432
# DB_USERNAME=postgres                # 默认 postgres
# DB_PASSWORD=postgres                # 生产务必改强密码，并同步修改上面的 PostgreSQL 密码
# 飞书机器人门面与身份交换（可选）：同一个企业自建应用的凭证；留空则飞书门面不装配
# 权限：im:message、im:message:send_as_bot、cardkit:card:write；事件与回调订阅选长连接
# FEISHU_APP_ID=cli_xxx
# FEISHU_APP_SECRET=...
# 可观测性：飞书自定义机器人 webhook 与 Grafana 管理员密码（webhook 仅在启用 monitoring 时用到）
# FEISHU_WEBHOOK_URL=https://open.feishu.cn/open-apis/bot/v2/hook/...
# FEISHU_WEBHOOK_SECRET=
# FEISHU_WEBHOOK_KEYWORD=告警
GRAFANA_ADMIN_PASSWORD=改成强密码    # 必填：compose 解析全部服务时校验，任何 compose 命令都必须设置
```

生成 Basic Auth 哈希（nginx 支持 APR1 与 bcrypt；任选其一，推荐 `openssl passwd -apr1`）：

```bash
openssl passwd -apr1 '换成强密码'
# 或沿用 bcrypt：
# python3 -c "import bcrypt; print(bcrypt.hashpw(b'换成强密码', bcrypt.gensalt()).decode())"
```

> Basic Auth 只拦管理后台静态页面（`/` 与 `/assets/`）。`/api/`、`/admin/` 不启用 Basic Auth——前端 fetch 会带 `Authorization: Bearer <JWT>`，若 nginx 同时要求 Basic 会与 Bearer 冲突；API 安全由平台 JWT + RBAC（以及前面的 Basic Auth 隐藏 UI）保证。不需要 Basic Auth 时把两项留空即可。

### TLS（certbot 或 acme.sh，二选一）

未放证书时 `admin-ui` 按 HTTP 监听 80。证书就绪后需要重启 `admin-ui`（启动脚本会把证书探测复制到容器运行目录并切换到 HTTPS，80 只保留 ACME 与 `/healthz`，其余 301 到 443）。

**方式 A：certbot + webroot**

```bash
apt install -y certbot
mkdir -p /opt/idtp/agent-platform/deploy/acme-webroot/.well-known/acme-challenge
certbot certonly --webroot -w /opt/idtp/agent-platform/deploy/acme-webroot \
  -d demo.example.com \
  --config-dir /opt/idtp/agent-platform/deploy/certs \
  --work-dir /var/lib/letsencrypt --logs-dir /var/log/letsencrypt
```

证书会写到 `deploy/certs/live/demo.example.com/`；在 `.env` 设置 `DEMO_DOMAIN=demo.example.com`，然后重启入口：

```bash
cd /opt/idtp/agent-platform && docker compose restart admin-ui
```

自动续期（certbot 自带 systemd timer 会执行 `certbot renew`；自定义了 config-dir，需要让续期同样指定参数）：

```bash
certbot renew --config-dir /opt/idtp/agent-platform/deploy/certs \
  --deploy-hook "cd /opt/idtp/agent-platform && docker compose restart admin-ui"
```

**方式 B：acme.sh + webroot**

```bash
curl https://get.acme.sh | sh -s email=you@example.com
~/.acme.sh/acme.sh --issue -d demo.example.com -w /opt/idtp/agent-platform/deploy/acme-webroot
~/.acme.sh/acme.sh --install-cert -d demo.example.com \
  --fullchain-file /opt/idtp/agent-platform/deploy/certs/fullchain.pem \
  --key-file /opt/idtp/agent-platform/deploy/certs/privkey.pem \
  --reloadcmd "cd /opt/idtp/agent-platform && docker compose restart admin-ui"
```

acme.sh 安装后证书是平铺的 `deploy/certs/fullchain.pem` / `privkey.pem`，入口脚本会优先探测这对文件，`DEMO_DOMAIN` 可留空。

## 3. GHCR 可见性

三个仓库首次推送镜像后，到 GitHub → Packages 把三个包设为 public：

- `agent-platform`
- `agent-platform-admin-ui`
- `business-systems/meeting-booking`

否则服务器 `docker pull` 会 401。镜像里只有代码、jar / 前端静态产物与 nginx 配置，不含 `.env`。

> 大陆服务器拉 `ghcr.io` 可能较慢；实测经常超时的话，把各仓库 workflow 里的镜像地址换成阿里云 ACR 并加登录步骤。

## 4. GitHub Secret

两个仓库都要配（Settings → Secrets and variables → Actions）：

| 名称 | 用途 |
|---|---|
| `SSH_HOST` / `SSH_USER` / `SSH_PORT` | 服务器登录（端口可省略，默认 22） |
| `SSH_KEY` | 部署专用私钥（无 passphrase） |

```bash
ssh-keygen -t ed25519 -C "github-actions-idtp" -f ~/.ssh/idtp_deploy -N ""
# 公钥追加到服务器 ~/.ssh/authorized_keys，私钥内容填入 SSH_KEY
```

## 5. 首次部署

先部署业务系统，再部署平台（平台启动时拉三个系统的契约，业务系统不在会等到下一轮对账）：

1. `business-systems` 推 `main`：测试 → 构建 booking 镜像 → 同步 stub 目录与 compose → 拉镜像启动。
2. `agent-platform-admin-ui` 推 `main`（或 Actions 手动触发）：`npm ci && npm run build` → 构建并推送 `agent-platform-admin-ui` 镜像；记下本次 commit sha（或使用 `latest`）。
3. `agent-platform` Actions → Run workflow：填写 `admin_ui_tag`（推荐填第 2 步的 commit sha）→ 测试 → 构建平台镜像 → 同步 compose/knowledge/postgres-init/monitoring → 拉取 `agent-platform` 与对应 tag 的 `agent-platform-admin-ui` 镜像启动 → 探活（平台 `/ping` 与 nginx `/healthz`）。

打开 `http://服务器IP/`（或配置证书后的 `https://域名/`）：若启用 Basic Auth 会先弹出认证框；登录后进入管理后台，发送一句话，SSE 事件应逐条出现，而不是等回答结束一次性刷出。入口有问题时看 `docker compose logs admin-ui`，平台问题看 `docker compose logs agent-platform`。

## 6. 更新与回滚

- 平台：在 `agent-platform` 仓库手动触发 workflow，服务器按新的 sha tag 拉 `agent-platform` 与 `admin_ui_tag` 指定的 `agent-platform-admin-ui` 镜像；nginx 配置随前端镜像发布，不需要在服务器上改配置文件。
- 管理后台：在 `agent-platform-admin-ui` 仓库推送 `main`（仅前端路径变更时自动构建）或手动触发 Actions，只构建并推送镜像；随后在平台仓库触发发布并在 `admin_ui_tag` 填入前端 commit sha。
- 业务系统：同样推 `main`。stub 目录和 compose 由 rsync 同步（`--delete`，仓库里删掉的文件不会残留）。
- 回滚：用上一个 commit 的 sha 作为 tag 启动对应服务。

```bash
cd /opt/idtp/agent-platform
APP_IMAGE=ghcr.io/<owner>/agent-platform:<上一个 sha> \
ADMIN_UI_IMAGE=ghcr.io/<owner>/agent-platform-admin-ui:<上一个 sha> \
docker compose up -d

cd /opt/idtp/business-systems
BOOKING_IMAGE=ghcr.io/<owner>/business-systems/meeting-booking:<上一个 sha> docker compose up -d
```

- 备份（演示环境可加 cron）：
  `docker exec agent-platform-pgvector pg_dump -U postgres agent_platform | gzip > backup-agent-platform.sql.gz`
  `docker exec agent-platform-pgvector pg_dump -U postgres knowledge | gzip > backup-knowledge.sql.gz`

## 7. 首次部署后改密码

`admin/admin123`、`staff01/staff123` 是公开的。管理后台「用户管理」页可新建账号、停用/改角色，但没有改密接口；直接在数据库更新哈希：

```bash
python3 - <<'PY'
import base64, hashlib, os
password = "换成强密码"
salt = os.urandom(16)
dk = hashlib.pbkdf2_hmac("sha256", password.encode(), salt, 210000, 32)
print(f"pbkdf2$210000${base64.b64encode(salt).decode()}${base64.b64encode(dk).decode()}")
PY
```

```bash
docker exec -i agent-platform-pgvector psql -U postgres -d agent_platform \
  -c "UPDATE app_user SET password_hash='<上面的输出>' WHERE username='admin';"
```

## 8. 边界

- 这是单实例演示环境：没有多副本、共享确认状态、工具级限流与审计配额。
- Basic Auth 只隐藏管理后台页面，不替代平台自身的 RBAC；公开演示前仍要改种子密码，并在 LLM 供应商侧设置额度上限。
- 没有域名/证书时流量走明文 HTTP，只适合临时验证；有域名后尽快按上文切 HTTPS。
- 平台 8000、Actuator 8081 与全部监控端口只绑服务器回环；公网只暴露 nginx 的 80/443。
- 两个仓库各自独立发布；平台先于业务系统启动时，契约对账会在下一轮自动补齐。

## 9. 设计取舍

| 选择 | 原因 |
|---|---|
| Runner 构建镜像 → GHCR，服务器只 `pull` | 生产机不装 JDK/Maven/Node；管理后台的 dist 与 nginx 配置都在其独立仓库里打进镜像，同一 commit 产出同一镜像；回滚切 sha tag，不重新编译；构建失败不占线上资源 |
| 前后端分仓库，部署编排留在平台仓库 | 前端仓库只负责构建镜像（含其 nginx 入口配置），平台仓库统一持有 compose、监控、证书目录约定与发布流程；发布时用 `admin_ui_tag` 固定前端版本。避免"后端目录里放整套前端"，也避免每个应用各维护一份服务器配置。以后服务变多可再抽独立 deploy/GitOps 仓库 |
| 服务器不 clone，改用 rsync | compose / knowledge / monitoring / postgres-init 是运行时文件；`--delete` 保证仓库里删掉的文档和监控配置不残留。TLS 证书、ACME webroot、`.env` 留在服务器由人工维护，不参与 rsync |
| 业务系统也走同一套 | 避免"平台拉镜像、业务系统在服务器编译"两套心智；booking 的 Maven 构建也移出生产机 |
| 单一 nginx 入口（选型 A） | 80/443 只暴露一个容器：托管 SPA、反代 `/api/` 与 `/admin/`，`/api/v1/chat` 关闭缓冲保证 SSE；Caddy 退场，Basic Auth 与 TLS 都收归 nginx |
| 手动触发 | 演示环境不需要每次 push 都发布；启用自动发布时加回 `push: branches: [main]` |

代价：依赖 GHCR（大陆拉取可能慢，可换 ACR）；三个镜像包要设为 public；`agent-platform` 与 `business-systems` 两个仓库各配一次 SSH Secret（前端仓库只推镜像，不需要服务器密钥）。

## 10. 可观测性（可选，monitoring profile）

监控组件默认不启动，发布 workflow 只启默认服务（pgvector + agent-platform + admin-ui）；`monitoring/` 配置随 workflow 同步，需要监控时在服务器手动启用一次。之后日常发布不会把监控容器当孤儿删除，也不会把你手动停掉的 Grafana 重新拉起：

```bash
cd /opt/idtp/agent-platform
docker compose --profile monitoring up -d --no-build
```

- `GRAFANA_ADMIN_PASSWORD` 在 `.env` 中必填：compose 解析全部服务时用 `:?` 校验，缺失或为空会直接让**任何** compose 命令报错（包括只启默认服务的发布），所以不要等首次启用监控才设置；Grafana 不再有默认 admin/admin 密码。飞书告警还需 `FEISHU_WEBHOOK_URL`（以及机器人开了签名/关键词校验时的 SECRET / KEYWORD），未配 webhook 时转发器日志提示未配置并丢弃告警。
- 监控容器已设内存上限：Prometheus 300m、Loki 300m、Grafana 300m、Promtail 128m、Alertmanager 100m、转发器 64m。
- 所有监控端口（Grafana 3000、Prometheus 9090、Alertmanager 9093、转发器 9095、Loki 3100）以及平台 Actuator 8081 只绑服务器 `127.0.0.1`，经 SSH 隧道访问：`ssh -L 3000:127.0.0.1:3000 -L 9090:127.0.0.1:9090 -L 8081:127.0.0.1:8081 user@server`。
- 4G 内存紧张时 `docker compose stop grafana`（后续发布不会自动拉起），用 `curl 127.0.0.1:8081/actuator/prometheus`、`docker compose logs`、Loki HTTP API 兜底。
- 指标清单、告警规则与演练步骤见 [docs/architecture/OBSERVABILITY.md](../docs/architecture/OBSERVABILITY.md)；选型见 [决策 12](../docs/decisions/12-可观测性落地.md)。

## 11. 飞书机器人门面（可选）

- 服务器 `.env` 配置 `FEISHU_APP_ID` / `FEISHU_APP_SECRET`（同一个企业自建应用同时服务机器人门面与 `/api/v1/auth/exchange`）；容器启动后应用日志出现 `飞书长连接已就绪` 表示连上；不配则整个 `feishu/` 不装配，平台照常运行。
- 飞书开放平台：企业自建应用添加机器人能力，开通 `im:message`、`im:message:send_as_bot`、`cardkit:card:write`；「事件与回调」订阅方式选**长连接**，订阅 `im.message.receive_v1` 与 `card.action.trigger`，发布版本。平台侧无需额外入站端口（阶段 0.2 已实测长连接卡片回调通过）。
- 用户绑定：管理员可在管理后台「入站身份绑定」页绑定，或调用 `PUT /admin/identities/feishu/{open_id}`（`userId` 为平台用户 id，例如 `staff01` 对应 2）；出站业务系统账号在「业务系统映射」页维护。未绑定的用户私聊机器人会收到「请联系管理员绑定」提示。
- 当前仅支持与机器人**私聊**发文本消息；群聊、非文本消息会收到提示。回复是 CardKit 流式卡片（状态区 + 正文区），敏感操作另发独立确认卡片，点击后 toast 提示并继续执行；回调超时（默认 300 秒）后点击提示「已超时，请重新发起」。
- 实现与约束见 [决策 13](../docs/decisions/13-飞书门面.md)。
