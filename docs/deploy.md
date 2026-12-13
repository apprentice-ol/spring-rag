# 部署与升级指南（本地 → 服务器）

> 2026-10-11 文档整理：本文由两份文档合并而成，原文完整保留，各部分以 `---` 分隔。
>
> - 第一部分 · 打包部署指南：本地打包、首次部署、日常更新、常见问题与 OpenObserve OOM 排查
> - 第二部分 · 升级部署手册：面向已有数据的服务器，含语料迁移决策、八步升级、回滚与全库替换
>
> 环境词表（四词制）：`local`（开发·IDE 裸跑）· `docker`（docker 开发·本机 compose）· `dev`（测试·服务器，本文主场景）· `prod`（正式·预留）；与 `pipeline.yml` 的 `deploy.targets` 一一对应。

---

<!-- 原文件：docs/deploy.md -->

# 打包部署指南（本地 → 服务器）

面向「我在本地开发，要部署到服务器」的完整流程。端口表、compose 差异、日常运维见 [docker/README.md](../docker/README.md)。

- 服务器以 `root@<SERVER_IP>`、项目目录 `/srv/www/springai-rag` 为例（按实际替换；IP/账号一律放 `.env`，不进文档与 git）
- 服务器要求：Docker + Docker Compose、2核4G 起步、放行端口 9081（app）/ 5080（OO）/ 9000（RustFS）

---

## 一、本地打包（每次部署都做）

```bash
cd /d/04_projects/20_springai-rag
bash scripts/build-local.sh
```

三步自动完成：前端 `pnpm build`（`frontend-vben/`，产物 `apps/web-antd/dist/`）→ dist 拷进 jar 的 `static/` → `mvn package`。产物：

```
platform-bootstrap/target/platform-bootstrap-0.0.1-SNAPSHOT.jar   app.jar 约 4MB
   ← **全部业务代码**（maven-shade 已把 8 个 com.jjx.customer 模块合并进来）+ 前端 static
platform-bootstrap/target/lib/                          第三方依赖（**仅第三方依赖**）
```

> **部署只需传这 1 个 jar**（约 4MB）。`lib/` 只有第三方依赖，pom 不变就不用重传。
> 服务器上若残留旧的 `lib/platform-*.jar` 也不影响——Dockerfile 的 classpath 已把 `app.jar` 放在前面。

> 前置：JDK 21（`D:/03_developtools/02_jdk/ms-21.0.11`）+ Node.js 22.18+ 与 pnpm 10+（前端在 `frontend-vben/`，首次先在里面 `pnpm install`）。产物路径在 build-local.sh 内写死，换机器改脚本头部。

## 二、首次部署（服务器从零开始）

### 1. 服务器拉代码 + 放置 deb

```bash
# 服务器上
cd /opt && git clone <你的仓库地址> spring-rag
cd spring-rag
# 唯一手动文件：pg-search.deb（~68MB，不入 git）
#   按 docker/postgres/README.md 从 ParadeDB GitHub release v0.25.0 下载，改名放 docker/postgres/
#   （首次 up --build 时构建 rag-postgres 镜像用；镜像建成后不再需要）
```

### 2. 配置 .env

```bash
cp .env.example .env && vim .env
```

| 变量 | 必填 | 说明 |
|---|---|---|
| `SERVER_IP` | ✅ | 服务器外网 IP（拼 OO/RustFS 公网地址用） |
| `DEEPSEEK_API_KEY` | ✅ | 对话模型（compose 对必填项 fail-fast，缺了启动即报错） |
| `BAILIAN_API_KEY` | ✅ | embedding / rerank / VLM 共用 |
| `POSTGRES_USER` / `POSTGRES_PASSWORD` 等 8 个账号变量 | ❌ | 留空回退默认值；要改密码才填（见 .env.example） |
| `LANGFUSE_AUTH` 等 | ❌ | 服务器版用不到（本地 collector 专用） |
| `RAG_AUTH_ENABLED` + `RAG_AUTH_JWT_SECRET` + `RAG_AUTH_ADMIN_PASSWORD` / `RAG_AUTH_USER_PASSWORD` | 对外部署 ✅ | 平台登录（Spring Security + RBAC）。不设 = 免登态，**任何能访问到 9081 的人都是管理员**。开启后固定填一个 JWT 密钥；初始 `admin` / `user` 只在用户表为空的首次启动时按这两个密码创建，之后在页面「系统管理」里维护 |
| `RAG_AUTH_LOGIN_PREFILL` | 内部 / 演示环境可选 | 默认 `false`。设 `true` 时登录页默认填好 `user` 的账号密码（经公开接口 `/system/bootstrap` 下发，**能打开登录页的人都能看到**）；在系统管理里改过该账号的密码后自动停止下发 |
| `MCP_SERVER_API_KEY` / `MCP_SERVER_API_KEY_OBSERVABILITY_TOOLS` | ❌ | `/api/rag/mcp` 的访问 Key（不配 = 不做 Key 校验，鉴权开启时仍要平台 JWT）；后一个默认 `false`，控制 API Key 服务身份能否调 `oo_*` 诊断工具 |

