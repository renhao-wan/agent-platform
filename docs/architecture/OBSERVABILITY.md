# 可观测性：指标、日志与告警

> 决策与取舍见 [决策 12](../decisions/12-可观测性落地.md)；排障顺序约定：**看板发现异常 → 命令行细查（curl 指标 / docker compose logs / logcli）→ 日志定位**。

## 1. 它解决什么问题（使用视角）

平台出问题时，使用者/值班人通常先看到一条用户反馈：「刚才对话报错了」或「预订工具查不到数据」。

1. 用户从管理后台对话调试页的会话栏（或错误信息）拿到一串 `trace`（16 位十六进制），例如 `11ffd88221c607d7`。
2. 用它在 Grafana Explore 或 Loki 里过滤日志：`{service="agent-platform"} |= "11ffd88221c607d7"`，能看到这次请求在平台内做过的每一步（鉴权、契约、检索、工具转发等日志）。
3. 数据库里按 `chat_message.trace_id` 能查到这次对话落库的用户消息、模型回答与工具结果；出站请求头 `X-Trace-Id` 可让业务系统的访问日志与平台对齐。
4. 不需要等用户反馈：Prometheus 规则发现异常后会经 Alertmanager → 转发器把消息发到飞书群（配好 `FEISHU_WEBHOOK_URL` 后），值班人按告警名和说明定位。

## 2. 组件与端口

全部在独立部署仓库 `agent-platform-deploy` 的 `docker-compose.yml` `monitoring` profile 里；端口默认只绑 `127.0.0.1`，不暴露公网。

| 组件 | 容器名 | 默认地址（宿主机回环） | 作用 |
|---|---|---|---|
| 平台 Actuator | agent-platform-app | `127.0.0.1:8081/actuator/prometheus` | 指标暴露；Prometheus 经 compose 内网 `agent-platform:8081` 抓取 |
| Prometheus | agent-platform-prometheus | `127.0.0.1:9090` | 抓取指标、评估 `monitoring/prometheus/alerts.yml` |
| Alertmanager | agent-platform-alertmanager | `127.0.0.1:9093` | 分组、抑制、重试与投递告警 |
| 飞书转发器 | agent-platform-alert-forwarder | `127.0.0.1:9095`（`/healthz`） | Alertmanager webhook → 飞书自定义机器人（关键词 / 签名） |
| Loki | agent-platform-loki | `127.0.0.1:3100` | 日志存储（7 天保留） |
| Promtail | agent-platform-promtail | 无暴露端口 | 经只读 Docker socket 采集全部容器 stdout/stderr |
| Grafana | agent-platform-grafana | `127.0.0.1:3000`（账号 admin，密码为必填的 `GRAFANA_ADMIN_PASSWORD`） | 预置数据源与「agent-platform 总览」看板 |

## 3. 启动与访问

```bash
# 以下命令在部署仓库 agent-platform-deploy（或服务器运行目录 /opt/idtp/agent-platform）执行
# 只起平台栈默认服务（PostgreSQL + agent-platform + admin-ui + gateway）
docker compose up -d

# 同时起可观测性组件（GRAFANA_ADMIN_PASSWORD 必填，compose 缺失即报错）
docker compose --profile monitoring up -d

# 只停 Grafana 省内存（4G 紧张时），其余监控继续工作
docker compose stop grafana
```

> 部署仓库 workflow 默认只启平台、静态页面与 gateway（nginx 入口），不会自动拉起监控，也不会把监控容器当孤儿删除；因此手动停掉的 Grafana 在下次发布后仍保持停止。需要监控时在服务器手动执行一次 `docker compose --profile monitoring up -d --no-build`。
>
> 注意：Docker Compose 在按 profile 过滤之前会解析全部服务，所以 `GRAFANA_ADMIN_PASSWORD` 的 `:?` 校验对**任何** compose 命令都生效——即使不启用 monitoring profile，`.env` 也必须设置这一项（否则 `docker compose up -d` 发布也会直接报错）。

`.env` 里配置飞书告警与 Grafana 密码（照 `.env.example`）：

```dotenv
FEISHU_WEBHOOK_URL=https://open.feishu.cn/open-apis/bot/v2/hook/xxxx
# 机器人安全设置：开了「签名校验」填 SECRET；开了「自定义关键词」填 KEYWORD
FEISHU_WEBHOOK_SECRET=
FEISHU_WEBHOOK_KEYWORD=告警
# 必填（compose 解析全部服务时用 :? 校验，缺失或为空直接报错；即使暂不启用监控也要设置）
GRAFANA_ADMIN_PASSWORD=改成强密码
```

