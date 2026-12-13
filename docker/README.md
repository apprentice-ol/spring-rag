# Docker 部署总览（唯一入口文档）

本机开发、服务器部署、端口、账号、常见运维都从这里查。
**本地公共中间件已收编 `docker-infra`（2026-11-03）**：PG/Redis/MySQL/RustFS/OO/ES/Langfuse/otel-collector 等
跨项目共用件统一在 `D:\03_developtools\21_docker-desktop\docker-infra\`（按中间件类型分组，启停命令见其 README）；
本目录只剩 **app 一个业务服务**、**系统指标采集器 metrics-collector** 与镜像构建源，本地 compose 与 dev 服务器 compose 有意保持独立，公共服务不再重复定义。
compose 文件统一在 `docker/` 下；**所有命令在项目根执行、必须带 `--project-directory .`**（否则项目名会推断成 `docker`）。

**环境词表（四词制，与 `.claude/pipeline/pipeline.yml` 的 `deploy.targets` 一一对应）**：
`local`（开发·IDE 裸跑）· `docker`（docker 开发·本机 compose，本文主场景）· `dev`（测试·服务器）· `prod`（正式·预留）。

## 文件地图

```
docker/
├── README.md                                # 本文档
├── docker-compose.yml                       # docker 开发编排（app + metrics-collector 两个服务；中间件与 otel-collector 都走 docker-infra 的宿主端口）
├── docker-compose.dev.yml                   # dev 测试环境编排（服务器，自带中间件定义和 metrics-collector；无 otel-collector/langfuse，app 直连 OpenObserve）
├── metrics-collector/otel-collector.yaml    # 系统指标采集器配置：主机 / 容器 / PostgreSQL / Redis / 服务探测 → OpenObserve（启动见 docs/deploy.md 6.1）
├── app/Dockerfile                           # 应用运行时镜像（build context=项目根，COPY jar + lib/）
├── postgres/Dockerfile                      # pg16 + pgvector + pg_search 自定义镜像（BM25 关键词检索）
│                                            #   ⚠️ 双重角色：dev 服务器构建用 + 本地 infra-postgres 也引用该镜像（勿删）
├── postgres/01-pg-search.sql                # 首启自动建扩展
├── postgres/README.md                       # pg-search.deb（~68MB，不入 git）下载放置说明 ⚠️ 构建前置
├── postgres/pg-search.deb                   # 手动放置（gitignore *.deb）
└── nginx/                                   # dev 服务器反代配置（见 docs/deploy.md）
# otel-collector 已迁 docker-infra/otel-collector/（OTLP 扇出 OO+Langfuse，:4318）

项目根（compose 命令的固定执行位置）
├── .env / .env.example                      # 凭据与账号（三方共用：compose 自动注入 / Spring config.import / 本地裸跑）
├── .dockerignore                            # app 镜像 build context 排除项（按根目录生效）
├── .mvn/settings.xml                        # Maven 仓库镜像配置（-s 指定）
└── scripts/build-local.sh                   # 构建产物：前端 dist 进 jar → 瘦 jar + lib/（platform-bootstrap/target/）
```

## 端口一览

| 端口 | 服务 | 说明 |
|---|---|---|
| 9081 | app | 前端 + API（context-path `/api/rag`；Knife4j `doc.html`） |

其余本地端口（4318 otel-collector / 5432 PG / 6379·6380 Redis / 3306·3307·13306·13307 MySQL /
9000 RustFS / 5080 OO / 9200+5601 ES / 3000 Langfuse…）由 **docker-infra** 提供，总表见其 README。

## 本机启动（docker 环境）

```bash
# ① 前置：起 docker-infra 在用组（postgres/redis/rustfs/openobserve；命令见 docker-infra/README.md）
#    首次还需见 docker/postgres/README.md 下载 pg-search.deb 构建镜像（infra-postgres 依赖同一镜像）
# ② 凭据：cp .env.example .env，填 DEEPSEEK_API_KEY / BAILIAN_API_KEY（LANGFUSE_AUTH 可选）
# ③ 构建产物（前置 JDK 21 + Node）——产物落 platform-bootstrap/target/（瘦 jar + lib/），
#    Dockerfile 直接 COPY 该路径（唯一事实源，不再向根目录另存副本）
bash scripts/build-local.sh
# ④ 起 app（项目根执行；全部依赖经 host.docker.internal 连 infra 宿主端口，前置含 infra otel-collector）
docker compose --project-directory . -f docker/docker-compose.yml up -d --build
# ⑤（可选）系统指标采集器：「系统状态监控」仪表盘里主机 / 容器 / PostgreSQL / Redis 面板的数据来源，用 .env 的 OO_USERNAME / OO_PASSWORD
docker compose --project-directory . -f docker/docker-compose.yml up -d --no-deps metrics-collector
```

- 访问 `http://localhost:9081/api/rag/`（前端已打进 jar）；Knife4j：`/api/rag/doc.html`
- ④ 不写服务名时采集器（⑤）会跟着一起起；只想起 app 就在命令末尾写 `app`
- Langfuse（可选）：`docker compose -f <docker-infra>/langfuse/docker-compose.yml up -d`
  → `localhost:3000` 首启注册 admin → 项目设置拿 pk/sk → 填 `.env` 的 `LANGFUSE_AUTH`（base64(pk:sk)）