### 3. 上传构建产物（本地执行）

```bash
# 本地 Git Bash
cd /d/04_projects/20_springai-rag
scp platform-bootstrap/target/platform-bootstrap-0.0.1-SNAPSHOT.jar root@<SERVER_IP>:/srv/www/springai-rag/
scp -r platform-bootstrap/target/lib                            root@<SERVER_IP>:/srv/www/springai-rag/
```

> 服务器上 docker/（含 compose 与 Dockerfile） / init.sql 都来自 git clone，无需 scp；**只有 jar 和 lib/ 是构建产物**（不入 git）。

### 4. 启动

```bash
# 服务器上
cd /srv/www/springai-rag
docker compose --project-directory . -f docker/docker-compose.dev.yml up -d --build
docker compose --project-directory . -f docker/docker-compose.dev.yml logs -f app   # 看到 Started + 无 ERROR 即成功
```

首次会构建两个镜像（rag-postgres 装.deb 约 1-2 分钟；app 拷 251MB lib），并自动建库建表（`init.sql` 幂等，含 sa_* 业务表与 pgvector 兜底）。

> compose 里还有系统指标采集器 `metrics-collector`，不带服务名的 `up` 会一起起它。它的镜像在服务器上拉不到，**新服务器首次启动前先按 6.1 导入镜像**，否则这一步会因为拉不到镜像而失败；只更新应用时命令末尾写 `app`。

### 5. Nginx 对外入口（80 端口反代，2026-10-12 重装后重建版）

服务器对外的统一入口是 Nginx 80，两段反代都必须配（配置文件已入库：`docker/nginx/springai-rag.conf`，直接拷贝到 `/etc/nginx/conf.d/` 即可，安装 CentOS 后默认的 `default.conf` 需删除——原生 server 段与 `default_server` 冲突）：

```bash
scp docker/nginx/springai-rag.conf root@<SERVER_IP>:/etc/nginx/conf.d/
ssh root@<SERVER_IP> 'rm -f /etc/nginx/conf.d/default.conf && nginx -t && systemctl enable --now nginx'
```

| 路径 | 反代目标 | 用途 | 关键配置 |
|---|---|---|---|
| `/api/rag/` | `127.0.0.1:9081`（app 容器） | 前端页面 + API + SSE 流式对话 | `proxy_buffering off`（SSE 必须）+ HTTP/1.1 + 600s 读写超时 + `client_max_body_size 200m`（文档上传） |
| `/storage/` | `127.0.0.1:9000`（RustFS 容器） | 图片等对象存储公网地址 `http://<IP>/storage/customer-platform-assets/{key}` | 端口随 `.env` 的 `RUSTFS_PORT` 同步改 |

不配 `/storage/`：文档入库正常，但前端图片不显示；不配 `/api/rag/`：`http://<IP>/` 打不开前端。用别的端口方案就改 `.env` 的 `RUSTFS_PORT` 并同步 `RAG_STORAGE_S3_PUBLIC_URL`。

> **80 端口上已经有别的站点时**（2026-12-05 实测：同一台服务器的 `/quiz/`、`/api/` 已指向另外两个项目）：不要再放第二个 `server` 段（`server_name` 相同时只有第一个生效），把 `docker/nginx/springai-rag.locations.conf` 里的两段 `location` 并进现有站点的 `server { }`。`/api/rag/`、`/storage/` 前缀更长，nginx 按最长前缀匹配，原有路径不受影响；合并与回退步骤写在该文件头部（先备份，`nginx -t` 通过再 reload）。文档上传要的 `client_max_body_size 200m` 写在 `/api/rag/` 这一段里，不会放宽别的站点。
>
> **内存**：这台机器 2 核 3.7G 且没有 swap，本项目整套（app、OpenObserve、postgres、rustfs、redis）预估占 1.6~2.3G，和别的项目并存时按下面「加 swap」一节先加 2G swap，否则入库 / 评测跑批的内存尖峰可能触发系统级 OOM、误杀旁边的容器。

> 重装系统后 nginx 配置会随盘丢失，2026-10-12 那次重装即靠本仓库归档文件恢复。

### 6. OpenObserve 创建 viewer 账号（链路跳转依赖）

```text
浏览器开 http://<SERVER_IP>:5080 → 用 .env 的 ZO_ROOT_USER_EMAIL / ZO_ROOT_USER_PASSWORD 登录
→ IAM → 用户 → 新建一个「只看链路」的账号，邮箱/密码 = .env 的 OO_VIEWER_EMAIL / OO_VIEWER_PASSWORD
```

前端「链路追踪」页与对话气泡「链路」按钮展示这个 viewer 账号，登录后可看 trace/logs。

> ⚠️ 安全：仓库为公开时，compose 里的账号默认值等于公开。服务器 `.env` 必须给 `ZO_ROOT_*` 与
> `OO_VIEWER_*` 设置强密码；**OO 管理员密码在首次初始化后改 .env 不生效**（已写入数据卷），
> 需登录 OO UI → IAM → 用户 → 修改密码。