远程服务器经 SSH 隧道访问（不开放公网端口）：

```bash
ssh -L 3000:127.0.0.1:3000 -L 9090:127.0.0.1:9090 -L 8081:127.0.0.1:8081 user@server
# 然后本机浏览器打开 http://127.0.0.1:3000（Grafana）、http://127.0.0.1:9090（Prometheus）
```

## 4. traceId 贯通

```
浏览器 / API 客户端
   │ POST /api/v1/chat
   ▼
TraceIdFilter（最高优先级）── 生成 16 位十六进制 traceId，写入 MDC 与响应头 X-Trace-Id
   │
   ├─ 日志格式 [%X{traceId:-}]：[11ffd88221c607d7] [agent-loop-1] ...
   ├─ ChatController 取出 traceId，进 agent-loop 线程时重新放入 MDC
   │     ├─ SSE 每条事件 data 里带 "traceId"
   │     ├─ chat_message.trace_id 落库（appendMessage 从 MDC 取）
   │     └─ GenericHttpForwarder 出站带 X-Trace-Id（只覆盖到平台出站边界）
   └─ 请求结束/异常时清理 MDC（线程复用不串号）
```

- 不采信客户端传入的 `X-Trace-Id`；动态任务（契约定时对账、知识索引）不在请求上下文里，日志中 traceId 为空。
- 飞书入口没有 HTTP 请求上下文：`FeishuMessageHandler` 为每条入站私聊消息生成新的 traceId 写入 MDC，`ChatTurnService` 在 `agent-loop` 线程沿用同一个值；卡片创建/更新/收尾失败等日志都带 `[traceId]`，`chat_message.trace_id` 同样落库，可按 traceId 从飞书入站日志追到 LLM、工具与出站请求。
- 查法：

```bash
# 命令行直接看容器日志
docker logs agent-platform-app 2>&1 | grep 11ffd88221c607d7

# Loki HTTP API（本机）
curl -sG http://127.0.0.1:3100/loki/api/v1/query_range \
  --data-urlencode 'query={service="agent-platform"} |= "11ffd88221c607d7"' \
  --data-urlencode 'limit=50'

# 有 logcli 时
logcli --addr=http://127.0.0.1:3100 query '{service="agent-platform"} |= "11ffd88221c607d7"'

# 数据库按 traceId 查对话消息
docker exec agent-platform-pgvector psql -U postgres -d agent_platform \
  -c "SELECT id, role, left(content,40), tool_name, trace_id FROM chat_message WHERE trace_id='11ffd88221c607d7' ORDER BY id;"
```

- Grafana 看板底部的 Loki 日志面板默认查 `{service="agent-platform"}`；把 `|= "<traceId>"` 加到查询里即可下钻。

## 5. 指标清单

除 Spring Boot / Micrometer 自带的 JVM、HikariCP、`http.server.requests`（按 `uri`/`status`/`outcome`）等，平台自定义指标如下（Prometheus 名以 `/actuator/prometheus` 为准）：

| 指标（Micrometer 名 → Prometheus 名） | 类型 | 标签 | 含义 |
|---|---|---|---|
| `platform.chat.turns` → `platform_chat_turns_total` | Counter | `result` | 一轮对话的结束原因：answer / empty_output / max_steps / client_closed / error |
| `platform.chat.duration` → `platform_chat_duration_seconds_*` | Timer | `result` | 一轮对话耗时 |
| `platform.chat.rejected` → `platform_chat_rejected_total` | Counter | `reason` | 请求被拒：forbidden（会话不属于当前用户）/ session_locked（同会话并发）/ executor_saturated（线程池+队列满） |
| `platform.llm.calls` → `platform_llm_calls_total` | Counter | `model`, `result` | 模型调用成功 / 失败次数 |
| `platform.llm.duration` → `platform_llm_duration_seconds_*` | Timer | `model`, `result` | 模型单轮决策耗时 |
| `platform.contract.sync` → `platform_contract_sync_total` | Counter | `source`, `result` | 契约对账次数（OK / FAILED / CONFLICT / BUSY） |
| `platform.contract.sync.duration` → `platform_contract_sync_duration_seconds_*` | Timer | `source`, `result` | 契约对账耗时 |
| `platform.contract.breaking` → `platform_contract_breaking_total` | Counter | `source`, `type` | 契约破坏性变更（只告警不阻断） |
| `knowledge.search.requests` → `knowledge_search_requests_total` | Counter | `role`, `mode` | 知识检索次数（vector / keyword / empty / error） |
| `knowledge.search.duration` → `knowledge_search_duration_seconds_*` | Timer | `mode` | 知识检索耗时 |
| `knowledge.embedding.calls` → `knowledge_embedding_calls_total` | Counter | `model`, `result` | embedding 调用成功 / 失败（索引与检索共用） |
| `knowledge.embedding.duration` → `knowledge_embedding_duration_seconds_*` | Timer | `model`, `result` | embedding 调用耗时 |