- 本地 IDEA 裸跑 app：collector 在 `localhost:4318`，根 `.env` 被自动读取（application.yaml `spring.config.import`）

## 平台鉴权与 MCP 访问控制（按 `.env` 开关）

默认是**免登态**（`RAG_AUTH_ENABLED=false`）：不设 `RAG_AUTH_ENABLED` 或留空即是，所有访问者都是持有全部权限的 `local-admin`。
对外部署前在 `.env` 里打开登录（变量说明见 `.env.example` 末尾两节，compose 已透传）：

| 变量 | 说明 |
|---|---|
| `RAG_AUTH_ENABLED=true` | 开启后所有接口要登录；匿名 401、越权 403 |
| `RAG_AUTH_JWT_SECRET` | **必须填一个固定值**，留空则每次启动随机生成，重启后所有人掉线 |
| `RAG_AUTH_ADMIN_PASSWORD` / `RAG_AUTH_USER_PASSWORD` | 首次启动（用户表为空）时用它创建 `admin` / `user`；之后改环境变量不再影响登录，改密码和建用户都在页面「系统管理」里做 |
| `RAG_AUTH_LOGIN_PREFILL` | 默认 `false`。`true` 时公开接口 `/system/bootstrap` 带上 `user` 的账号密码，登录页默认填好——**能打开登录页的人都能看到**，只适合内部 / 演示环境；在「系统管理」里改过 `user` 的密码后自动停止下发 |
| `MCP_SERVER_API_KEY` | `/api/rag/mcp` 的访问 Key。不配 = 不做 Key 校验：**免登态下 `/mcp` 完全敞开**，鉴权开启时必须带平台 JWT |
| `MCP_SERVER_API_KEY_OBSERVABILITY_TOOLS` | 默认 `false`。`/mcp` 上的 7 个 `oo_*` 诊断工具读的是全平台日志与链路：调用方是平台用户时要有可观测看板权限；是 API Key 服务身份时只有显式打开这个开关才能调 |

免登态适合本机开发；服务器上（哪怕是 dev）建议开启，出厂 `USER` 角色只有对话和文档阅读等 12 个权限点。

## dev 测试环境部署（服务器）

> 逐步操作手册（含 Nginx 反代、OO viewer 账号、验证清单、常见问题）见 **[../docs/deploy.md](../docs/deploy.md)**，本节为速览。

```bash
# ① 本地构建产物（产物在 platform-bootstrap/target/，见上节 ③）
bash scripts/build-local.sh

# ② 上传（服务器项目根 = /srv/www/<项目名>；首次部署建议直接用 bash scripts/build-local.sh --package 整包）
scp platform-bootstrap/target/platform-bootstrap-0.0.1-SNAPSHOT.jar root@<SERVER_IP>:/srv/www/springai-rag/platform-bootstrap/target/
scp -r platform-bootstrap/target/lib                                root@<SERVER_IP>:/srv/www/springai-rag/platform-bootstrap/target/
scp .dockerignore root@<SERVER_IP>:/srv/www/springai-rag/
scp -r docker                              root@<SERVER_IP>:/srv/www/springai-rag/   # 含两个 compose + app/Dockerfile + postgres/ 资产 + metrics-collector/ 配置

# ③ 服务器 .env（至少必填；账号类留空回退默认值）
#    SERVER_IP=服务器外网IP
#    DEEPSEEK_API_KEY=... / BAILIAN_API_KEY=...
#    可选覆盖：POSTGRES_USER/PASSWORD、RUSTFS_*、ZO_ROOT_*、OO_VIEWER_*（见 .env.example）

# ④ 启动
docker compose --project-directory . -f docker/docker-compose.dev.yml up -d --build
```