### 6.1 启动系统指标采集器（metrics-collector）

「系统状态监控」仪表盘的数据由 compose 里的采集器服务 `metrics-collector` 提供：主机资源、Docker 容器、PostgreSQL、Redis、服务探测，30 秒采一次，经 OTLP 写进 OpenObserve。应用自身的指标（JVM、连接池、HTTP、日志计数）由应用直接上报，不经过它。采集器只读，和共用的 `otel-collector`（链路、日志）是两个容器。

```bash
# 服务器：项目根目录执行。只起这一个新容器，--no-deps 不会动 app / 数据库 / Redis / OpenObserve
docker compose --project-directory . -f docker/docker-compose.dev.yml up -d --no-deps metrics-collector
docker logs rag-metrics-collector 2>&1 | tail -n 3      # 有 Everything is ready 就是启动成功

# 本机：compose 文件换成 docker/docker-compose.yml
docker compose -f docker/docker-compose.yml up -d --no-deps metrics-collector
```

- 账号用 `.env` 里已有的 `OO_USERNAME` / `OO_PASSWORD`。`METRICS_HOST_NAME` 可选，是指标里的 `host_name` 标签，服务器默认 `server`、本机默认 `dev`。
- **服务器首次启用要先有镜像** `otel/opentelemetry-collector-contrib:0.126.0`。服务器拉不到 Docker Hub，在一台能拉的机器上导出、传上去导入，再执行上面的 `up`：

  ```bash
  docker pull otel/opentelemetry-collector-contrib:0.126.0
  docker save -o otel-collector-0.126.0.tar otel/opentelemetry-collector-contrib:0.126.0     # 约 87 MB
  scp otel-collector-0.126.0.tar root@<SERVER_IP>:/tmp/
  # 服务器上
  docker load -i /tmp/otel-collector-0.126.0.tar && rm /tmp/otel-collector-0.126.0.tar
  ```

  包必须是 `docker save` 导出的格式。纯 OCI 布局的包（没有 `manifest.json`，例如直接从镜像仓库下载后拼出来的）这台服务器的 Docker 导不进去，报 `open …/blobs/json: no such file or directory`。
- 改了采集器配置 `docker/metrics-collector/otel-collector.yaml`：把上面的命令加上 `--force-recreate` 重跑。
- 采集器没在跑时，「系统状态监控」里主机 / 容器 / PostgreSQL / Redis 的面板是空的，「应用进程」页不受影响。
- 采集器以 root 运行（读 Docker 的 socket），内存上限 192m，实测占 90~120 MB。它在容器的网络里，看不到宿主机的 TCP 连接；容器页列出的是宿主机上全部容器，包括别的项目的。

### 6.2 导入监控仪表盘

两个仪表盘都不在 compose 里，由 `scripts/oo_dashboard.py` 写进 OpenObserve（按标题认同一个：没有就新建，有就覆盖）。

- **RAG 平台监控**（默认看最近 24 小时）：**概览**（对话请求量 / 耗时 / 错误 / LLM 费用卡片 + 趋势）、**对话链路**（最近对话、接口与步骤耗时、慢请求、错误链路）、**LLM 与检索**（按模型的调用量 / token / 费用、调用明细、检索通道耗时）、**日志**（级别趋势、类别占比、WARN / ERROR 明细）。数据是 OpenObserve 自己的流（链路流 `default`、日志流 `springai_rag_logs`），全新服务器要等应用跑过对话才有数据。
- **系统状态监控**（默认看最近 6 小时）：**概览**（主机 CPU / 内存 / 磁盘、应用堆内存和连接池、服务探测等当前值）、**主机资源**、**容器**、**PostgreSQL**、**Redis**、**应用进程**。数据是采集器和应用上报的指标。

在**本地**执行，从本机连服务器的 OpenObserve（5080 端口）：

```bash
# 账号在服务器的 .env 里：读进当前 shell 的环境变量，不经过命令行参数、不留在历史里
eval "$(ssh root@<SERVER_IP> 'grep -E "^(OO_USERNAME|OO_PASSWORD)=" /srv/www/springai-rag/.env' | sed 's/^/export /')"
OPENOBSERVE_URL=http://<SERVER_IP>:5080/api/default python scripts/oo_dashboard.py --apply --check
```

- `--check` 逐个面板跑一遍 SQL：能跑通、结果里有面板用到的列才算过（当前时间范围内没数据不算错）。它只说明查询可用，数值是否合理要对着 `docker stats`、`free -m` 抽查。
- `--only 系统` 只处理标题里带这个词的仪表盘；`--hours 6` 指定核对时查最近几小时（默认 24）。
- 导入是整份覆盖。在 OpenObserve 页面上手动改过的面板，下次导入会被改回脚本里的定义；要调整面板就改 `scripts/oo_dashboard.py` 再导入。
- 换环境只要换 `OPENOBSERVE_URL` 和账号；都不传就是本地（`.env` 的 `OPENOBSERVE_URL`，默认 `http://127.0.0.1:5080/api/default`，不要写 `localhost`：本机会先走 IPv6，每个请求要等 21 秒）。
- 仪表盘格式跟着 OpenObserve 的版本走（v8：分标签页）。这份定义在服务器的 v1.2.0 和本地的 v1.1.2 上都逐面板验证过（compose 写的是 `latest`，两边拉取时间不同），SQL 用的是两个版本都支持的写法。
- 本机是 Docker Desktop 时，「系统状态监控」里的主机指标读到的是 Docker 那台虚拟机，不是 Windows 本身。