> P95 告警依赖 `_bucket`：`application.yml` 的 `management.metrics.distribution.percentiles-histogram` 已为上述 Timer 与 `http.server.requests` 开启；新增参与 P95 的 Timer 时要同步加进去。Micrometer 默认桶上限约 30s，`maximum-expected-value` 已把 `platform.llm.duration` 放宽到 120s、`platform.chat.duration` 放宽到 300s，避免长耗时样本落进 `+Inf` 造成 P95 低报；新增长耗时 Timer 时同样要按超时上限设置。

## 6. 告警规则

规则文件 `monitoring/prometheus/alerts.yml`，投递链路 Prometheus → Alertmanager（`monitoring/alertmanager/alertmanager.yml`）→ `alert-forwarder:9095/webhook` → 飞书机器人。

| 告警名 | 条件（简述） | 级别 | 排查方向 |
|---|---|---|---|
| `PlatformDown` | `up{job="agent-platform"} == 0` 持续 1m | critical | `docker compose ps` / `logs agent-platform-app` |
| `HighHttpErrorRate` | 5xx 占比 > 5%（近 5m，最低流量门槛 0.01 req/s）持续 2m | warning | 看 `http_server_requests_seconds_count{status=~"5.."}` 的 uri，结合日志 traceId |
| `HighApiLatency` | 非 `/api/v1/chat` 接口 P95 > 2s 持续 5m | warning | 对比宿主资源、DB 慢查询、外部调用 |
| `ChatExecutorSaturated` | 5m 内 `platform_chat_rejected_total{reason="executor_saturated"}` 增长 | warning | 线程池 8 + 队列 64 已满：慢请求堆积或突发流量，看 `platform_chat_duration` 与历史日志 |
| `ChatErrorRateHigh` | 对话回合 error 占比 > 20%（近 5m 且流量 > 0.005 turn/s）持续 2m | warning | 先看同期的 `LlmFailureSpike`，再看日志 |
| `LlmFailureSpike` | 5m 内 `platform_llm_calls_total{result="failure"}` ≥ 3 | warning | 检查 `LLM_API_KEY`、余额/配额、供应商状态；日志里有具体异常 |
| `ContractSyncFailing` | 15m 内 `platform_contract_sync_total{result=~"FAILED\|CONFLICT"}` ≥ 2 | warning | 业务系统是否可达、契约地址是否正确；失败时工具表保留 last-known-good（决策 08） |
| `KnowledgeSearchErrors` | 10m 内 `knowledge_search_requests_total{mode="error"}` > 0 | warning | 向量库连接、embedding 凭证与配额 |
| `KnowledgeEmbeddingFailures` | 10m 内 `knowledge_embedding_calls_total{result="failure"}` > 0 | warning | `EMBEDDING_API_KEY`、`EMBEDDING_BASE_URL`、供应商配额 |

告警恢复（`resolved`）同样会推送（`send_resolved: true`）。阈值是初值，可按真实流量调整 `alerts.yml` 后 `docker compose restart prometheus`（或 `POST /-/reload` 需开启 lifecycle）。

## 7. 演练验收（ROADMAP 阶段 3）

逐项制造故障，按「看板/告警发现 → 命令行细查 → 日志定位」走一遍：