**部署后必做**：
1. OpenObserve 创建 viewer 账号：登录 `http://<IP>:5080`（管理员账号见 .env 的 `ZO_ROOT_*`）→ IAM → 用户
   → 默认展示 root 账号（`ZO_ROOT_USER_EMAIL/PASSWORD`；如需单独展示账号可在 `.env` 配 `OO_VIEWER_*` 覆盖）。前端「链路追踪」页与对话气泡「链路」按钮用它登录。
   2026-12-04 起账号只经 `GET /observe/credentials` 下发给管理员；普通用户只拿到不含账号的 OpenObserve 链接（`GET /observe/links`），打开后仍需自己登录 OpenObserve。
2. 安全组放行 9081（app）/ 5080（OO）/ 9000（rustfs，或用 Nginx `/storage/` 反代后不开）。
3. 系统指标采集器：服务器拉不到采集器镜像，先导入镜像再启动，步骤见 [../docs/deploy.md](../docs/deploy.md) 6.1。
   没导入之前不要用不带服务名的 `up -d --build`（会因为拉不到采集器镜像而失败），只更新应用时在命令末尾写 `app`。

**升级业务代码**：重新 `scripts/build-local.sh` → scp 新 jar（依赖变了才传 lib/）→ `up -d --build app`。
dev 环境 app 经 `TELEMETRY_CONFIG=application-telemetry-dev.yaml` 直连 OpenObserve（无 collector/langfuse），无需额外配置。

## 两个 compose 的差异（改一处记得看另一处）

| 差异点 | docker：docker/docker-compose.yml | dev：docker/docker-compose.dev.yml |
|---|---|---|
| 中间件来源 | docker-infra（宿主端口接入，本项目不定义） | compose 自带（服务器自成体系） |
| otel-collector | ✅ 扇出 OO + Langfuse | ❌ app 直连 OO（`TELEMETRY_CONFIG`） |
| metrics-collector | ✅ 经 host.docker.internal 连 infra，OO 账号取 .env 的 `OO_USERNAME` / `OO_PASSWORD` | ✅ 连 compose 内的服务名，账号同样是 `OO_USERNAME` / `OO_PASSWORD` |
| langfuse | 可选另起（docker-infra/langfuse） | 无 |
| RustFS 公网地址 | `localhost:9000` | `http://${SERVER_IP}/storage`（Nginx 反代） |
| 端口变量 | 固定 | `RUSTFS_PORT` / `APP_PORT` 可覆盖 |
| 数据挂载 | 无（全在 infra） | named volumes + 另挂 `./data`（LiveRAG parquet 缓存） |

## 常见运维

```bash
# 应用日志（服务器；本地把 -f 的文件换成 docker/docker-compose.yml）
docker compose --project-directory . -f docker/docker-compose.dev.yml logs -f app

# 进 PostgreSQL（本地 = docker-infra 的 infra-postgres；服务器 = rag-postgres）
docker exec -it infra-postgres psql -U postgres -d springai_rag   # 本地
docker exec -it rag-postgres psql -U postgres -d springai_rag     # 服务器

# 重启单个服务
docker compose --project-directory . -f docker/docker-compose.dev.yml restart app

# 系统指标采集器（容器名 rag-metrics-collector）：看是否起来、改了配置后重建（只动它自己）
docker logs --tail 20 rag-metrics-collector
docker compose --project-directory . -f docker/docker-compose.dev.yml up -d --no-deps --force-recreate metrics-collector
```

**OpenObserve 频繁 OOM（Exit 137）**：4G 无 swap 宿主机 + WAL 重放内存峰值 + 无 restart 策略导致，
排查证据、compose 内存参数与救活步骤见 [../docs/deploy.md](../docs/deploy.md)「OpenObserve OOM 排查与修复」。

**表结构迁移（重要教训）**：`init.sql` 每次启动都会执行（`spring.sql.init.mode=always`），新增列必须写成幂等形式：

```sql
ALTER TABLE sa_agent_trace ADD COLUMN IF NOT EXISTS trace_id VARCHAR(64);
CREATE INDEX IF NOT EXISTS idx_sa_agent_trace_msg ON sa_agent_trace (message_id);
```

已部署的库若自动迁移未生效（曾发生：sa_agent_trace 缺 `trace_id` 列 → 新轨迹插入报错被吞 → Agent 轨迹分析无新记录），
手动补列即可（幂等可重复执行）：进 psql 后执行上述 ALTER / CREATE INDEX。

**数据卷**：本地中间件数据全在 docker-infra 的 external 卷/bind 目录（见其 README 总表）；本地 compose 自身无卷。
服务器版 `pg-data` 等为 named volumes（down 不删，`down -v` 才删），另挂 `./data`（LiveRAG parquet 放 `data/liverag/` 被应用复用）。
