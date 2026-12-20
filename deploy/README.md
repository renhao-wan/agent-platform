# 演示环境部署

> 当前未启用。两个仓库的 deploy workflow 只支持手动触发，服务器尚未初始化。
> 启用时按本文完成服务器初始化、`.env` 与 GitHub Secret，再到 Actions 手动运行。

一台云服务器（大陆）跑两套 compose，公网只暴露 80/443，Caddy 做入口与 Basic Auth。有域名后自动启用 HTTPS；暂时没有域名时用 `http://服务器IP/`。飞书机器人门面采用长连接，阶段 0.2 已用 `oapi-sdk-java` 2.8.7 实测长连接 + 卡片回调通过，因此只需平台**出站**访问 `open.feishu.cn:443`，不需要公网回调；若未来改用不支持的 SDK 或形态，再按 ROADMAP 备选方案在 Caddy 放行回调路径与 443 入站。

```
GitHub Actions（两个仓库各一份，流程相同）
  ├─ mvn test
  └─ 构建镜像 ──▶ ghcr.io/<owner>/…

服务器只保留运行文件，不 clone 任何仓库：
  /opt/idtp/agent-platform/   docker-compose.yml  deploy/Caddyfile  knowledge/  monitoring/  .env
  /opt/idtp/business-systems/ docker-compose.yml  expense/  repair/
```

平台镜像与 `meeting-booking` 镜像都由 Runner 构建、推 GHCR，服务器只 `pull`；两个 WireMock stub 没有业务代码，直接把 `expense/`、`repair/` 目录同步过去。

## 1. 服务器初始化

安全组入站只开 22（限定来源 IP）和 80；有域名后再加 443。出站放通 `open.feishu.cn:443`（飞书长连接与 Open API，机器人门面/身份交换需要；不需要入站回调时不必暴露额外端口）。

> Docker 发布端口会直接写 iptables，绕过 ufw/firewalld；网络边界必须落在云安全组。

```bash
curl -fsSL https://get.docker.com | sh -s -- --mirror Aliyun
apt install -y rsync
docker compose version

mkdir -p /opt/idtp/agent-platform/deploy /opt/idtp/agent-platform/knowledge
mkdir -p /opt/idtp/business-systems
```

不需要 git，也不需要 Java / Maven。

## 2. 平台 `.env`

`/opt/idtp/agent-platform/.env`（`chmod 600`）：

```dotenv
LLM_API_KEY=...
LLM_MODEL=deepseek-flash
LLM_BASE_URL=https://api.deepseek.com
JWT_SECRET=...                      # openssl rand -base64 48
EMBEDDING_API_KEY=...               # 留空则不启用知识库
DEMO_DOMAIN=                        # 没有域名就留空，Caddy 用 :80
BASIC_AUTH_USER=demo
BASIC_AUTH_HASH='$2a$14$...'        # 单引号！bcrypt 里的 $ 会被 compose 当作变量插值
APP_PORT_BINDING=127.0.0.1:8000:8000
PG_PORT_BINDING=127.0.0.1:5433:5432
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
GRAFANA_ADMIN_PASSWORD=改成强密码    # 必填：compose 解析全部服务时校验，只启 --profile prod 也必须设置
```

生成 Basic Auth 哈希：

```bash
docker run --rm caddy:2-alpine caddy hash-password --plaintext '换成强密码'
```

> 有域名后把 `DEMO_DOMAIN` 改成域名，再在服务器执行一次 `cd /opt/idtp/agent-platform && docker compose --profile prod up -d caddy`，Caddy 会自动申请证书并切到 HTTPS。

## 3. GHCR 可见性

两个仓库首次推送镜像后，到 GitHub → Packages 把两个包设为 public：

- `agent-platform`
- `business-systems/meeting-booking`

否则服务器 `docker pull` 会 401。镜像里只有代码与 jar，不含 `.env`。

> 大陆服务器拉 `ghcr.io` 可能较慢；实测经常超时的话，把两个 workflow 里的镜像地址换成阿里云 ACR 并加登录步骤。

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
2. `agent-platform` 推 `main`：测试 → 构建平台镜像 → 同步 compose/Caddyfile/knowledge/postgres-init/monitoring → 拉镜像启动 → 探活。

打开 `http://服务器IP/`（或域名）应弹出 Basic Auth；登录后发一句话，SSE 事件应逐条出现，而不是等回答结束一次性刷出。入口有问题时看 `docker compose --profile prod logs caddy`。

## 6. 更新与回滚

- 平台：推送 `main` 即自动发布，服务器按新的 sha tag 拉镜像。
- 业务系统：同样推 `main`。stub 目录和 compose 由 rsync 同步（`--delete`，仓库里删掉的文件不会残留）。
- 回滚：用上一个 commit 的 sha 作为 tag 启动对应服务。

```bash
cd /opt/idtp/agent-platform
APP_IMAGE=ghcr.io/<owner>/agent-platform:<上一个 sha> docker compose --profile prod up -d

cd /opt/idtp/business-systems
BOOKING_IMAGE=ghcr.io/<owner>/business-systems/meeting-booking:<上一个 sha> docker compose up -d
```