1. **停业务后台**：停掉 `business-systems`（或让 8090 不可达）→ 等下一轮对账（默认 5 分钟）或 `POST /admin/sources/sync`，`platform_contract_sync_total{result="FAILED"}` 增长；15 分钟内 ≥ 2 次触发 `ContractSyncFailing`；同时 `GET /admin/sources` 可看到来源状态 FAILED 但 `tool_definition` 仍保留 last-known-good 工具。
2. **错 LLM Key**：把 `.env` 的 `LLM_API_KEY` 改成错误值并重启平台，连续发 3 条对话 → `platform_llm_calls_total{result="failure"}` 增长、告警 `LlmFailureSpike`（及 `ChatErrorRateHigh`）；访问日志里对应 traceId 有完整异常。
3. **压 SSE / 线程池拒绝**：并发发起足够多（>72 个挂起中）的对话请求 → 后续请求收到「系统繁忙，请稍后重试」SSE 错误事件，`platform_chat_rejected_total{reason="executor_saturated"}` 增长并触发 `ChatExecutorSaturated`。
4. **慢请求 / 高延迟**：让业务系统 WireMock 或真实后端延迟返回（读超时 10s 内）→ `platform_llm_duration` / `http_server_requests` 延迟上升，看板 P95 面板可见。
5. **知识库检索 / embedding 失败**：把 `EMBEDDING_API_KEY` 配成无效值或停掉 embedding 供应商 → 启动/手动重建索引时 `knowledge_embedding_calls_total{result="failure"}` 增长（实测 5 篇制度文档全部 401），触发 `KnowledgeEmbeddingFailures`；对话里让模型调用 `search_knowledge` 时 `knowledge_search_requests_total{mode="error"}` 增长，触发 `KnowledgeSearchErrors`。
6. **确认挂起被重启清空**：发起需要确认的敏感操作（如取消预订）进入 `confirm_request` 等待，重启平台 → 挂起项随内存丢失按拒绝处理（`ConfirmManager` 单实例内存语义安全）；从日志中能看到重启前 traceId 的 confirm 记录与重启后的会话行为。
7. **飞书告警闭环**：配好 `FEISHU_WEBHOOK_URL`（及关键词/签名），重复上面任一故障 → 飞书群收到带关键词的告警消息，恢复后收到 resolved 消息；未配置 webhook 时转发器日志打印 `FEISHU_WEBHOOK_URL is not configured` 并返回 503。

常用命令行兜底：

```bash
curl -s http://127.0.0.1:8081/actuator/prometheus | grep -E '^(platform_|knowledge_|http_server_requests_seconds_count)'
curl -s http://127.0.0.1:9090/api/v1/alerts
curl -s http://127.0.0.1:9093/api/v2/alerts
docker compose logs --tail=100 agent-platform-app
docker compose logs --tail=50 agent-platform-alert-forwarder
```

## 8. 资源与边界

- 监控组件只在 `monitoring` profile 启动，且不在发布 workflow 的默认启动范围内（默认只启平台、静态页面与 gateway）；内存粗算（ROADMAP 阶段 3）：Prometheus 200–300M、Loki 200–300M、Promtail ~50M、Alertmanager ~50M、转发器 ~30M、Grafana 200–300M，全开约 0.7–1.1G；compose 已设 `mem_limit` 防失控（Prometheus 300m、Loki 300m、Grafana 300m、Promtail 128m、Alertmanager 100m、转发器 64m），4G 紧张时 `docker compose stop grafana` 用命令行兜底。
- 日志保留 7 天（Loki compactor）；Prometheus TSDB 保留 15 天（compose 启动参数）。
- **Promtail 挂载 Docker socket 的安全面**：`/var/run/docker.sock:ro` 的 `:ro` 对 Unix socket 并不真正限制写操作，挂上它等同于把宿主机 Docker API 权限交给该容器（可创建/停止容器、挂载宿主机目录）。这是单机自管部署下为免额外组件的已知取舍；不要把该 socket 暴露给不可信容器，对多租户/生产环境建议换成只读代理（如 docker-socket-proxy）或改用容器运行时日志文件采集。
- **不上** Jaeger/Tempo/SkyWalking（无分布式链路追踪）、ELK（内存带不动）；出站 traceId 只覆盖到平台调用业务系统的边界，不要求业务后台配合或改代码。
- 监控端口全部只绑 `127.0.0.1`，经 SSH 隧道访问；Grafana 管理员密码在 compose 中为必填（`GRAFANA_ADMIN_PASSWORD`，缺失直接报错，不再提供 admin/admin 默认值），生产仍应设置强密码并定期更换。