### 7. 部署验证清单

```bash
# ① 健康检查
curl http://localhost:9081/api/rag/ping/health          # {"status":"UP"}

# ② 前端页面（浏览器）
#    http://<SERVER_IP>:9081/api/rag/                   # 对话页
#    http://<SERVER_IP>:9081/api/rag/doc.html           # Knife4j

# ③ 发一条会走检索的对话（react 约 10-20s，等流结束）
curl -s -N -X POST "http://localhost:9081/api/rag/chat/stream?question=test&conversationId=deploy-check&agent=react" | grep -E "event:(trace|meta)"

# ④ 轨迹落库（trace_id 有值 + message_id 非空）
docker exec rag-postgres psql -U postgres -d springai_rag \
  -c "SELECT id, message_id, left(trace_id,8) trace8, paradigm, create_time FROM sa_agent_trace ORDER BY id DESC LIMIT 1;"

# ⑤ 可观测性走的是服务器版（不应再出现连 localhost:3000 的报错）
docker compose --project-directory . -f docker/docker-compose.dev.yml logs app 2>&1 | grep -c "localhost:3000"   # 期望 0
```

再在浏览器前端发一条消息：气泡下方应出现「轨迹 / traceId / 链路」操作条，点「链路」能打开 OpenObserve 该次请求的完整 span 树。

---

## 三、日常更新（只换业务代码）

> **服务器上已有数据、且本次涉及表结构或知识库语料变更时，走本文下半部分「升级部署手册」**
> （含结构对齐、语料迁移、缓存失效、回滚）。下面这节只适用于纯业务代码更新。

```bash
# ① 本地打包（产物位于 platform-bootstrap/target/：瘦 jar + lib/）
bash scripts/build-local.sh

# ② 传这一个 jar（3.2MB，含全部业务代码 + 前端）
scp platform-bootstrap/target/platform-bootstrap-0.0.1-SNAPSHOT.jar root@<SERVER_IP>:/srv/www/springai-rag/platform-bootstrap/target/

# ③ 服务器重建（--build 必须，否则复用旧镜像跑旧 jar）
ssh root@<SERVER_IP> "cd /srv/www/springai-rag && docker compose --project-directory . -f docker/docker-compose.dev.yml up -d --build app"

# ④ 验证（同上 7-①③）
```

> 历史坑（2026-09-20 修）：16 模块拆分后业务代码在 `lib/platform-*.jar`，只传薄 jar = 跑旧代码。
> 现在 pom 用 maven-shade 把模块合并进 app.jar，且 Dockerfile classpath 改成 `app.jar:lib/*`（app 优先），
> 所以**一个 jar 就是全部**。

**pom 变更过时**（新增/升级依赖）：还要把 `platform-bootstrap/target/lib/` 全量传到服务器 `lib/`（约 252MB）。
判据：本地 `ls platform-bootstrap/target/lib | wc -l`（当前 380）与服务器 `ls /srv/www/springai-rag/lib | wc -l` 不一致。

**compose / Dockerfile / SQL 有变更时**：服务器 `git pull`（或 scp 对应文件）后再 up。

**compose 位置变更（2026-10-11，一次性）**：compose 文件已从项目根移入 `docker/`（git 重命名，`git pull` 自动完成）。
此后所有 compose 命令必须带 `--project-directory .`（在项目根执行）——缺了它项目名会推断成 `docker`，
数据卷名从 `<目录名>_pg-data` 漂移成 `docker_pg-data`（等于挂空库启动）。

## 四、常见问题

| 现象 | 原因与处理 |
|---|---|
| 启动报 `请在 .env 配置 DEEPSEEK_API_KEY` | .env 缺必填项，按第二节表格补 |
| postgres 镜像构建 `COPY pg-search.deb failed` | deb 没放 / 名字不对，见 docker/postgres/README.md |
| 前端某功能新增列后旧数据异常（如 Agent 轨迹无新记录） | 表缺列：init.sql 自动迁移未生效时手动补幂等 ALTER（实例见 docker/README.md「表结构迁移」） |
| 日志刷 `Failed to connect to localhost:3000` | 服务器 compose 未含 `TELEMETRY_CONFIG`（旧版文件），git pull 最新 compose |
| 图片不显示 | Nginx /storage 反代没配（见二-5） |
| OpenObserve 频繁 OOM 宕机（Exit 137） | 4G 无 swap + WAL 重放内存峰值 + 无 restart 策略，见下方「OpenObserve OOM 排查与修复」 |