- 备份（演示环境可加 cron）：
  `docker exec agent-platform-pgvector pg_dump -U postgres agent_platform | gzip > backup-agent-platform.sql.gz`
  `docker exec agent-platform-pgvector pg_dump -U postgres knowledge | gzip > backup-knowledge.sql.gz`

## 7. 首次部署后改密码

`admin/admin123`、`staff01/staff123` 是公开的。项目没有改密接口，直接更新哈希：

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
- Basic Auth 挡的是陌生访问，不替代平台自身的 RBAC；公开演示前仍要改种子密码，并在 LLM 供应商侧设置额度上限。
- 没有域名时 Basic Auth 走明文 HTTP，只适合临时验证；有域名后尽快切 HTTPS。
- 两个仓库各自独立发布；平台先于业务系统启动时，契约对账会在下一轮自动补齐。

## 9. 设计取舍

| 选择 | 原因 |
|---|---|
| Runner 构建镜像 → GHCR，服务器只 `pull` | 生产机不装 JDK/Maven；同一 commit 产出同一镜像；回滚切 sha tag，不重新编译；构建失败不占线上资源 |
| 服务器不 clone，改用 rsync | compose/Caddyfile/knowledge/stub 是运行时文件，不是要构建的源码；`--delete` 保证仓库里删掉的文档和 stub 不残留 |
| 业务系统也走同一套 | 避免"平台拉镜像、业务系统在服务器编译"两套心智；booking 的 Maven 构建也移出生产机 |
| 手动触发 | 演示环境不需要每次 push 都发布；启用自动发布时加回 `push: branches: [main]` |

代价：依赖 GHCR（大陆拉取可能慢，可换 ACR）；两个镜像包要设为 public；两个仓库各配一次 SSH Secret。

## 10. 可观测性（可选，monitoring profile）

监控组件默认不启动，发布 workflow 只启 `--profile prod`（平台 + Caddy）；`monitoring/` 配置随 workflow 同步，需要监控时在服务器手动启用一次。之后日常发布不会把监控容器当孤儿删除，也不会把你手动停掉的 Grafana 重新拉起：

```bash
cd /opt/idtp/agent-platform
docker compose --profile monitoring up -d --no-build
```

- `GRAFANA_ADMIN_PASSWORD` 在 `.env` 中必填：compose 解析全部服务时用 `:?` 校验，缺失或为空会直接让**任何** compose 命令报错（包括只启 `--profile prod` 的发布），所以不要等首次启用监控才设置；Grafana 不再有默认 admin/admin 密码。飞书告警还需 `FEISHU_WEBHOOK_URL`（以及机器人开了签名/关键词校验时的 SECRET / KEYWORD），未配 webhook 时转发器日志提示未配置并丢弃告警。
- 监控容器已设内存上限：Prometheus 300m、Loki 300m、Grafana 300m、Promtail 128m、Alertmanager 100m、转发器 64m。
- 所有监控端口（Grafana 3000、Prometheus 9090、Alertmanager 9093、转发器 9095、Loki 3100）以及平台 Actuator 8081 只绑服务器 `127.0.0.1`，经 SSH 隧道访问：`ssh -L 3000:127.0.0.1:3000 -L 9090:127.0.0.1:9090 -L 8081:127.0.0.1:8081 user@server`。
- 4G 内存紧张时 `docker compose stop grafana`（后续发布不会自动拉起），用 `curl 127.0.0.1:8081/actuator/prometheus`、`docker compose logs`、Loki HTTP API 兜底。
- 指标清单、告警规则与演练步骤见 [docs/architecture/OBSERVABILITY.md](../docs/architecture/OBSERVABILITY.md)；选型见 [决策 12](../docs/decisions/12-可观测性落地.md)。

## 11. 飞书机器人门面（可选）

- 服务器 `.env` 配置 `FEISHU_APP_ID` / `FEISHU_APP_SECRET`（同一个企业自建应用同时服务机器人门面与 `/api/v1/auth/exchange`）；容器启动后应用日志出现 `飞书长连接已就绪` 表示连上；不配则整个 `feishu/` 不装配，平台照常运行。
- 飞书开放平台：企业自建应用添加机器人能力，开通 `im:message`、`im:message:send_as_bot`、`cardkit:card:write`；「事件与回调」订阅方式选**长连接**，订阅 `im.message.receive_v1` 与 `card.action.trigger`，发布版本。平台侧无需额外入站端口（阶段 0.2 已实测长连接卡片回调通过）。
- 用户绑定：管理员拿到员工 `open_id` 后调用 `/admin/identities/feishu/{open_id}` 绑定平台账号（`userId` 为平台用户 id，例如 `staff01` 对应 2）；出站业务系统账号仍由 `/admin/mappings` 维护。未绑定的用户私聊机器人会收到「请联系管理员绑定」提示。
- 当前仅支持与机器人**私聊**发文本消息；群聊、非文本消息会收到提示。回复是 CardKit 流式卡片（状态区 + 正文区），敏感操作另发独立确认卡片，点击后 toast 提示并继续执行；回调超时（默认 300 秒）后点击提示「已超时，请重新发起」。
- 实现与约束见 [决策 13](../docs/decisions/13-飞书门面.md)。