### OpenObserve 频繁 OOM 宕机：排查与修复（2026-08-20）

**现象**：OO 周期性挂掉，`docker ps -a` 显示 `Exited (137)`；`docker inspect` 输出
`RestartCount=0 ExitCode=137 OOMKilled=false RestartPolicy=no`；启动日志在重放 WAL 后 5~15 秒内戛然而止。

**证据链**：
- `dmesg | grep -i "killed process|out of memory"` → `Out of memory: Kill process ... (openobserve) score 385 ... anon-rss:1491680kB`
- `free -h` → 总内存 3.7G、Swap 0、已用 1.9G（宿主机还跑 mysql / redis / nginx / postfix / python）
- 启动日志：`replay wal file ... json_size: 367MB, arrow_size: 532MB` → 启动时把积压 WAL 全量读进内存
  （官方 issue [openobserve#5023](https://github.com/openobserve/openobserve/issues/5023)；
  重放 OOM 已由 [PR #5021](https://github.com/openobserve/openobserve/pull/5021) 修复）
- `OOMKilled=false` 的原因：系统级 OOM 不走容器 cgroup，Docker 不标记；
  `RestartPolicy=no` 导致杀完不自动拉起

**根因**：4G 无 swap 的宿主机同时跑 mysql + redis + nginx + postfix + RAG 全套；OO 启动重放 WAL 时
RSS 冲到 ~1.5G 被内核 OOM killer 杀掉；被杀 → WAL 无法消化 → 下次启动积压更大 → 峰值更高 → 恶性循环。

**已实施修复**（docker/docker-compose.dev.yml 的 `openobserve` 段）：
- `restart: unless-stopped`、`mem_limit: 2g`
- `ZO_MEM_TABLE_MAX_SIZE=512`（默认 = 总内存 50% ≈ 1.85G，4G 机器必须显式压小）
- `ZO_MAX_FILE_SIZE_IN_MEMORY=128`（默认 256MB）
- `ZO_MAX_FILE_SIZE_ON_DISK=64`（单个 WAL 文件上限）
- `ZO_MAX_FILE_RETENTION_TIME=300`（默认 600s，WAL/MemTable 更早落盘）
- `ZO_FILE_PUSH_INTERVAL=30`（默认 60s，WAL 转 parquet 更频繁，减少积压）
- `ZO_COMPACT_FAST_MODE=false`（官方：关闭快速合并可减少约 50% 合并内存）

参数含义以官方文档为准：<https://openobserve.ai/docs/administration/configuration/environment-variables>

**救活步骤**：

```bash
# 本地传改好的 compose
scp docker/docker-compose.dev.yml root@<SERVER_IP>:/srv/www/springai-rag/docker/

# 服务器：腾内存 → 重建 OO（配置变了会自动 recreate）→ 等 WAL 消化完 → 恢复
docker stop rag-app
systemctl stop mysqld postfix
docker compose --project-directory . -f docker/docker-compose.dev.yml up -d openobserve
docker logs -f rag-openobserve
docker stats rag-openobserve        # 稳定后应 <1G
docker compose --project-directory . -f docker/docker-compose.dev.yml up -d app
systemctl start mysqld postfix
```

**加 swap（强烈建议，防下次启动被瞬杀）**：

```bash
fallocate -l 2G /swapfile && chmod 600 /swapfile && mkswap /swapfile && swapon /swapfile
echo '/swapfile none swap sw 0 0' >> /etc/fstab
```

**长期建议**：升 8G 或把 OO 独立部署；跑批时 `TELEMETRY_STEP_LOG_LEVEL=OFF`、采样率降到 0.1，
可显著减少 WAL 写入源（代价：OO 里 step 输入/输出明文缺失，span 本身仍在）。

---

<!-- 原文件：docs/deploy-upgrade.md -->

# 升级部署手册（本地 → 已有数据的服务器）

面向「服务器上已有数据、要更新到新版本」的场景。首次部署见本文上半部分「打包部署指南」，日常换代码见其第三节。

> 与旧版的关键差别：本版新增了**父子分块**（`sa_chunk_parent`）与**评测轨迹拆表**（`sa_eval_item_trace`），
> 且知识库语料的 `doc_id` 是**随机 UUID**——这决定了语料必须成组迁移，不能只搬一半。

---

## 0. 先做决策：服务器上的知识库语料怎么办？

| 方案 | 做法 | 代价 | 何时选 |
|---|---|---|---|
| **A. 搬本地语料**（推荐） | 本地 `deploy-prepare.py` 导出 → 服务器 `--corpus` + `--storage` 导入 | ~106MB + ~27MB 传输，导入几分钟 | 想让服务器和本地**完全一致**；评测集要能直接跑 |
| B. 服务器重新入库 | 走文档上传/入库链，**必须显式传原 doc_id** | 需一份「文件 ↔ 原 doc_id」映射；传错 id 则评测引用悬空 | 本地语料不想要，服务器有自己的源文件 |
| C. 不动语料 | 只对齐表结构，不换数据 | 服务器继续用旧分块（无父子分块效果） | 只想更新应用功能 |

**注意：分块在库里，原始文件在对象存储**
`sa_document.source_location` 指向 RustFS 的 S3 key（`customer-platform-kb` bucket），文档里的图片在
`customer-platform-assets`。**只搬库不搬存储 → 检索正常，但文档预览与图片 404**。所以要带 `--storage`。

**为什么不能"只重灌分块"**：`IngestionEngineService:84` —— 不传 `docId` 就用随机 `taskId` 当 `docId`。
重灌 → UUID 全变 → `sa_eval_item.expected_doc_ids` 的 **1032 条引用全部悬空**（评测集报废，
且评测详情页按 doc_id 回表拿文档名会全空）。

---

## 1. 本地准备

```bash
cd /d/04_projects/20_springai-rag

# ① 打包（前端 + 后端）
bash scripts/build-local.sh

# ② 校验语料 + 生成结构对齐脚本 + 导出语料 dump
python scripts/deploy-prepare.py
```

`deploy-prepare.py` 做五件事，任何一项不通过都会**报错退出**（别硬上）；加 `--history` 再多做一件：

1. **语料关联自检**：父块→文档、子块→文档、评测期望文档→文档，三条 join 必须 100% 对上
2. **集合重名检查**：重名会让服务器启动时唯一索引创建失败（`init.sql` 的 `CREATE UNIQUE INDEX` 建在已存在的表上）
3. **生成 `scripts/ensure-schema.sql`**：按现状库给每张 `sa_*` 表生成幂等 `ALTER … ADD COLUMN IF NOT EXISTS`，专治「旧库缺列」。每张表的语句包在一段 DO 块里，表还不存在（新表要等应用启动时 `init.sql` 建）就跳过，不会让整份脚本中断；条数随库里列数变化，以脚本输出为准
4. **导出 `data/deploy/corpus-<日期>.dump`** + `manifest-<日期>.txt`（行数清单）
5. **导出 `data/deploy/rustfs-<日期>.tgz`**（对象存储两个 bucket；`--skip-storage` 可跳过）
6. **（`--history`）导出历史记录**：先做历史记录自检（消息→会话、评测指标→运行 / 评测项、逐题轨迹→运行、诊断发现→任务、Prompt 版本→Prompt 都要 100% 对上），再产出 `history-<日期>.dump` 和 `history-<日期>.manifest.txt`（见下文「方案 A2」）

想跳过语料只更新结构：`python scripts/deploy-prepare.py --skip-corpus`。只导历史记录：`python scripts/deploy-prepare.py --skip-corpus --skip-storage --history`。

## 2. 上传

```bash
# 构建产物（必传）
scp platform-bootstrap/target/platform-bootstrap-0.0.1-SNAPSHOT.jar root@<SERVER_IP>:/srv/www/springai-rag/
scp -r platform-bootstrap/target/lib                            root@<SERVER_IP>:/srv/www/springai-rag/   # pom 没动过可跳过

# 脚本与结构补丁（会随 git pull 到，但先传更稳）
scp scripts/ensure-schema.sql scripts/deploy-upgrade.sh root@<SERVER_IP>:/srv/www/springai-rag/scripts/

# 语料 + 对象存储（选方案 A 时）
scp data/deploy/corpus-<日期>.dump data/deploy/rustfs-<日期>.tgz     root@<SERVER_IP>:/srv/www/springai-rag/data/deploy/

# 历史记录（选方案 A2 时）：包和同名清单要一起传
scp data/deploy/history-<日期>.dump data/deploy/history-<日期>.manifest.txt   root@<SERVER_IP>:/srv/www/springai-rag/data/deploy/
```

> 服务器端 compose / SQL / scripts 都来自 git clone，`git pull` 亦可（见 deploy.md 第三节）。

## 3. 服务器执行

```bash
cd /srv/www/springai-rag

# 先预演（只预检，不写数据）
bash scripts/deploy-upgrade.sh --dry-run

# 正式执行（方案 A：连带语料一起换）
bash scripts/deploy-upgrade.sh   --corpus  data/deploy/corpus-<日期>.dump   --storage data/deploy/rustfs-<日期>.tgz

# 方案 C（只更新应用，不动语料）
bash scripts/deploy-upgrade.sh

# 方案 A2（导入历史记录：会话 / 评测运行 / 诊断 / Prompt 资产，可与 --corpus 同用）
bash scripts/deploy-upgrade.sh --history data/deploy/history-<日期>.dump
```

**脚本八步（每步都有输出，出错即停）**——其中第 4 步在传了 `--history` 时多一段历史记录导入：

| 步 | 做什么 | 说明 |
|---|---|---|
| 1 | **全库备份** | 落到 `data/backup/pre-upgrade-<时间戳>.dump`，回滚用 |
| 2 | 预检集合重名 | 有重名 → 直接退出并给出待处理清单 |
| 3 | 结构对齐 | 应用 `ensure-schema.sql`（幂等） |
| 4 | 导入语料 / 历史记录（可选） | `--corpus`：TRUNCATE 6 表 → `pg_restore --data-only` → **重置自增序列**。`--history`：见下文「方案 A2」 |
| 5 | 导入对象存储（可选） | 解包 `rustfs-*.tgz` 到 `rag-rustfs:/data`（覆盖式，保留服务器原有文件）；临时包以 root 身份清理（容器内是非 root 用户，删不掉 `docker cp` 写入的文件），删不掉也不算失败 |
| 6 | 清缓存 | `sa_cache_answer` + Redis `docver*`（语料换了，旧答案必须失效） |
| 7 | 重建重启 app | `docker compose --project-directory . -f docker/docker-compose.dev.yml up -d --build app`；导入过语料或历史记录时加 `--force-recreate`（镜像没变的话 `up` 不会动正在跑的容器，应用就不会重新读库） |
| 8 | 校验 | health + 行数 + 检索冒烟 |

**第 4 步的两个关键点**（都是踩过的坑）：
- **重置序列**：`--data-only` 不搬序列值，不重置的话下一次文档入库会主键冲突
- **`--purge-eval-history`**：换了 `sa_eval_item` 后，旧运行记录的 `item_id` 会对不上（逐题明细错位）。

**脚本中途停了怎么续**：先看停在哪一步。第 4 步已经打印「恢复数据」并且行数和 `manifest` 一致时，不要再带 `--corpus` 重跑（会再清空重导一遍），直接 `bash scripts/deploy-upgrade.sh`（不带参数）续跑后面的清缓存、重启、校验；最后一步的检索冒烟在开了鉴权的服务器上拿不到 `citations`（未登录的请求被拒），以登录后的实际提问为准。

**方案 A2 · 历史记录**（`--history`，把本地的历史记录搬到服务器；2026-12-05 首次使用）：
- **搬什么**：会话、消息、Agent 轨迹；评测运行、逐题指标、逐题轨迹；诊断任务 / 发现 / 会话；Prompt 资产与版本。Bad Case 归集的数据在评测项和消息里，随语料和这里一起过去。**不搬**：账号、角色、权限（服务器自己的），诊断引擎的运行时状态（`ops_*`）、对话记忆（`spring_ai_chat_memory`）、缓存；老记录在 OpenObserve 里的链路和日志也不搬（它们不在数据库里），所以老会话的「查看轨迹」有步骤数据，但跳到 OpenObserve 查不到当时的链路。
- **两类处理**：会话 / 评测 / 诊断这 9 张表是**合并**——服务器上已有的记录保留，自增编号整体后移 1000 万，给本地导入的记录让位（会话之间靠 UUID 关联，消息和评测靠编号关联的列一并后移）；Prompt 资产与版本这 2 张表是**替换**——同一个 key 两边各有一行，合并会撞唯一键，以本地为准。
- **安全性**：导入前先把包还原成 SQL 文本并核对表数，包不完整就不动库；平移、清空、导入在同一个事务里，任何一步出错整体回滚；导入前有全库备份；结束后逐表核对行数（合并类 = 服务器原有 + 本地，替换类 = 本地）。改过这段逻辑后，先在本地库的一个临时 schema 里模拟「服务器上已有少量记录、编号与本地冲突」的情况彩排一遍，再上服务器。
- **归属**：搬过去的会话 `owner_user_id` 是本地的 `local-admin`，服务器上只有持 `chat:conversation:list-all` 的账号（管理员）看得到、能继续聊；普通用户账号看不到。导入会让 Prompt 资产的版本历史和当前版本与本地一致，但不改变运行时用的 prompt（没绑定能力包时两边都读代码里的内容）。
- **只能导一次**：历史记录导入对一台服务器做一次。再导同一批表会撞主键并整体回滚（数据不变，脚本会提示原因）。本地后来新增的评测记录要再同步到服务器，目前没有增量同步的办法。
  要保留历史运行就接受错位，不要就加这个参数一起清空

## 4. 验证清单

```bash
# ① 健康
curl -s http://localhost:9081/api/rag/ping/health

# ② 行数与本地清单逐项对照（方案 A 时）
cat data/deploy/manifest-<日期>.txt
docker exec rag-postgres psql -U postgres -d springai_rag -c "
SELECT (SELECT count(*) FROM sa_document) 文档,
       (SELECT count(*) FROM sa_chunk_parent) 父块,
       (SELECT count(*) FROM spring_ai_store_vector) 向量,
       (SELECT count(*) FROM sa_eval_item) 评测条目;"

# ③ 检索冒烟（应出现 citations 事件）
curl -s -N -X POST "http://localhost:9081/api/rag/chat/stream?question=test&conversationId=deploy-check" \
  | grep -E "^event:(citations|meta)"

# ④ 原始文件到位（预览/图片不 404）
docker exec rag-rustfs sh -c "for b in customer-platform-kb customer-platform-assets; do echo -n \"$b: \"; find /data/$b -type f | wc -l; done"
#    本地参考：kb 约 1.3k 文件、assets 若干（与 rustfs-<日期>.tgz 内文件数一致）

# ⑤ 父子分块生效（返回的引用应带父块内容，不是碎片）
#    前端提问一条知识库问题，看回答是否连贯、角标是否正常

# ⑥ 评测：看板能打开、能跑一个小规模 run
```

## 5. 回滚

```bash
# 数据回滚（第 1 步的备份）
docker exec -i rag-postgres pg_restore -U postgres -d springai_rag --clean --if-exists \
  < data/backup/pre-upgrade-<时间戳>.dump

# 应用回滚：把上一版 jar 传回去再 up -d --build app
docker compose --project-directory . -f docker/docker-compose.dev.yml up -d --build app
```

---

## 6. 本次升级已知的坑（都已在工具里处理）

| 现象 | 原因 | 处置 |
|---|---|---|
| 评测相关接口报 `column "difficulty" does not exist` | `sa_eval_item` 的 5 个 IRT 列当年只进了手工脚本、没写进 `init.sql` 的 ALTER 区 | 第 3 步的 `ensure-schema.sql` 已覆盖 |
| 应用**启动即失败**，日志有 unique 冲突 | 服务器存在重名集合，`CREATE UNIQUE INDEX uk_sa_doc_collection_name` 失败（`init.sql` 每次启动都跑） | 第 2 步预检会拦下；改名或逻辑删除后重跑 |
| 导入语料后新文档入库报主键冲突 | `--data-only` 不搬序列 | 第 4 步已自动 `setval` |
| 换了语料但回答还是旧的 | `sa_cache_answer` 语义缓存 / Redis docver 没清 | 第 6 步已自动清 |
| 对象存储一步报 `rm: cannot remove '/tmp/rustfs-import.tgz': Operation not permitted`，脚本停在这里 | 2026-12-05 之前的脚本在容器里用非 root 用户删 `docker cp` 写入的临时包，删不掉；数据这时已经解包完成 | 脚本已改（root 身份删、删不掉不中断）。残留的包用 `docker exec -u 0 rag-rustfs rm -f /tmp/rustfs-import.tgz` 清掉，再 `bash scripts/deploy-upgrade.sh` 续跑 |
| 后台改了 prompt 却不生效 | 服务器**绑定了能力包**时运行时读 DB 版本，classpath 改动被忽略 | 查 `SELECT count(*) FROM sa_prompt_binding;` 非 0 即已绑定 → 需在管理后台重新 release 或解绑 |
| 新库没有父子分块效果 | `sa_chunk_parent` 是空的，存量向量无 `parent_key` | 走方案 A（搬本地语料）或按原 doc_id 重灌 |

> 旧导入器时代的三个一次性数据库脚本（孪生副本清理 / IRT 列迁移 / 重灌重置）已于 2026-10-11 删除——
> 其职能由「重灌 + `deploy-upgrade.sh` 的语料替换 / 全库清空」流程取代（git 历史可找回）。


---

## 附：方案 D —— 全库替换（一键换库）

```bash
# 本地
python scripts/deploy-prepare.py                 # 生成 ensure-schema.sql + 清单
# 另需导出整库数据包（排除运行时状态表）：
docker exec -e PGPASSWORD=$POSTGRES_PASSWORD ragent-postgres sh -c "pg_dump -Fc --data-only --schema=public   -U postgres -d springai_rag -T ops_engine_session -T ops_engine_slots -T ops_agent_session   -T spring_ai_chat_memory -T 'bak_*' -f /tmp/fulldb.dump"
docker cp ragent-postgres:/tmp/fulldb.dump data/deploy/fulldb-<日期>.dump

# 服务器
bash scripts/deploy-upgrade.sh --full-restore --dump     data/deploy/fulldb-<日期>.dump   --storage  data/deploy/rustfs-<日期>.tgz   --manifest data/deploy/manifest-full-<日期>.txt
```

步骤：**备份 → 清空全库 → 建缺失表 → 补缺失列 → 导入 → 重置序列 → 导入对象存储 → 清 Redis → 重启 → 行数核对**。

两个关键点（否则必踩）：
- **结构对齐必须在清空之前**：清空只删数据、**不补列**；服务器旧表缺列（如 `sa_eval_item` 的 IRT 列）
  时，导入数据会直接报 `column does not exist`
- **序列必须重置**：`--data-only` 不搬序列值，不重置则下次文档入库主键冲突

数据包内容（本地实测）：25 张表 / 52,623 行 / 257.7 MB；**排除**运行时状态表
（`ops_engine_session/slots`、`ops_agent_session`——本地那 90MB 是历史残留）、本地备份表（`bak_*`）、
框架表（`spring_ai_chat_memory`）。对象存储包（`customer-platform-kb` + `customer-platform-assets`）26.7 MB / 1301 文件。

> 注意：全库替换会**清掉服务器上的 prompt 版本与能力包绑定**（`sa_prompt_*`），运行时回落到 classpath。
> 若服务器自己改过 prompt，先单独 dump 那几张表。
