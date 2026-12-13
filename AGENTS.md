# AGENTS.md — customer-platform 项目导航

本文件为 ZCode、Claude Code 等编码 agent 提供项目上下文。

## 项目定位

基于 Spring AI 1.1 的 RAG 平台，[`15_ragent`](../15_ragent) 的完整重写版。原 ragent 的 infra-ai 角色（屏蔽模型供应商）由 **Spring AI 本身承担**（ChatClient / EmbeddingModel / VectorStore / ChatMemory / Advisor），**不建 infra-ai 模块**。

> **结构变更提示（2026-12-02 ~ 12-03）**：
> 1. 原 17 个模块按方案 A 收口为 **9 个 Maven 模块**（移除 `mcp`/`console`/`storage`/`observe`/`llm-observability-backends`/`shared`/`cache`/`delivery` 8 个薄/单调用方模块）。
> 2. **脚手架化三期完成**：`platform-business` 降格为可选参考/测试业务应用，去掉 `platform-business` 后（`mvn package -DscaffoldOnly -pl platform-bootstrap -am`），脚手架 8 模块（`agent-core`/`llm-observability`/`common`/`prompt`/`ingestion`/`knowledge`/`eval`/`bootstrap`）可独立编译、打包、冷启动运行。
> 3. **双内置 MCP Server（Spring AI 1.1.2 Streamable HTTP，统一端点 `/api/rag/mcp`）**：`platform-knowledge` 脱离 `platform-agent-core`，内置 3 个知识检索 MCP 工具供外部客户端及同进程 `business` 调用；`platform-llm-observability` 收回全部 OpenObserve 读侧并内置 7 个只读可观测性诊断 MCP 工具（日志查询 / 链路 Span / 报错聚类 / 慢链路 / 服务健康摘要 / LLM 用量与成本），接入 `ops_diagnose` 调查阶段。
> 4. **鉴权与数据隔离（2026-12-03 ~ 12-04）**：`rag.auth.enabled` 开关。鉴权域独立成 `platform-auth` 模块，换成 Spring Security + RBAC（用户 / 角色 / 权限点入库，权限点目录是 init.sql 里的种子，接口用 `@PreAuthorize` 声明）；会话按用户隔离，文档有公开 / 私有可见范围和按角色或用户的授权，检索与缓存按可见范围过滤；MCP 端点可选 API Key；`GET /system/bootstrap` 上报鉴权开关与实际装配的模块。详见下文「鉴权与访问控制」「数据隔离」「系统接口」。
> 5. **前端换成 Vben 5 轻量版（2026-12-04）**：`frontend-vben/`（`vue-vben-admin` 的 `v5.7.0`，只保留 `apps/web-antd`）取代手写的 `frontend/`；前端静态路由，菜单与按钮按权限码显隐，带登录、用户与角色管理、文档可见范围授权界面。详见下文「前端」。
> 6. **检索修复（2026-12-03 ~ 12-04）**：`topK` 成为返回条数的硬上限；Rerank 用量与费用写入 span；向量索引换成 halfvec 表达式索引，并按过滤后行数选精确 KNN 或 HNSW。详见下文「检索」。
> 早期历史架构与重建记录见 `docs/architecture.md`、`docs/plans/platform-refactor.md`。

## 仓库目录约定（2026-10-11 整理）

- `docs/` — 文档中心（总索引 `docs/README.md`）；`docs/plans/` — 计划与设计归档（按主题合并归档，新计划仍按日期新建；跨会话交接入口）
- `docker/` — 项目编排（仅 app 一个业务服务）与镜像构建源（app/Dockerfile、postgres/ 的 pg_search 镜像）；**本地公共中间件（PG/Redis/MySQL/RustFS/OO/ES/Langfuse/otel-collector…）已于 2026-11-03 收编 `D:\03_developtools\21_docker-desktop\docker-infra\`**（按中间件类型分组、无项目归属，容器常驻可随点随起，启停见其 README），本项目 compose 经宿主端口接入；compose 命令在项目根执行且必须带 `--project-directory .`
- `scripts/` — 构建/部署/运维脚本（清单见 `scripts/README.md`；提交安全铁律的 pre-commit 钩子也在其中）
- `.claude/pipeline/` — 流水线配置与台账（pipeline.yml / reports / apifox；全局 skill 读取此位置，旧位置 `.claude/pipeline.yml` 兼容）
- 环境词表（四词制）：`local`（开发·裸跑）/ `docker`（docker 开发·本机 compose）/ `dev`（测试·服务器）/ `prod`（正式·预留）——统一挂 pipeline.yml 的 `deploy.targets.<env>`，Apifox 环境同名对齐

## 多模块结构（2026-12-02 收口为 9 模块，2026-12-03 增 `platform-auth` 为 10 个）

```
customer-platform（父聚合 POM，groupId com.jjx.customer，包根 com.jjx.customer.platform）
├── 独立底座（零业务依赖，可独立成仓）
│   ├── platform-agent-core                Agent 图引擎内核（包根 com.agentframework，零第三方运行时依赖）
│   └── platform-llm-observability         统一 LLM 观测库（合并原 llm-observability + backends，包根 com.jjx.ai.llmobservability）
│                                          含 OTLP logs/traces/metrics 采集导出、OpenObserve 统一读侧（OpenObserveQueryClient /
│                                          OpenObserveLogQueryClient / OpsLogsSupport）及只读 OpenObserve MCP Server（7 工具）
├── 公共基础设施
│   ├── platform-common                    通用 DTO/异常/工具/MyBatis TypeHandler + 共享配置/SPI 契约 + 缓存层（CacheStore/RedisHealth/
│   │                                      频率准入/DocumentVersionStamp/DegradeGuard）+ 当前用户上下文（AuthPrincipal/CurrentUserHolder）；
│   │                                      SPI：ConversationStore / ConversationOwnership（会话归属判权）、DocumentCatalog、
│   │                                      DocumentAccessResolver + AccessScope（文档可见范围）、RbacSubjectDirectory（角色与用户目录）；
│   │                                      产出 test-jar（FakeCacheStore）
│   └── platform-auth                      鉴权域：Spring Security 装配（SecurityConfig）、JWT（JwtTokenService / JwtAuthFilter）、
│                                          MCP API Key 过滤器、身份与权限装配（PermissionService）、登录与系统管理接口
│                                          （/auth、/user/info、/menu/all、/system/users|roles|permissions）、RbacSubjectDirectory 实现
├── 能力域层（互相解耦，均不依赖 platform-agent-core）
│   ├── platform-prompt                    Prompt 资产 / 版本 / 能力包与绑定 / 31 个 prompts 模板资源 + PromptAutoConfiguration 默认装配
│   ├── platform-ingestion                 解析 / 分块 / 增强 / 富化 / 文档目录 + 文件存储（storage/S3）+ 入库 MQ（common/mq）+ VLM（只依赖 common）
│   │                                      + 文档与文件集的可见范围、授权（acl/：DocumentAccessService、sa_doc_acl）
│   ├── platform-knowledge                 多通道检索 / 融合 / 重排 / 后处理 + RAG 生成（KnowledgeAnswerService / RagContextAssembler）
│   │                                      + Knowledge MCP Server（knowledge_retrieve / knowledge_assemble_context / knowledge_list_documents）
│   └── platform-eval                      评测：数据集 / 跑批 / 指标 / 对照 / badcase / Langfuse 推送（仅依赖 knowledge/common，
│                                          通过 EvalRetrievalExecutor / BadcaseEvidenceProvider SPI 与业务解耦，内置 DirectKnowledgeEvalExecutor）
├── 参考业务应用（可选接入，-DscaffoldOnly 可整体剥离）
│   └── platform-business                  参考业务与交付：
│                                          engine/（agent-core 桥接 + AgentCatalog + AgentRegistryController）
│                                          knowledge/（经 knowledgeMcpToolCallbackProvider 调用知识 MCP）· ops/（诊断线，接入 oo_* MCP 工具）
│                                          eval/（BusinessEvalRetrievalExecutor @Primary + ConversationEvidenceExtractor）
│                                          orchestration/（ChatOrchestrator 决策骨架）· routing/ · mcp/（外部 MCP 工具桥接）
│                                          delivery/（SSE 交付端口 / 会话消息持久化 / 会话归属判权 ConversationAccessService / 活动流注册表 / ChatController）
└── 启动与壳层收口
    └── platform-bootstrap                 唯一可执行装配点：启动类 / application*.yaml / sql / static（前端产物）/ OpenApi / Spring AI MCP Server（/api/rag/mcp）
                                           + 全局异常 / ping / console / cache-stats 运维接口
                                           / SystemBootstrapController / ObserveController 看板接口 / McpAdminController（with-business profile 可选引入 business）
```

一次对话请求的调用链（先看这条链再看模块）：

```
POST /chat/stream
 └─ business.delivery.rest.ChatController → delivery.service.ChatService（入口薄壳，只传 SseEmitter）
     └─ business.orchestration.ChatOrchestrator<SseEmitter>.execute(...)
         ├─ 决策：会话恢复 → 归一化 → 规则短路 → 显式范式 → 指代悬空 → 意图分类 → 规则路由 → 分支
         ├─ ops 支路：OpsRunner（agent + workflow，接入 OpenObserve 只读 MCP）→ Outcome 分派（追问/直答/升级）
         └─ RAG 主线：ConversationStore.historyContext → QueryRewriter → KnowledgeRunner
             （RetrievalTool 经 knowledgeMcpToolCallbackProvider 调 knowledge_retrieve）
             → knowledge.retrieval（多通道 + 两级答案缓存）
             → knowledge.answer.KnowledgeAnswerService（流式生成）→ knowledge.rag.RagContextAssembler
             → DeliveryPortFactory/SseDeliveryPort → sse.SseEventSender + message.ChatMessageWriter
```

依赖方向（硬约束）：
- 脚手架核心：`bootstrap` → `eval` → `knowledge` → `common` → `llm-observability`；`ingestion` → `common`；`prompt` → `common`（**`knowledge` / `prompt` / `ingestion` / `eval` / `common` 均不依赖 `platform-agent-core` 与 `platform-business`**）
- 业务参考层（可选）：`business` → `eval` / `knowledge` / `prompt` / `ingestion` / `common` / `agent-core` / `llm-observability`；`bootstrap` 通过 Maven profile `with-business`（`-DscaffoldOnly` 关闭）可选装配 `business`。
- 鉴权：`auth` → `common`；`bootstrap` → `auth`。能力域模块（`business` / `eval` / `ingestion` / `prompt`）**不依赖 `platform-auth`**，只引 `spring-security-core` 来用 `@PreAuthorize`；需要「当前用户是谁、能看哪些数据」时走 `platform-common` 的 SPI（`CurrentUserHolder`、`ConversationOwnership`、`DocumentAccessResolver`、`RbacSubjectDirectory`），并用 `ObjectProvider` 弱注入，所以 `-DscaffoldOnly` 下这些模块照样编译。
- **MCP 端点**：
  - 平台内置只读 MCP Server（Streamable HTTP）：`http://localhost:9081/api/rag/mcp`（3 个 `knowledge_*` + 7 个 `oo_*` 工具；`oo_*` 另外要求 `observe:dashboard:view` 权限）。可选用 API Key 保护，见「鉴权与访问控制」。
  - OpenObserve 原生内置 MCP Server（开源版默认开启）：`http://<oo-host>:5080/api/{org}/mcp`（Basic Auth，`SearchSQL`/`PrometheusRangeQuery`/`GetLatestTraces` + `tool_search`/`tools_call`）；因开源版无 RBAC、`tools_call` 可触发删流/删告警等写操作，**仅推荐研发/运维本人在受控客户端直连做自由排查，不默认挂进自动业务 Agent**。
- **独立领域单独成模块**（2026-12-03 用户要求）：鉴权这类自成体系的领域要独立成 Maven 模块（`platform-auth`），不要堆在 `platform-bootstrap` 里；bootstrap 只放启动、配置、建表脚本这类应用级内容。
- **数据访问层写法**（2026-12-03 用户要求）：Mapper 接口里不写 `@Select` / `@Update` 等注解 SQL。条件查询、分页、更新用 MyBatis-Plus 的 `BaseMapper` + `Wrapper`；多表关联、复杂聚合这类 Wrapper 表达不了的，写到各模块 `src/main/resources/mapper/**` 的 XML 里。存量注解 SQL（`platform-business` 的 `AgentTaskMapper`、`platform-prompt` 的两个 Mapper、`platform-ingestion` 的两个 Mapper）待后续清理。
- **Mapper 必须放在 `*.mapper` 子包**：启动类的 `@MapperScan("com.jjx.customer.platform.**.mapper")` 按包注册，放错包的 Mapper 没有 bean，应用启动即失败，而单测全是 mock、发现不了（2026-12-04 `DocAclMapper` 放在 `ingestion.acl` 下踩过）。两个方向的守护测试：`platform-bootstrap` 的 `MapperRegistrationGuardTest`（每个 Mapper 都要在 `*.mapper` 包里）与 `platform-business` 的 `MapperPackageConventionTest`（`*.mapper` 包里只能放 Mapper）。

## 鉴权与访问控制（2026-12-04：Spring Security + RBAC，设计参照 `33_finance-system` 的 `finance-auth`）

- **组成**：`platform-auth` 模块。`SecurityConfig`（`@EnableWebSecurity` + `@EnableMethodSecurity`；无状态、关 CSRF、不建会话、不开 CORS）、`JwtAuthFilter`（解析 Bearer token）、`McpApiKeyAuthenticationFilter`、`PermissionService`（按数据库当前值装配用户的角色与权限码）、`AuthExceptionHandler`（把方法级的拒绝转成 401 / 403 JSON，优先级高于全局兜底处理器）。密码只存 BCrypt 哈希。
- **数据表**（init.sql）：`sys_user`、`sys_role`、`sys_permission`、`sys_user_role`、`sys_role_permission`。`sys_permission` 是一棵树：DIR 目录 → MENU 菜单 → BUTTON 按钮，`code`（`模块:对象:动作`）同时就是 Spring Security 的 authority。
- **权限点目录是数据，不是代码**：`sys_permission` 的种子在 init.sql 里（固定 id，每次启动 upsert）。接口要什么权限写在控制器的 `@PreAuthorize("hasAuthority('…')")` 上，可以在类上写默认值、在方法上覆盖。新增一个权限 = 加一行种子 + 在接口上引用；下线 = 删掉种子行并清理角色关联。
- **权限码分组**：对话 `chat:*`（发消息、会话的查看 / 新建 / 查看所有人 `list-all` / 操作任何人 `manage-all`、反馈）；文档 `knowledge:document:*`（列表 / 阅读 / 查看私有 `read-all` / 上传 / 删除 / 文件集与归集与可见范围 `assign`）、`knowledge:file:*`、`knowledge:pipeline:*`、`knowledge:task:list`；Prompt `prompt:template:*`、`prompt:bundle:*`；评测 `eval:run:*`、`eval:dataset:*`、`eval:badcase:*`；Agent `agent:registry:list`、`agent:trace:list-own` / `agent:trace:list`、`agent:compare:run`；诊断 `ops:diagnose:run`；可观测 `observe:*`（`dashboard:view`、`link:view`、`account:view`、`console:view`、`cache:manage`、`mcp:call`、`mcp:admin`）；系统 `system:user:*`、`system:role:*`。全部 74 个码以 init.sql 为准。
- **角色**：`ADMIN`（id 1）与 `USER`（id 2）是内置角色，不可删除，`ADMIN` 的授权不可修改。每次启动给 `ADMIN` 补齐全部权限点；`USER` 的出厂默认（对话、看自己的会话、反馈、文档列表与阅读、Agent 清单、自己的轨迹、诊断、OO 链接、调用 MCP，共 12 个）只在该角色还没有任何授权时写入，之后由管理员在界面上维护。出厂 `USER` 没有任何菜单级权限码，所以登录后只有对话台和个人中心，进不了管理页（直接输地址得到 404 页：无权限的路由不注册）；要让它进管理页，给角色勾上对应的菜单权限点。删除角色是停用（`status=0`），编码仍被占用，重建同名编码会提示「角色编码已存在」，停用的角色在列表里可以重新启用（与 `finance-auth` 一致）。
- **初始账号**：`sys_user` 为空时（首次部署），`InitialAccountSeeder` 用 `rag.auth.admin-*` / `user-*` 建 `admin`（ADMIN）与 `user`（USER）。此后环境变量不再参与登录，改密码走接口（`POST /auth/password` 或管理员重置）。
- **登录页默认填写普通用户账号密码**（2026-12-05，用户要求）：`rag.auth.login-prefill`（环境变量 `RAG_AUTH_LOGIN_PREFILL`，默认 `false`）打开后，`LoginPrefillService` 让公开接口 `GET /system/bootstrap` 多带一个 `loginPrefill: {username, password}`，取的就是 `user-username` / `user-password`；前端 `store/auth.ts` 在探测时存下它，`views/_core/authentication/login.vue` 在组件挂载后写进表单（勾了「记住我」的别的账号不动，只给同一个账号补密码）。密码只存在服务器 `.env`，不进代码和仓库。环境变量里的密码只在首次建账号时生效，所以下发前先和库里的 BCrypt 哈希核对（`LoginPrefillServiceTest`）：密码在系统管理里改过、账号停用或查库出错时都不下发，登录页恢复为空；核对通过缓存 60 秒，没通过 5 秒后重查（启动瞬间账号可能还没建好）。能打开登录页的人都看得到这组凭据，只适合内部 / 演示环境。
- **配置**（`platform-bootstrap` 的 `application.yaml`，前缀 `rag.auth`）：`enabled`（默认 `false`）、`jwt-secret`（为空则进程启动时随机生成，重启后旧 token 全部失效）、`token-ttl-minutes`（720）、`admin-username` / `admin-password`、`user-username` / `user-password`（用户名或密码为空 = 首次部署时不建该初始账号）、`login-prefill`（默认 `false`，见上一条）。全部经环境变量注入：`RAG_AUTH_ENABLED`、`RAG_AUTH_JWT_SECRET`、`RAG_AUTH_TOKEN_TTL_MINUTES`、`RAG_AUTH_ADMIN_USERNAME`、`RAG_AUTH_ADMIN_PASSWORD`、`RAG_AUTH_USER_USERNAME`、`RAG_AUTH_USER_PASSWORD`、`RAG_AUTH_LOGIN_PREFILL`；两个 compose 文件（`docker/docker-compose.yml`、`docker/docker-compose.dev.yml`）都已透传，真实值只放 `.env`。
- **每个请求的身份**：`JwtAuthFilter` 验签后只取 token 里的 userId，再按数据库当前值装配身份与权限，所以停用账号、调整角色后**立即生效，不用重新登录**。身份同时写进 `CurrentUserHolder`（业务层取数）和 `SecurityContext`（授权判断），请求结束清理。账号不存在或已停用时不设身份，按匿名处理。
- **跨线程传播**：`platform-auth` 的 `config/CurrentUserContextAccessor`（Micrometer `ThreadLocalAccessor`）由 `AuthContextPropagationConfiguration` 注册进 `ContextRegistry`。经 `ContextPropagator.wrap(...)` 提交的虚拟线程 / 线程池任务能读到当前请求的用户身份，任务结束后自动还原，复用线程不串身份。**新起异步线程时必须包 `ContextPropagator.wrap`**，否则线程里没有身份：读路径会被当成匿名（看不到任何私有数据），写路径会按 `local-admin` 落属主。`ChatController` 的流式线程、评测触发入口、`EvalRunner` 的每条评测任务都已包；`RagAnswerStreamer` 的落库回调不带身份，所以缓存范围键是在请求线程上算好后显式传进去的。
- **关闭时（默认 `rag.auth.enabled=false`）**：没有有效身份的请求注入 `local-admin`（角色 `ADMIN` + `USER`，权限 = 全部启用的权限点），所有接口照常可访问，数据可见范围等同于 `read-all`。
- **开启时的路径规则**（`SecurityConfig`，只管非控制器资源；接口要什么权限由 `@PreAuthorize` 决定，其余路径登录即可）：
  - 放行：`OPTIONS` 预检、`ASYNC` / `ERROR` 派发（`/chat/stream` 的 SSE 异步派发要靠它）、`/error`、`/auth/login`、`/auth/logout`、`/system/bootstrap`、`/ping/health`、`/actuator/health`、Knife4j（`/doc.html`、`/v3/api-docs/**`、`/swagger-ui/**`、`/webjars/**`）、前端静态资源（`/`、`/index.html`、`/_app.config.js`、`/favicon.*`、`/css/**`、`/js/**`、`/jse/**`、`/woff/**`、`/woff2/**`、`/img/**`、`/svg/**`、`/logo.png`、`/assets/**`）。**前端产物目录变了要同步改这份清单**，否则页面白屏。
  - `/mcp` 需要 `observe:mcp:call`；`/actuator/**`（health 以外）一律拒绝；其余路径没有有效身份返回 401。
  - 错误响应统一 `{"code":401|403,"message":"…"}`：401「未登录或登录已过期」，403「没有权限执行该操作」。越权访问别人的会话 / 文档返回 404，不暴露它是否存在。
  - **SSE 接口上的错误要自己写响应**：`produces = text/event-stream` 的接口（`/chat/stream`）里，`@RestControllerAdvice` 返回的 JSON 响应体会因为内容协商失败变成 500（`AuthExceptionHandler` 是直接写 `HttpServletResponse` 的，不受影响）。所以 `ChatController.stream` 的会话归属校验失败时由控制器直接写 404 JSON 再返回 `null`，不走全局处理器。新写 SSE 类接口时照此处理（2026-12-04 实测：用户往别人的会话发流式消息曾返回 500）。
  - **聊天里的运维诊断按 `ops:diagnose:run` 判**（2026-12-04 终审后补）：`/chat/stream` 只要求 `chat:chat:send`，但选「运维诊断」会进诊断 agent，它能查全平台的日志与链路，等价于 `/diagnose/*`。所以 `AgentBranchDispatcher.runAgentBranch`（显式选择、规则短路、意图路由、会话恢复都从这里进）在入口按同一个权限点判，没权限就回一条提示（落库为助手消息）、不进诊断。出厂 `USER` 带这个权限；不想让普通用户做诊断，在角色管理里去掉它。没有身份时（未装鉴权模块）放行；免登态由过滤器注入持有全部权限的 `local-admin`。一个接口里按参数分流到多种能力时，`@PreAuthorize` 管不到分支内部，要在分支入口自己判——对外 MCP 的 `oo_*` 工具也是同样的道理。
- **接口**：
  - `POST /auth/login` → `{accessToken, tokenType:"Bearer", expiresIn, user:{id, username, realName, roles, permissions}}`；`POST /auth/logout`；`GET /auth/codes` → 权限码数组；`POST /auth/password`（`oldPassword`、`newPassword`）改自己的密码。原 `GET /auth/me` 已删除。登录接口有两处容易改坏（2026-12-04 验收时都回过）：**判空要在密码比对之前**，用户名不存在时必须走 `BadCredentialsException` 返回 401，否则空指针变 500；`roles` / `permissions` 要用 `new ArrayList<>(set)` 平铺成字符串数组，写成 `List.of(set)` 会变成嵌套数组。
  - `GET /user/info` → `{id, username, realName, roles, permissions, homePath}`；`GET /menu/all` → Vben 菜单树（当前前端走静态路由，没有用它）。
  - `GET /system/users?page&size&keyword`、`POST /system/users`、`PUT /system/users/{id}`（姓名 / 启停）、`PUT /system/users/{id}/roles`、`PUT /system/users/{id}/password`、`DELETE /system/users/{id}`（停用）；`GET /system/roles`、`POST /system/roles`、`PUT /system/roles/{id}`、`DELETE /system/roles/{id}`（停用）、`PUT /system/roles/{id}/permissions`；`GET /system/permissions`（权限点树）。
  - 保护规则：不能停用自己、不能去掉自己的 `ADMIN`、系统至少保留一个启用的 `ADMIN`、内置角色不可删、还有用户的角色不可删、内置 `ADMIN` 的授权不可改。
- **守护测试**（`platform-bootstrap`）：`RoutePermissionGuardTest` 扫描全部控制器——每个接口方法都要有类级或方法级 `@PreAuthorize`（公开清单里的除外）、注解里的权限码必须存在于 init.sql 的种子里、每个 BUTTON 码必须被接口引用或列入「只做数据范围判断」的白名单（`chat:conversation:list-all`、`chat:conversation:manage-all`、`knowledge:document:read-all`、`agent:trace:list-own`、`agent:compare:run`）。新增控制器漏写注解会直接测试失败。
- **MCP 端点**：`McpApiKeyAuthenticationFilter` 用 `mcp.server.api-key`（环境变量 `MCP_SERVER_API_KEY`）保护 `/mcp` 协议端点，接受 `X-API-Key: <key>` 或 `Authorization: Bearer <key>`，常量时间比对。命中 Key 的请求是服务身份 `mcp-service`：只有 `observe:mcp:call`，文档范围只有公开内容。Key 未配置时 `/mcp` 不做 Key 校验，但鉴权开启后仍要带平台 token（且用户有 `observe:mcp:call`）；配了 Key 而请求带的是平台 JWT 时，按该用户的身份处理。`/mcp/admin/**` 不走 Key，走 `observe:mcp:admin`。
  - **按工具判权**（2026-12-04 终审补）：`/mcp` 上的 7 个 `oo_*` 诊断工具读的是全平台的日志与链路，和系统接口里的看板数据接口（`ObserveController`）是同一批数据，所以 `McpToolCallAuthorizationFilter`（排在 `JwtAuthFilter` 之后）逐个检查 `tools/call` 请求体里的工具名：调 `oo_*` 要有 `observe:dashboard:view`，否则整个请求 403（批量请求里混进一个也整批拒绝）。`tools/list` 不拦，普通用户仍能在列表里看到这些工具，只是调不了——Spring AI 把所有 `ToolCallbackProvider` 聚合成一份工具清单，没法按调用方裁剪，只能在调用时判。出厂 `USER` 没有 `observe:dashboard:view`，所以默认配置下普通用户 token 和 API Key 都调不了 `oo_*`。要让 API Key 能调，显式打开 `mcp.server.api-key-observability-tools`（环境变量 `MCP_SERVER_API_KEY_OBSERVABILITY_TOOLS`，默认 `false`，两个 compose 文件都已透传），打开后服务身份多一个 `observe:dashboard:view`。修复前普通用户 token 和 API Key 都能调全这 7 个工具（首轮终审发现）。
  - **过滤器读不懂的请求体一律 400、不放行**（2026-12-04 第二轮终审发现）：MCP 服务端解码非法字节时替换成 U+FFFD 继续处理，过滤器第一版「解析失败就放行」，请求体里塞一个非法字节（或声明 `charset=ISO-8859-1` 再放一个 Latin-1 高位字节）就能绕过判权——旧镜像上实测普通用户 token 与 API Key 都执行了 `oo_*`。所以过滤器按服务端同一口径取字符集解码（Content-Type 声明的字符集，没声明按 UTF-8），解码或解析失败直接 400；解析比服务端严（不留尾随值、不认重复键、`tools/call` 的工具名必须是字符串），严出来只会多拒。教训：**在过滤器里替下游做判断时，「我读不懂就放行」等于把判断权交回去**——要么读得懂且判断一致，要么拒绝。`McpToolAuthorizationChainWebMvcTest` 让请求真的穿过安全链，守住「过滤器已挂链且在 JWT 过滤器之后」（直接 new 过滤器的单测发现不了挂链那一行被删）。
  - **先判身份，再读请求体，读有上限**（2026-12-04 第三轮终审补）：`McpToolCallAuthorizationFilter` 排在路径规则之前，原来对每个 `POST /mcp` 都先把请求体整体读进内存——包括 token 已失效的请求（JWT 过滤器验签失败不设身份、照常往下传；没配 API Key 时匿名请求也走这条路），而网关允许 200 MB 的请求体、堆只有 512 ~ 768 MB。只影响可用性，不是越权，且只在鉴权开启时成立。现在匿名或没有 `observe:mcp:call` 的请求不读请求体、原请求进链，由路径规则回 401 / 403（权限码与 `SecurityConfig` 共用一个常量）；能进 `/mcp` 的请求最多读 1 MB（先看 `Content-Length`，再按「多读一个字节」有界读取，分块传输也兜住），超过回 413。真实容器上的前后对比：修复前带无效 token 的请求拿到的是过滤器自己的 403 / 400、1 MB 以上的请求体整个读完再回 400；修复后分别是 401 和 413。教训：**排在鉴权前面的过滤器不要替下游先读请求体**——要么先确认这个请求本来就会被拒绝，要么给读取设上限。

## 数据隔离（2026-12-04）

- **会话**（`platform-business`）：`sa_conversation.owner_user_id` 记属主（存量会话回填 `local-admin`）。`ConversationAccessService` 统一判权：读 = 本人或 `chat:conversation:list-all`；写（发消息、删除、取消）= 本人或 `chat:conversation:manage-all`；越权一律 404。接入点：`ChatController` 的全部端点（`/chat/stream` 在起线程之前校验）、`AgentTraceController` 的 `by-message`、`DiagnoseController`、`BadcaseServiceImpl`（点踩与反馈标记，经 `platform-common` 的 `ConversationOwnership` SPI，所以纯脚手架模式没有 business 也能编译）。持 `agent:trace:list` 的人可以查看所有人的轨迹、诊断任意链路。
- **文档与文件集的可见范围**（`platform-ingestion`）：`sa_document`、`sa_doc_collection` 各有 `owner_user_id` 和 `visibility`（`PUBLIC` / `PRIVATE`；存量数据与新建默认 `PUBLIC`，属主回填 `local-admin`）；授权表 `sa_doc_acl(target_type, target_id, subject_type, subject_id)`，主体是角色或用户（`sys_role.id` / `sys_user.id` 的字符串）。
  - 规则：文件集里的文档跟随文件集，文档自己的设置不生效；独立文件用自己的设置。私有的对象对属主、被授权的角色或用户、持 `knowledge:document:read-all` 的人可见。
  - 上传可以带 `visibility`（同步、异步入库都透传）；指定了文件集时，上传在入库之前先校验文件集存在且调用方有权管理，否则 404（2026-12-04 终审补：有上传权限的人本来可以把文档放进别人的文件集）；入库时文件集已经不在了（异步入库的窗口内被删），文档收紧为 `PRIVATE`，不按上传参数兜底。归集时文档改为跟随目标文件集；删除文件集时把可见范围与授权复制给其中的文档；移出文件集的文档继承原文件集的私有设置。
  - 接口：`GET|PUT /docs/collections/{id}/visibility`、`GET|PUT /docs/{docId}/visibility`（对文件集里的文档返回 400，要去文件集上设置）、`GET /docs/acl-subjects`（授权界面用的角色与用户候选）。文档列表、分页、详情、正文、文件下载和 `DocumentCatalog` 都按可见范围过滤。
  - 写操作还要过属主校验：改可见范围、改 / 删文件集、归集、删文档，要求 `knowledge:document:read-all` 或者是属主（文件集里的文档也认文件集的属主），否则 404。只持 `assign` / `delete` 权限的自定义角色动不了别人的私有内容。
  - 归集 / 移出文件集时同步向量表的 `metadata.collection_id`（`DocCollectionServiceImpl.syncVectorCollectionMetadata`；检索按文件集过滤读的是向量 metadata，不是 `sa_document.collection_id`）。2026-12-04 在真实库上踩到两个坑并已修复：向量表的 `metadata` 列是 `json` 不是 `jsonb`，`jsonb_set` 要写成 `metadata::jsonb … ::json`；JdbcTemplate 的参数顺序必须和 SQL 里 `?` 出现的顺序一致（之前 docIds 与 collectionId 写反了，归集返回 200 但同步 0 行）。同步语句失败会让整个归集回滚并报错，不再吞异常。回归测试 `DocCollectionServiceImplVectorSyncTest` 逐位断言参数顺序。删除文档只删业务表与向量，不删对象存储里的源文件（需要时另调 `DELETE /storage/delete`，它的 `key` 参数是**对象 key**（源文件地址里 `<桶>/` 之后的部分），不是完整地址：传完整地址时对象存储删的是一个不存在的 key，照样返回成功，文件其实还在，删完要回查（2026-12-04 验证脚本因此留下过 16 个文件））。
- **检索与缓存**（`platform-knowledge`）：`platform-common` 的 SPI `DocumentAccessResolver` 为当前用户解析 `AccessScope`（全部可见 / 只可见这些文档 / 排除这些文档 / 无可见文档，带一个稳定的 `scopeKey`）。检索入口先解析范围再算缓存键，向量、SQL 关键词、BM25 三个通道都追加 `doc_id` 条件；可见文档不超过一半用 `IN`，否则用 `NOT IN`；无可见文档直接返回空。检索缓存键、精确答案缓存键都含 `scopeKey`；语义答案缓存表 `sa_cache_answer.scope_key` 按范围隔离（存量行为 `all`）。
- **评测不按人隔离**：评测数据只按权限码控制。评测跑批沿用发起人的身份与可见范围（管理员是全部文档）。
- **对象存储仍是公开读**：私有文档的源文件与图片地址被别人拿到后仍可直接访问，这一轮只在接口层做了校验。私有桶 + 预签名地址是下一阶段的事。

## 系统接口（能力探测 / 看板数据 / MCP 管理台，2026-12-03）

均在 `platform-bootstrap`：

- `GET /system/bootstrap`（`SystemBootstrapController`，免 token）：返回 `authEnabled`、`appName`、`enabledModules`（按容器里实际装配的 Bean 探测，取值 `ingestion` / `knowledge` / `prompt` / `eval` / `observability` / `mcp` / `business`）、`mcpEndpoint`、`mcpToolsCount`。`-DscaffoldOnly` 打包时 `business` 自动不在列表里，前端据此隐藏对话台和 Agent 相关页面。
- `GET /observe/health`、`/observe/llm-usage`、`/observe/errors`、`/observe/slow-traces`（`ObserveController`，需要 `observe:dashboard:view`）：分别委托 MCP 工具 `oo_service_health_summary`、`oo_llm_usage_summary`、`oo_top_error_patterns`、`oo_find_slow_traces`；OpenObserve 查询未启用时返回 `{"success": false, "error": ...}`。
- `GET /observe/links`（`observe:link:view`，出厂的普通用户也有）：只返回不含账号的 OpenObserve 链接模板（trace 深链、日志查询页等）。`GET /observe/credentials`（`observe:account:view`，仅管理员）：返回 OpenObserve 展示账号。两者原先合在一个管理员接口里，导致普通用户在对话页拿不到「OO 链路」。普通用户打开链接后仍然需要 OpenObserve 账号才能看内容（社区版没有只读角色，这个账号实际是 OO 管理员），所以账号不下发给普通用户。
- `GET /mcp/admin/tools`、`POST /mcp/admin/call`（`McpAdminController`，需要 `observe:mcp:admin`）：列出内置 MCP 工具的 name / description / inputSchema / source，并在进程内直接试调，与 `/api/rag/mcp` 对外暴露的工具同源。
- `GET /agent/registry`（`platform-business` 的 `AgentRegistryController`，需要 `agent:registry:list`）：`stageDetails[].tools` 只列必需工具，可选工具单列在 `stageDetails[].optionalTools` 与 `agents[].optionalTools`（`ops_diagnose` 的 investigate 阶段是 5 个 `oo_*`，OpenObserve 查询未启用时这些工具不注册、静默缺席）。`OpsDiagnosisStages.Stage.toolIds()` 的语义仍是「必需工具」，没有改。
- `oo_service_health_summary` 的返回带 `status`（`HEALTHY` / `DEGRADED` / `CRITICAL`）和 `alerts`。阈值写死在 `OpenObserveMcpTools` 的常量里：堆使用率 80% / 90%，进程 CPU 75% / 90%，连接池排队 > 0 或使用率 ≥ 85%，Span 错误率 3% / 10%，P95 延迟 2000ms / 5000ms，采样 ERROR 日志 10 / 50 条（前者 WARN，后者 CRITICAL）。
- LLM 成本的口径：`LlmCostObservationFilter` 只处理 Spring AI 的 Chat / Embedding 两种观测上下文，单价单位是元 / 百万 token。Rerank 走自写的 `BaiLianRerankClient`，不在其中，原先费用恒为 0；2026-12-04 起由 rerank 客户端自己解析用量并写入 span，见下文「检索」。
- 向量检索原先按集合过滤的 SQL 没有可用索引，实测单次 3.2 ~ 5.3 秒；2026-12-04 换了索引与查询策略，见下文「检索」。

## 前端（`frontend-vben/`，2026-12-04 换为 Vben 5 轻量版）

来源是 `vue-vben-admin` 的 `v5.7.0` tag，按官方的精简方式只留 `apps/web-antd`（Ant Design Vue 版）和它依赖的 `packages/`、`internal/`、`scripts/`，其余 app、`backend-mock`、`playground`、`docs` 与模板演示页都删了；`VITE_NITRO_MOCK=false`，没有 mock 数据。要求 Node `^22.18.0 || ^24.0.0`、pnpm `>= 10`（`packageManager` 指定 `pnpm@10.33.4`），`.npmrc` 用 npmmirror 源。

- 目录（`apps/web-antd/src/`）：
  - `api/request.ts`：请求客户端。后端直接返回数据（没有 `{code,data,message}` 包装），2xx 即取响应体；自动带 `Authorization: Bearer <token>`；401 重新登录，403 提示「没有权限执行该操作」。
  - `api/core/`：登录、用户信息、权限码、修改密码、用户与角色管理。`api/rag/`：各业务接口。
  - `router/guard.ts`（守卫）、`router/routes/modules/*.ts`（路由）、`router/home.ts`（登录后的落地页）。`store/auth.ts`：鉴权开关探测与登录态。
  - `views/rag/`：对话台、文档预览、文档管理、Prompt、评测、Badcase、Agent 清单 / 轨迹 / 对照、可观测 3 页（控制台、链路查询、MCP 调试台），按域分目录。`views/system/`：用户管理、角色管理（权限树勾选）。`views/_core/`：登录、403 / 404、个人中心与修改密码。`components/rag/`：跨页共用的小组件。
  - `styles/legacy-tokens.css`：从旧前端搬来的页面用的 CSS 变量与骨架样式，映射到浅色 / 深色两套值。
- **权限模式是前端静态路由**：路由写在前端，`meta.authority` 填**菜单级**权限码（如 `['knowledge:document']`），守卫拿到 `/auth/codes` 后过滤掉没有权限的路由。页面里的写操作按钮用 `useAccess().hasAccessByCodes([...])` 按**按钮级**权限码显隐（如上传要 `knowledge:document:create`），和后端接口的 `@PreAuthorize` 一一对应。后端的 `GET /menu/all` 已经实现，但当前前端没有用它；以后要改成后端菜单，需要补回菜单接口调用并把 `router/access.ts` 恢复成后端模式。
- **免登模式**：守卫先调一次 `GET /system/bootstrap`。`authEnabled=false` 时不要求 token，直接拉 `/user/info`（后端注入 `local-admin`），并隐藏「退出登录」和「修改密码」入口（用户下拉、对话台顶栏、个人中心的标签；免登时顶栏按钮改为进「个人中心」）；探测失败按鉴权开启处理。`authEnabled=true` 时没有 token 跳 `/auth/login`。
- **登录后的落地页**：有 `chat:chat` 落到对话台 `#/`，否则落到第一个有权限的管理页，一个都没有就落 `#/403`。
- **对话台记住的当前会话**：`localStorage` 的 `rag_active_conv` 全浏览器共用一个键。`useChatState.initChatState` 恢复前必须先核对已加载的会话列表，只恢复列表里确实存在的会话；没发过消息的新对话不写入这个键。原因：记住的 id 可能是服务端还没有的新对话、已删除的会话，或同一浏览器上另一个账号的会话，直接拿它拉消息会 404，而全局请求拦截器会在业务的 catch 之前弹出「会话不存在」（2026-12-04 换账号登录时实测）。代价是列表第二页以后的旧会话刷新后不会自动恢复，会落到列表第一条。
- **模板文案的覆盖方式**：登录页的标题、说明在 app 自己的 `locales/langs/{zh-CN,en-US}/authentication.json` 里覆盖模板的同名键（`@vben/locales` 用 `mergeLocaleMessage` 深合并，只写要改的键）；页脚的 Vben 版权与官网链接用 `preferences.ts` 的 `copyright.enable=false` 关掉。默认头像和登录页插画仍是模板自带的图片。
- 路由（hash 模式，地址 `#/...`）：`/auth/login`、`/`（对话台，独立全屏布局）、`/preview/:docId`（文档预览，独立全屏布局）、`/admin/{console,trace,mcp,docs,prompt,eval,badcase,agents,agent-traces,compare}`、`/admin/eval/runs/:id`（运行详情，不进菜单、不单开页签）、`/admin/system/{user,role}`、`/profile`。没有对应路由的地址会落到模板的 404 页，它的「返回首页」回落地页（默认是对话台）——所以页面之间的跳转必须先注册路由再用 `router.push`，不要自己拼 `location.hash` 去一个没注册的地址。
- **评测运行详情是独立子路由**（2026-12-05 修）：`/admin/eval/runs/:id`（只接受数字 id，其余落 404）→ `views/rag/eval/run.vue` 挂 `EvalRunDetail`，`meta.hideInMenu` + `hideInTab` + `activePath: '/admin/eval'`（菜单继续高亮「评测看板」）。运行记录里的「详情」用 `router.push` 进详情；「返回运行记录」和删除运行后 push `/admin/eval?tab=runs`，`EvalDashboard` 挂载时读到 `?tab=runs` 就直接选中「运行记录」页签（列表页每次重新挂载，筛选条件和页码不保留）。`AdminEval` 加了 `meta.fullPathKey: false`，带 `?dataset=`、`?tab=` 的地址共用一个页签。原因：迁到 Vben 时只注册了 `/admin/eval`，列表靠改 `location.hash` 跳 `#/admin/eval/runs/{id}`，vue-router 匹配不到落进 404，404 的「返回首页」又回到对话台；同一批还修了预览路由——`/preview/:docId` 当时挂成了对话页组件，引用里「查看原文」打开的是对话页，已挂回 `views/rag/preview/PreviewView.vue`。
- **界面默认明亮，主题切换会记住**（2026-12-05 修）：`packages/@core/preferences` 相对上游改了两处——默认 `theme.mode` 为 `light`；`initPreferences` 的合并顺序改为「项目配置 > 用户缓存 > 默认值」（上游 5.7.0 的写法让缓存永不生效，界面上改的主题、侧栏折叠状态一刷新就丢）。`.env` 的 `VITE_APP_NAMESPACE` 是 `customer-platform.rag-vben`：偏好设置和登录态都按它分桶，改这个值等于让所有浏览器恢复默认偏好并重新登录（换它是为了丢掉之前按深色默认值自动存下的偏好）。详见 `frontend-vben/README.md` 的「相对上游的改动」。
- **两处顶栏按钮**（2026-12-05，用户要求）：对话台顶栏有日间 / 夜间切换（`views/rag/chat/index.vue` 里直接用 `@vben/layouts` 的 `ThemeToggle`，点一下切换并记住）；管理台顶栏在头像左边常驻「返回对话」（`layouts/basic.vue` 的 `#user-dropdown` 插槽，有 `chat:chat` 权限码才显示，点了 `router.push('/')`），头像下拉里原来那一项已经移除，不要再加回去，否则两个入口重复。
- 命令（都在 `frontend-vben/` 下执行）：`pnpm install`（首次）、`pnpm dev`（5666 端口，`/api` 代理到 9081）、`pnpm -F @vben/web-antd run typecheck`、`pnpm build`（产物 `apps/web-antd/dist/`）。根 `package.json` 模板自带的 `prepare` 钩子（`lefthook install`）已删除：`frontend-vben` 不是独立仓库，lefthook 会把钩子装进本仓库的 `.git/hooks`。eslint 没有纳入门禁：`apps/web-antd/src` 存量约 700 条风格类报错（导入与联合类型排序、`catch` 形参命名等），其中 `unicorn/prefer-ternary` 与本项目禁用三元运算符的要求相反，要纳入门禁得先调规则。
- **构建与部署**：产物打包进后端 jar。`bash scripts/build-local.sh` 一条命令串起「`pnpm build` → 同步到 `platform-bootstrap/src/main/resources/static/`（先清空）→ `mvn package`」。手工做就是这三步。生产构建的 `VITE_BASE` 是 `/api/rag/`，与后端 context-path 一致；hash 路由所以后端不需要 SPA 回退控制器。`.env` 里的 `VITE_APP_STORE_SECURE_KEY` 是模板占位值，对外部署前换掉。
- 旧的手写前端 `frontend/`（Vue 3.5 + Vite 6 + vue-router）已被取代，暂时原样留在仓库里；它的 `npm run gen:api`（OpenAPI → `schema.d.ts`）没有迁到新前端，新前端的接口类型是手写的。
- 入口：对话台 `http://localhost:9081/api/rag/#/`，管理后台 `#/admin/docs`，用户管理 `#/admin/system/user`，角色管理 `#/admin/system/role`。

## 检索（2026-12-04 修复后的口径）

- **`topK` 是最终返回条数的硬上限**：`MultiChannelRetrievalEngine` 入口先把 `budget.contextTopK` 压到不超过 `topK`（精排超采、父块折叠都按收口后的数走），后处理链跑完再截断一次。`topK <= 0` 表示不限制。之前整条链只读 `contextTopK`、父块折叠后不截断，`topK=3` 实际返回过 19 条。评测旁证（2026-12-04，LiveRAG 数据集等距抽样 40 题、只检索不生成答案）：A 组传 `topK=0`、B 组用默认值，两组的 recall@5 / @10、precision@5 / @10、MRR、nDCG、context_recall / precision 逐题完全一致。**但这两组实际等价**：`topK=0` 被当成「没传」，最终仍截断到 `contextTopK`（10），所以这只说明结果稳定，不能当作「相对修复前无回归」的证据。硬上限的直接证据是实测（传 1 / 3 / 7 → 返回 1 / 3 / 7 条，不传 → 不超过 10 条）和单测；没有和修复前的代码做过真正的对比。
- **向量通道**（`VectorSearchChannel`，手写 JDBC）：
  - 向量索引只有一个：`idx_spr_ai_store_vec_emb_half`（`hnsw ((embedding::halfvec(1024)) halfvec_cosine_ops)`，54 MB）。查询写成 `embedding::halfvec(<dim>) <=> ?::halfvec`，向量以文本绑定。旧的 float4 索引 `idx_spr_ai_store_vec_emb`（171 MB）由 init.sql 删除；`spring.ai.vectorstore.pgvector.initialize-schema` 没有配置，没有东西会在启动时把它建回来。
  - 另有两个表达式 b-tree 索引：`idx_spr_ai_store_vec_doc`（`metadata->>'doc_id'`）、`idx_spr_ai_store_vec_coll`（`metadata->>'collection_id'`），用于行数统计。
  - 带过滤条件时先做一次带上限的行数统计（`LIMIT exact-knn-max-rows + 1`）：命中行数不超过阈值（默认 3000）走精确 KNN（关 `enable_indexscan`）；否则走 HNSW（`hnsw.ef_search=200`、`hnsw.iterative_scan=relaxed_order`，并关 `enable_seqscan` / `enable_bitmapscan` / `enable_sort`，否则规划器会改走 b-tree 全取再排序）。每次执行 `SET plan_cache_mode = force_custom_plan`，结束 `RESET` 全部 GUC。
  - 为什么这样选：过滤后只有几百行时精确 KNN 约 15 ms，钉住 HNSW 要 100 ms 以上；两万行的大子集钉住 HNSW 约 6 ms，让规划器自己选会到 0.7 ~ 1.1 秒。
  - 召回对比（3 条查询、上限 60 条、与精确 KNN 比）：halfvec + `ef_search=200` 为 58 / 57 / 59，调到 100 掉到约 85%，所以保持 200。
  - 配置：`rag.search.channels.vector.ef-search`、`exact-knn-max-rows`、`query-timeout-seconds`。
  - **耗时口径**：`VectorSearchChannel` 报告的 `latencyMs` 和日志里的「耗时」都包含查询向量的 embedding 接口调用（text-embedding-v3 单次约 200 ~ 350 ms，查询向量缓存默认关闭），数据库侧的 KNN 只有几毫秒（`pg_stat_activity` 采样到的活动时间 3 ~ 10 ms；更早口头报过的 `EXPLAIN ANALYZE` 数字没有留原始输出，不作依据）。评估向量检索本身的耗时要扣除 embedding，或直接在 psql 里量。同口径的端到端对比：修复前 `rag.channel.vector` p50 1,134 ms / 最大 6,592 ms（线上 OpenObserve 里 14 天的 9 个样本，原始数据没有落盘），修复后热查询 p50 在 201 ~ 467 ms 之间、容器启动后的第一次 0.8 ~ 1.3 秒（2026-12-04 七轮实测，脚本在应用层计时）。两边的量法不完全一样，线上效果要上线后看 OpenObserve 的真实数据。
- **Rerank 用量与费用**：`BaiLianRerankClient` 解析百炼响应里的 `usage`（多批求和），在 `rag.rerank.call` span 上写 token 与费用（单价取 `LlmPricing` 的 `qwen3-rerank`，单位元 / 百万 token）。**百炼 rerank 响应的 `usage` 只有 `total_tokens`**（实测：`{"usage":{"total_tokens":99}}`，没有 `prompt_tokens` / `input_tokens`），所以读取顺序是 `prompt_tokens` → `input_tokens` → `total_tokens`，并且全部按输入计费。之前这个 span 上的 token 数是 OpenObserve 入库时按文本长度估算的，费用恒为 0；第一版修复只读了前两种字段名，单测用的是想当然的响应形态，到真实接口上仍然读成 0。
- **按可见范围过滤**：见「数据隔离」。

## 关键架构决策

1. **Spring AI = infra-ai**：ChatClient 替代 LLMService、VectorStore.add 替代 EmbeddingService+VectorStoreService、PgVectorStore 替代 VectorStoreService、ChatMemory 替代 ConversationMemoryService。Rerank 无 Spring AI 统一抽象，自研 RerankClient 调百炼。
2. **节点引擎**：入库走 IngestionEngine（链式执行 + ConditionEvaluator 条件 + DB 配置驱动 sa_ingestion_pipeline/node），6 节点可插拔（按 nodeType 匹配 IngestionNode bean）。对应原 ragent 入库编排。
3. **查询链**：已实现 `ChatOrchestrator`（normalize→rewrite→intent→分支[ops诊断/nonQuery/emptyRetrieval/RAG]→agent编排→postprocess→stream，各步短路）。**意图路由优先级（2026-09-11，同日二次修正）**：会话恢复/traceId 短路 > **用户显式选择范式**（只认 `?agentChoice=`——新前端用户主动选择时才发送：ops_diagnose 直接进诊断跳过意图分类、knowledge 压制诊断劫持；`?agent=` 回归纯兼容语义仅管 RAG 链内编排，不参与意图路由——旧客户端默认携带的 agent=knowledge 不得被误判为显式选择）> **意图识别**（自动档=不带 agentChoice：needs_diagnose 且 confidence≥`rag.chat.diagnose-min-confidence`(0.6) 才进诊断，低置信度落回知识检索）> 默认知识检索。前端范式选择器 Auto 档（默认，chatParadigmOptions；显式选择时 agent+agentChoice 双发）。SSE 事件：trace→clarify（新，追问）→citations→message→meta，前端 chat.ts 对未知事件静默丢弃。
4. **Agent 体系（2026-08-28 重构，2026-09-10 workflow 引擎化，2026-09-11 包重组+工具分层，同日二次泛化）**：
   > **2026-12-03 更正**：下面这段是 2026-09 前后的历史记录，描述的是接入 `platform-agent-core` 之前的自研分层。现在 Agent 的执行、会话恢复、工具注册都在 `platform-agent-core`（图定义 + `Engine`），业务侧的装配集中在 `platform-business` 的 `engine/AgentEngineConfiguration`（`AgentCatalog` + 各 `*GraphFactory` / `*WorkflowFactory` + `StageModule`），调用链见上文。文中提到的 `ToolLoopEngine`、`BuiltinToolProvider`、`McpToolProvider`、`JsonToolCallAdapter`、`LoopExitChecks`、`ArchitectureFitnessTest`、`ReplanChecker`、`WorkflowAgent`、`RagParadigm` 在当前仓库里已经不存在（后两个只剩注释里提到）；`ToolProvider` 现在是 agent-core 的接口 `com.agentframework.engine.toolexecutor.ToolProvider`，和这里说的不是一回事。仍然有效的部分：HITL 相关概念、范式名（`knowledge` / `ops_diagnose` / `react_loop`）、`GET /agent/registry` 端点。
   包结构按领域单向分层——core（SPI/工具循环内核/轨迹数据契约，SlotQuestion 出参渲染单元随 ClarifyRequest 落 core）← slot（纯槽位机制：SlotSpec 声明式 normalizer + Evaluator/Merger，**目录显式传参无隐式默认**）← workflow（引擎+StageSpec+Replan，**骨架零业务**：ReplanChecker 的 prompt 经 WorkflowDefinition.replanPromptKey 注入）← impl（Agent 装配，ops 目录/槽位/agent 聚在 impl.ops，新 workflow agent 复制此模式），registry 为顶层聚合（AgentRegistry/RagParadigm/Controller，LEGACY_ALIAS 唯一真身在 RagParadigm），trace/session 为独立持久化域（session TTL 配置已提通用层 rag.chat.agent.session-ttl-minutes，ops 段兼容 fallback），tools 按域分包（rag/ops/control/support），controller 随域走。**扩展故事：新增 workflow agent = ① @Component implements WorkflowAgent（definition 声明 agentType/槽位/抽槽 promptKey/阶段/replanPromptKey/maxAdjustRetries）② RagParadigm 加枚举值（刻意的路由注册点）③ 前端选项；pipeline/引擎/registry 零改**——pipeline 路由已泛化：resume 按 session.agentType 路由（空白回 ops 兼容存量数据）、显式 agentChoice 按 instanceof WorkflowAgent 分流（检索型范式仍走 RAG 链）、意图路由常量化。工具 = 自描述 AgentTool（name/description/JSON Schema/annotations），**来源统一走 ToolProvider**（BuiltinToolProvider 收 @Component bean + McpToolProvider 桥外部 MCP），ToolRegistry 只做注册与执行收口，分层边界由 ArchitectureFitnessTest 守（9 条规则：core/slot/workflow/tools/session/trace 方向 + 工具子系统内部分层，含包结构存在性断言防前缀失效空转）；循环 = ToolLoopEngine 原生 function calling 手动驱动（internalToolExecutionEnabled=false），tool-call-mode: json 为降级逃生门（JsonToolCallAdapter 与引擎同包，出环前置检查共享 LoopExitChecks）；范式 = knowledge（eval 基准）/ops_diagnose/react_loop（对照轴）。旧 naive/react 的 ?agent= 值经 alias 映射。能力清单端点 GET /agent/registry（旧字段 type/label/stages/tools 稳定，2026-09-13 增强 workflowId/slots/stageDetails/policy/agent+workflowPromptKeys 两层拆分；管理后台「Agent 清单」页与范式选择器共用，Agent×Workflow 组合结构可视化）。
5. **手写 JDBC，不走 Spring AI VectorStore**：入库 `IndexerNode` / 查询 `VectorSearchChannel` 均手写 JDBC 直写 pgvector 表（cosine + HNSW），**未用** Spring AI `VectorStore`/`Document` 抽象。表格原文进 content、key-value 仅算 embedding 后丢弃，**不塞 `metadata["raw_content"]`**（旧描述未实现）。
6. **表前缀 sa_**：业务表 sa_document / sa_doc_collection / sa_ingestion_task / sa_ingestion_task_node / sa_ingestion_pipeline / sa_ingestion_pipeline_node / sa_conversation / sa_message / sa_agent_trace / sa_agent_session / sa_eval_dataset / sa_eval_item / sa_eval_run / sa_eval_metric，加上文档授权表 sa_doc_acl 与 RBAC 五表 sys_user / sys_role / sys_permission / sys_user_role / sys_role_permission（spring.sql.init 幂等建表），避免与同库 15_ragent 表冲突。向量表 spring_ai_store_vector 由建表脚本管理（手写 JDBC 读写）。
7. **ingestionChatClient 独立 bean**：裸 ChatClient（不带 Advisor），给 Enhancer/Enricher/意图分类/槽位抽取/replan 纯 LLM 调用用；ragChatClient 给查询回答用（无 Advisor 挂载）。
8. **人在环中 HITL（2026-09-19，P1–P3 落地，设计见 `docs/plans/hitl-and-task-qa.md`）**：挂起/恢复原语统一承载四种人机协作（问信息/决策移交/计划审批/关键确认），协议件 `HumanRequest`/`HumanResponse` 在 agent-core `definition/workflow`。**P1**：replan 的 escalate 从死亡终点改为 DECIDE 挂起（附证据 + 点选项，终止是选项之一），`pending_human_request` 槽位暂存，结构化 clarify 透出到前端决策卡片。**P2 回复解释器**：`ops/HumanResponseInterpreter`（prompt 资产 `workflow/ops_diagnose_v2/human-response`）把自由文本解析成 `{decision,directive,slots,overrides,autonomy_hint}`——三条防线（点选回传不耗模型 / 模型不可用即退化 `HumanResponse.parse`，最坏 = P1 / 槽名白名单 + 按当前值调和分桶误差）；AskMissing 解释器抽到槽则跳过抽槽器；directive 进 think prompt（软消费不改图）。**P3 自主档位**：`AutonomyLevel`(L1/L2/L3) × `AutonomyPolicy`（目录声明 ∩ 会话档位，只能收紧）管 auto-resolve 三层；档位优先级 请求参数 `?autonomy=` > 回复里的 `autonomy_hint` > `sa_agent_session.autonomy_level` > L2。**P3 槽位来源**：`SlotProvenance` 状态机（rule/default/llm/log_query/user_override）沿用 `inferred_slots` JSON；新确定性协议 `#override:<slot>=<value>`（零模型调用），卡片渲染「槽位 = 值 + 来源角标 + 改成 …」。

9. **缓存层（2026-09-10，Redis 持久化 + Sentinel-lite 频率策略 + 动态限流 + 语义缓存）**：`rag.cache.*` 配置（总开关+每层 enabled/ttl/admission-threshold）。五层：意图（仅 conf≥0.7）/检索结果/日志工具（trace_id 24h，时间窗 60s 分钟桶 key）/精确答案（重放 citations→message→meta）/查询 embedding。失效 = docver 版本号（入库挂 IngestionEngineService 双 INCR `_all`+collectionId，key 拼版本自然换，不做 keys 扫删）+ TTL 兜底。装饰器 @Primary（CachingIntentClassifier/CachingRetrievalEngine），**检索缓存 key 必含 SearchContext 全参数**（eval 参数扫描正确性硬约束）与当前用户的文档可见范围键；LogDiagnoseService 故意注入具体类绕过缓存保实时。**频率策略**（统计/决策/编排三分离：FrequencyTracker 只计数、CacheFrequencyPolicy 纯函数决策）：**2026-09-11 统计器进程内化**（Sentinel LeapArray 朴素版：每 key 16 槽环形时间桶，槽打包「桶纪元<<32|计数」，写 O(1) CAS、求和 O(16)；`rag.cache.freq-max-keys` 上限 + 冷 key sweep）——原 Redis INCR+EXPIRE 每请求固定多 4 次 RTT，统计开销反超缓存收益，且 Redis 故障连带频率策略失效；进程内后热路径零 Redis 调用、降级期准入照常（多实例计数偏低/重启清零为已知取舍，单实例无碍）。窗口内出现满阈值才写（retrieval/answer 默认 2，防长尾一次性查询污染；eval 走 metadata.intent=EVAL 旁路），命中且窗口计数达热度档（≥5 ×4 / ≥20 ×10）延长 TTL——key 含 docver 所以 TTL 只是内存旋钮，延长零正确性风险。**动态限流（熔断联动）**：RedisHealth 共享断路器（连续 5 败 → OPEN 冷却 30s → 半开探测恢复），RedisCacheStore/DocumentVersionStamp 两处共用——慢死形态（连接挂起×每请求 7-8 次操作×3s）等待归零；DegradeGuard 在降级期对昂贵路径（LLM 流式/ops 诊断）限并发 `rag.chat.degrade-limit: 8`（健康期零成本直通，检索侧由 ragContextExecutor 天然 bulkhead），拒绝发礼貌 SSE 提示；connect-timeout 收紧 1s。**语义缓存**：sa_cache_answer（pgvector 1024 维 + HNSW cosine），exact miss 后按归一化问题 embedding 相似度 ≥0.95 命中重放（同范式+同 docver 进 WHERE）；失效靠 docver+概率清理（TTL/容量），无反馈机制；写入不做频率准入（字面不同的重复问题正是靶子）；QueryEmbedder 统一查询 embedding（向量通道与语义缓存共享缓存）。**按可见范围隔离（2026-12-04）**：同一个问题，能看到私有文档的人和无权的人检索结果不同，所以检索缓存键、精确答案缓存键都含范围键，语义缓存按 `sa_cache_answer.scope_key` 读写；否则 A 用户带私有引用的答案会被重放给 B 用户。Redis 侧 maxmemory+volatile-lru 兜底（只逐出带 TTL 的缓存 key，MQ stream/docver 无 TTL 不受影响）。

10. **鉴权与数据隔离（2026-12-04）**：权限点目录是 init.sql 里的数据，接口用 `@PreAuthorize` 声明；鉴权域独立成 `platform-auth`，能力域模块不依赖它，靠 `platform-common` 的 SPI 拿「当前用户、能看哪些数据」。会话按属主隔离，文档有可见范围与授权，检索与缓存按可见范围过滤。细节与取舍见「鉴权与访问控制」「数据隔离」。

## 运行 / 验证

- 端口 **9081**，context-path `/api/rag`
- JDK：`D:/03_developtools/02_jdk/ms-21.0.11`（02_jdk 是多版本聚合目录，须指到子目录；原 temurin-21.0.11 目录已空，改指 ms-21.0.11）
- IDEA 启动：**Shorten command line = JAR manifest**（依赖多，默认超 Windows 命令行长度限制）
- spring.sql.init 启动自动建业务表与 RBAC 表（sa_*、sys_*、sa_doc_acl + 向量表 spring_ai_store_vector，幂等；也负责回填属主与可见范围、维护权限点种子）
- Knife4j：`/api/rag/doc.html`；前端：在 `frontend-vben/` 下 `pnpm dev` → `localhost:5666`；页面入口与前端构建同步步骤见上文「前端」
- 单独跑某个模块的测试要带 `-am`（如 `mvn -B test -pl platform-bootstrap -am`）：`platform-auth` 等内部模块没有 install 到本地仓库，不带 `-am` 解析不到依赖
- 本地 Docker 重建（项目根执行）：`docker compose --project-name 20_springai-rag --project-directory . -f docker/docker-compose.yml --env-file .env up -d --build --no-deps app`，健康检查 `GET /api/rag/actuator/health`；开启鉴权只需在运行该命令前 export `RAG_AUTH_*` 变量（shell 变量优先于 `.env`）
- traceId：日志每行带 `[traceId,spanId]`（Micrometer OTel），OTLP 可发 OpenObserve
- 链路里保留什么（2026-12-05，用户反馈 OpenObserve 瀑布 / DAG 太乱）：一条对话 trace 只留主线——入口 → `rag.chat` → `agent:*` → `workflow:*` → `node:*` → `tool:*` / `rag.*` → `chat / embedding {model}`；框架层的重复 span 不留。① Spring AI 的外层包装（ChatClient、Advisor）和模型自己的 HTTP 请求并入模型 span：`SpringAiSpanShapeTracingHandler`（排在 Boot 发送端传播 handler 之前，按「模型调用下第一条出站 HTTP」认领传输请求），开关 `telemetry.springai.collapse-model-call-spans`；**包装层不能用 `ObservationPredicate` 关**——流式路径靠 Reactor 上下文显式传父观测，关掉后模型 span 取不到父节点、会另起一条 trace（踩过）。② Spring Security 鉴权观测、JDBC 的 `SET` / `RESET` 不产生 span（`management.observations.enable.spring.security`、`JdbcObservationConfig`）。③ Langfuse 键映射默认关（`telemetry.langfuse.attribute-mapping.enabled`）：映射出的 `langfuse.observation.*` 是步骤 IO 的同值副本，占属性量三成。④ 步骤输入只收业务参数（Servlet 请求 / 响应、流、SSE 发射器不收，`TelemetryStepAspect#stepInput`），SQL 解析失败时 span 名按「命令 + 表」兜底（BM25 的 `@@@`）。实测一条知识问答 71 个 span / 1.45 MB → 40 个 / 64 KB；排查时想看逐层细节，把对应开关改回去。业务 SQL 叶子（13 个，多数 5 ~ 11 ms，BM25 查询 120 ~ 300 ms）和图框架的过路节点（`node:kb_route` 等，各 5 ~ 11 ms）是有意保留的。
- 追踪列表里只留主链路的 trace（2026-12-05，用户反馈「为什么这么多的小 traces」）：列表里的小 trace 主要是**没有入口的碎片**——共用的 otel-collector（在 `docker-infra`，本项目只读）有一条 `filter/drop-noise` 规则，丢掉所有名字以 `http get ` 开头的入口 span（不带 `session.id` / `gen_ai.system` 的），子 span 却照常转发；修复前 26 小时约 7100 条 trace，其中约 5600 条是没有入口的碎片、带入口的约 1500 条，页面每刷新一次就多几条只剩 SQL 的碎片。应用侧收口在 `TraceRootPolicyConfig`：只有 `telemetry.tracing.http-roots` 列出的 HTTP 入口新开 trace，其余请求的入口 span 判不采样、子 span 经 `ParentBased` 跟随不采样，整棵不产生 span（默认：`POST /chat/stream`、`POST /mcp`、`POST /docs/upload*`、`POST /eval/runs*`、`POST /eval/badcases/*`、`POST /diagnose/trace`）；定时任务观测关掉（`management.observations.enable.tasks`）。三个要点：① 采样器在 span 启动那一刻拿不到路由（micrometer 桥先用空名字建 span、请求结束才改名，`RequestContextHolder` 也还没绑定），所以取代 Boot 的接收端 handler，在入口 span 启动前把方法和路径递给采样器。② **不能用 `ObservationPredicate` 关入口**：入口没有 span 后子 span 各自成根，碎片更多。③ 白名单里不要加 GET——collector 会把入口丢掉，又变成碎片；要放开先改 collector 那条规则。不从 HTTP 入口开始的根 span（后台的模型调用、`eval.item`）不受白名单限制，它们带模型用量和费用。
- Docker 部署（本地/服务器 compose、端口、账号、表结构迁移、运维）见 `docker/README.md`；本地中间件在 `docker-infra`（见上）；打包→部署分步手册见 `docs/deploy.md`
- **dev 服务器（2026-12-05 全新部署）**：主机是 `.env` 的 `SERVER_IP`（ssh 用户 root）。项目在 `/srv/www/springai-rag`，是部署包 `dist/spring-rag-<日期>.tar.gz` 解开的（服务器上没有 git、python3）；compose 用 `docker/docker-compose.dev.yml`（在项目根带 `--project-directory .`），项目名 `springai-rag`，容器 `rag-postgres` / `rag-redis` / `rag-rustfs` / `rag-openobserve` / `rag-app`，宿主端口 9081 / 5433 / 9000 / 5080。`.env` 只存在于服务器（鉴权开启、`RAG_AUTH_LOGIN_PREFILL=true`，数据库 / 对象存储 / OpenObserve 账号密码、JWT 密钥、`admin` 密码都只在那一份数据卷和这个文件里；文件丢了只能到各服务里重置密码）。对外入口经 nginx 80，和另外两个项目（`quiz`、`duobao`）**共用一个 `server` 段**：本项目只有 `/api/rag/`、`/storage/` 两段 location（`docker/nginx/springai-rag.locations.conf`），合并前的备份是 `/etc/nginx/conf.d/quiz.conf.bak-20261205-160606-springai-rag`；改 nginx 前先备份、`nginx -t` 通过再 reload。机器 2 核 3.7G，没有 swap 时已加 2G（`/swapfile`）。日常升级：本地 `bash scripts/build-local.sh` 后只传 `platform-bootstrap/target/platform-bootstrap-0.0.1-SNAPSHOT.jar` 到服务器同一路径，再 `docker compose --project-directory . -f docker/docker-compose.dev.yml up -d --build app`；pom 变了才传整个 `lib/`；compose / Dockerfile / 脚本变了把对应文件传过去。服务器访问 Debian 软件源和拉镜像都很慢（postgres 镜像里 `apt-get update` 用了约 14 分钟），`rag-postgres:pg16-pgsearch` 等镜像已经在服务器上，不要轻易删。
- **dev 服务器上的语料**（2026-12-05 迁入）：按 `docs/deploy.md` 方案 A 把本地知识库整体迁了过去——文档 978、父块 5194、向量 20701、评测集 5 / 评测项 896，在用文件集 1 个（LiveRAG，库里另有 3 个本地已逻辑删除的空测试集，接口不列），源文件在 `rag-rustfs`（`customer-platform-kb` 1091 个、`customer-platform-assets` 275 个）。迁过去的文档和文件集 `owner_user_id` 都是本地的 `local-admin`、可见范围都是 `PUBLIC`，服务器上所有人都能看到和检索。**历史记录**（2026-12-05 用方案 A2 导入，`deploy-prepare.py --history` + `deploy-upgrade.sh --history`）：会话 279 / 消息 1129 / 轨迹 511、评测运行 86（逐题指标 16985 / 逐题轨迹 95）、诊断任务 46 / 发现 65 / 会话 35、Prompt 32 个 key / 75 个版本，与本地逐表一致；服务器原有的会话保留（自增编号后移 1000 万）。这些会话归 `local-admin`，只有持 `chat:conversation:list-all` 的账号（管理员）看得到。**没有迁**：诊断引擎的运行时状态（`ops_*`）、对话记忆、老记录在 OpenObserve 里的链路和日志。历史记录导入对一台服务器只能做一次（再导同一批表会撞主键并整体回滚），本地新增的评测记录目前没有增量同步的办法。本地语料变了要同步到服务器：重跑 `deploy-prepare.py` → 上传 dump / tgz / `ensure-schema.sql` → `deploy-upgrade.sh --corpus … --storage …`；注意它会**整体替换**服务器上这 6 张表，服务器上新上传的文档会被清掉，动手前先确认服务器上没有要保留的新文档。
- **服务器 ssh 的三个坑**（2026-12-05 实测）：① sshd 会间歇性在握手阶段断开连接（`Connection closed … port 22`），网页入口不受影响，隔几十秒重试即可，操作要写成可重入的（先查有没有在跑 / 有没有日志再启动）；② 长任务（导入、重建镜像）用 `nohup … > 日志 2>&1 < /dev/null &` 放后台再轮询日志，不要挂在前台连接里；③ 经 stdin 传脚本执行（`ssh … 'bash -s' < x.sh`）时，脚本里的 `docker exec` 不能带 `-i`，否则它会把脚本剩下的内容当输入吃掉、后面的命令全不执行。另外服务器出网带宽小，浏览器首次打开管理台要下载几十个分块，等一两分钟是正常的。
- **OpenObserve 监控仪表盘「RAG 平台监控」**（2026-12-05 建）：定义和导入都在 `scripts/oo_dashboard.py`（按标题新建 / 覆盖，`--check` 逐面板核对查询），dev 服务器上已导入，入口是 OpenObserve → 仪表盘；四页 37 个面板——概览（卡片 + 趋势）、对话链路（最近对话、接口 / 步骤耗时、慢请求、错误链路）、LLM 与检索（按模型的调用量 / token / 费用、调用明细、检索通道耗时）、日志（级别趋势、类别占比、WARN / ERROR 明细）。写它时弄清的事实：① 服务器是 OpenObserve **v1.2.0**、本地是 **v1.1.2**——compose 写的是 `latest`，两边拉取时间不同；本机连不上 Docker Hub，本地镜像来自 `public.ecr.aws/zinclabs/openobserve`，按版本标签（如 `:v1.2.0`）拉不会动在用的 `latest`。② v1.2.0 的仪表盘结构是 v8：分标签页 `tabs`，栅格 192 列；接口 `GET/POST /api/{org}/dashboards?folder=default`、`PUT /api/{org}/dashboards/{id}?folder=default&hash=<读取时返回的 hash>`；保存时空值字段不落库、整数存成同值的浮点。前端源码按提交读得到（镜像构建时间对上仓库的提交，Contents API 取 `web/src/…`），面板字段怎么写以它为准。③ 自定义 SQL 的面板**必须写明 X / Y / 分组字段**（`fields.x/y/breakdown` 每项的 `alias` 就是 SQL 列名），只写 SQL 图是空的；表格关着「动态列」时只显示写明的列。④ 小数位 `config.decimals` 只能按面板设，计数和金额混在一张表里就得拆表；时间列要把字段的 `treatAsNonTimestamp` 置 false 才显示成日期时间；横向柱状图的类目轴不写轴名（会被顶部裁掉），类目名长了用 `replace()` 去前缀。⑤ 服务器链路里 `user_id`、`customer_platform_first_token_at` 全程为空，做不了按用户统计和首字延迟。⑥ 页面渲染不能用服务器账号去自动化浏览器里看（凭据不进浏览器）：做法是本机起一个同版本的一次性 OpenObserve（独立容器名 / 端口 / 数据卷，随机临时账号——账号要是邮箱格式、密码要同时有大小写字母数字特殊字符），链路走 OTLP JSON `POST /api/{org}/v1/traces` 灌、日志走 `POST /api/{org}/{stream}/_json` 灌（`_bulk` 不认 `_stream_type`；这个版本不收 5 小时以前的数据），看完连同容器、数据卷、镜像删掉。
- **系统状态监控仪表盘 + 系统指标采集器 `metrics-collector`**（2026-12-06~13 建）：定义和「RAG 平台监控」在同一个 `scripts/oo_dashboard.py`（6 个标签页、88 个查询面板加 1 段说明，默认看最近 6 小时，`--only 系统` 只处理它），本机和 dev 服务器都已导入。数据由 compose 里的 `otel/opentelemetry-collector-contrib:0.126.0` 采集（主机 / Docker 容器 / PostgreSQL / Redis / 服务探测，30 秒一次，经 OTLP 写进 OpenObserve，指标名和 OpenObserve 自带的 Host Metrics 仪表盘一致），应用自己的 JVM / 连接池 / HTTP / 日志指标不经过它。写它时弄清的事实：① **SQL 要在 v1.2.0 和 v1.1.2 上都能跑**：`GROUP BY` 只能用基础列或表达式，不能用 SELECT 的别名；不能在两张派生表之间 JOIN（报 `Ambiguous reference to unqualified field`），要把几个流 `UNION ALL` 起来加一列 `kind`，再做条件聚合；窗口函数（`lag() OVER (PARTITION BY … ORDER BY _timestamp)`）只能写在内层 SELECT 里、在外层过滤；`regexp_like`、`count(DISTINCT)`、HAVING、`GROUP BY 1`、`max(_timestamp) OVER ()` 两版都有，`rtrim(x, '0123456789')` 的第二个参数是字符集合；OpenObserve 会把值为空的字段整个省掉，所以聚合结果是空值时没有行；页面的时间过滤能传到标量子查询里。② **速率按「增量 ÷ 采样间隔」算**（`sum(d) / sum(dt) * 60`），不能除以固定的桶宽：`histogram(_timestamp)` 的桶宽随页面时间范围变。③ **单位和口径**：Micrometer 经 OTLP 上报的时间量是毫秒（`jvm_gc_pause_sum`、`process_uptime`、`hikaricp_connections_acquire_sum`），利用率是 0~1；采集器的 `system_paging_operations` 是字节数（内核的页数 × 页大小，不是次数）；`system_processes_count` 的状态分布不可信（0.126.0 解析 `/proc/<pid>/stat` 时，进程名带空格就归为 unknown），只能用总数；采集器在容器网络里，`/proc/net/tcp` 读到的是它自己的连接，做不了宿主机的 TCP 连接数；磁盘读写要排除分区（`WHOLE_DISK`），否则整盘和分区各画一条数值相同的线；JVM 各内存分区的样本时间戳各不相同，求总量要用「每个采样的平均值 × 分区数」。④ **`--check` 只证明查询能跑，数值要另外抽查**（对着 `docker stats`、`free -m`、`/proc/vmstat` 看）：这次逐个面板看数值，查出 8 个面板的数值不对并改掉。`union()` 的每一项只能是 2 元组或 4 元组，写成 3 元组会直接报错——以前会悄悄丢掉过滤条件。⑤ **采集器的坑**：配置要挂在 `/etc/otelcol-contrib/config.yaml`（挂到 `/etc/otelcol/` 会跑镜像自带的默认配置）；镜像默认非 root，读 Docker socket 要 `user: "0:0"`；`docker_stats` 默认 5 秒超时，整次采集报 `context canceled`，要设 `timeout: 20s`；导出地址是 OTLP 的基础地址（不带 `/v1/metrics`）；postgresql 要 `tls: insecure`；只有一条 pipeline 时一个采集器失败会拖住全部，按主机 / 容器 / 中间件拆成三条；内存上限 192m，实测 90~120 MB。⑥ **服务器导入镜像**：服务器拉不到 Docker Hub。本机经代理从镜像仓库 API 下载后拼出来的包是纯 OCI 布局，服务器的 Docker 26.1.4 `docker load` 不认（`open …/blobs/json: no such file or directory`），要用 `docker save` 导出的格式（带 `manifest.json`）。⑦ 本机 OpenObserve 数据卷里有 633 个 0 字节的 parquet 文件（`openobserve_openobserve-data`，在 2026-09-16 和 2026-12-11 的小时目录下），查询范围覆盖这些小时时报 `Requested range was invalid`，移出默认时间范围后才恢复；删不删留给用户决定。⑧ **版面**（在一次性实例上渲染成图逐页看过）：栅格一行 192 列，卡片一行放 3 个（宽 64）标题才显示得全，一行放 6 个（宽 32）标题被截成前几个字；说明用的 markdown 面板放 6 条要点要给到高 14（默认的高 6 只露出 3 条）；单条序列加分组的图不要设 Y 轴名称，三个字以上的轴名竖排后会被裁掉；一张图单独占半行时改成整行宽。面板是滚动到才加载的，在页面上核对时「无数据」和骨架屏可能只是还没加载完。⑨ **页面上手动改过的面板，先比对再导入**：脚本会整份覆盖仪表盘，直接导入会把手动改动画回去。服务器上「WARN / ERROR 来源 Top 20」的时间列别名被手动从 `_timestamp` 改成了 `ts`（取数的列还是 `_timestamp`），已照此改了脚本（`field()` 多了 `column` 参数，`table()` 的列可以带第三项写取数的列名）。每次导入后把 OpenObserve 里保存的定义读回来，和脚本生成的逐字段比对（忽略空字段和 `dashboardId`；v1.1.2 不保存 `config.table_expandable_rows`，这一项不算差异），两个环境都没有别的差异才算完。⑩ **本机从 Python 按裸名启动 `bash`，落到的是 WSL 的启动器，不是 Git Bash**：命令根本没执行，只吐一段乱码、返回 1，Python 这边不报错。这次提交前的密钥扫描第一遍就因此没比对到服务器的取值。要经 ssh 读服务器上的东西，写成 `.sh` 在 Git Bash 里跑，把取值放进环境变量再交给 Python 比对。
- 提交安全铁律：文档/配置里绝不写真实 IP、账号、密码、key——示例用 xxx/<占位>/${VAR}，真实值只进 .env（.env/.env.local/.env.prod 全 gitignore）；pre-commit 钩子 scripts/check-secrets.sh 自动拦截（clone 后 git config core.hooksPath .githooks 启用）

## 进度与剩余路线（2026-09-10 核查）

**主干已全部落地**（P/Q 路线 2026-08-08 核查 + 后续增量）：

- **入库（P2c–P7 完成）**：Parser 全套（Tika/MD/CSV/MinerU 9 类 + Selector）、Fetcher、Chunker（Block-Aware + StructureAware）、Indexer（手写 JDBC pgvector）、Enricher（虚拟线程并行 LLM）、Storage（Local + S3/RustFS）、MQ（RocketMQ + Redis Stream）、VLM（qwen-vl）、节点日志持久化（NodeLog→`sa_ingestion_task_node`）、文档集合（sa_doc_collection）—— 全部真实。
- **查询（Q1–Q5 完成）**：`ChatOrchestrator` 真链式、QueryNormalizer+QueryRewriter、IntentClassifier、多通道检索（Vector + Keyword SQL/BM25）、后处理（Dedup→RRF Fusion→Rerank[百炼]）—— 全部真实。
- **2026-09-10 重构**：WorkflowEngine 引擎化（决策 4）+ 编排层三组件拆分 + Redis 五层缓存（决策 9）。
- **2026-09-12 分层重构**：16 模块（框架/能力域/业务域）+ 交付端口 SPI + 编排决策回归 `business.orchestration.ChatOrchestrator`。
- **可观测性**：telemetry 在仓库内模块 `platform-llm-observability`（包根 `com.jjx.ai.llmobservability`：@TelemetryStep / TelemetryTemplate / TelemetryLogger，以及各后端的自动装配），app 侧仅 `config/telemetry/TelemetryDimensions` 做维度提取；查询链/入库链双挂 OpenObserve。
- **2026-12-02 ~ 12-03 脚手架化**：模块收口为 9 个（见文首）、Knowledge MCP Server、OpenObserve 只读诊断 MCP（7 工具）、最小鉴权、系统能力探测、前端换 vue-router + pinia（见上文章节）；同日补上当前用户身份的跨线程传播、`/agent/registry` 的 `optionalTools`、前端 OpenAPI 类型生成（`npm run gen:api`）。
- **2026-12-03 ~ 12-04 鉴权、隔离与检索修复**：Spring Security + RBAC（`platform-auth`）、会话隔离、文档可见范围与授权、检索与缓存按范围过滤、`topK` 硬上限、Rerank 用量与费用、向量索引与查询策略、前端换 Vben 5 轻量版（见上文各章节）。收尾时在真实库上又修掉三处：Mapper 不在 `*.mapper` 包导致启动失败（已加 `MapperRegistrationGuardTest` 守护）、用户分页的 `COUNT … ORDER BY` 报错、归集的向量 metadata 同步从未生效。鉴权开启态的实测矩阵（匿名、管理员、两个普通用户、API Key，169 项）最后一轮 167 项通过，未通过的 2 项都在登录接口（`AuthService.java`，来源待用户确认）；运行中又修掉两处：流式接口越权 500 → 404、Rerank 响应只有 `total_tokens` 导致费用仍为 0；浏览器检查时修掉对话台恢复失效会话弹错、登录页模板文案。终审（三轮）又修掉五处：对外 MCP 端点 `oo_*` 工具越权（含「解析失败就放行」的编码绕过）、聊天里的运维诊断未校验 `ops:diagnose:run`、上传不校验目标文件集、归集 / 入库时目标文件集不存在把文档放行为公开、MCP 工具过滤器在鉴权生效前无上限读请求体。收尾后按用户要求删掉了控制台的「接口操作台」面板和「可观测看板」「缓存面板」两个页面（见「前端」一节）。2026-12-05 按用户反馈修掉三处页面问题：评测运行详情的地址没有路由（点「详情」进 404，「返回首页」落到对话台）、引用里「查看原文」打开的是对话页（预览路由挂错组件）、界面默认深色且主题切换刷新后不保留（见「前端」一节）。评测旁证（40 题只检索，A 组 `topK=0` vs B 组默认）各项指标逐题一致，但两组实际等价，见「检索」一节。同日按用户反馈清理 OpenObserve 链路瀑布：一条对话 trace 从 71 个 span / 1.45 MB 降到 40 个 / 64 KB，做法与开关见「运行 / 验证」里的「链路里保留什么」；过程中修掉自己引入的两个回归（观测 bean 在创建期取注册表导致启动成环；用谓词关掉 Spring AI 包装层导致流式回答的模型 span 丢了父节点）。同日按用户反馈处理追踪列表里的小 trace：根因是共用 collector 的 `filter/drop-noise` 只丢 GET 请求的入口 span、留下子 span，修复前 26 小时 7139 条 trace 里 5624 条是这种碎片；应用侧用 `TraceRootPolicyConfig` 的入口白名单收口（见「运行 / 验证」里的「追踪列表里只留主链路的 trace」），部署后追踪列表只剩主链路入口。同日按用户要求给登录页加了默认填写普通用户账号密码的开关（见「鉴权与访问控制」），把整个工作区提交并推到 GitHub 分支 `feat/restructure-vben-rbac`（`9a82200`，`main` 未动），并全新部署到 dev 服务器（见「运行 / 验证」）。
- **评测 Phase 1-2 已落地**：黄金集（sa_eval_* 四表）+ Recall@k / Precision@k / MRR / nDCG + 异步跑批 + LiveRagImporter 线上回流 + 前端 eval 面板与多范式对照（`/api/rag/#/admin/compare`）。
- **2026-09-10 评测通用化 + Langfuse 推送**：eval/framework 三件套（EvalSample 四元组 / EvalScorer / EvalResultSink，@Component 即注册）+ 上下文级比对（context_recall/precision：线上同款 RagContext 的 citations vs 标准召回，comment 带文件名对照）+ answer judge scorer 化 + **评测结果推 Langfuse 完整 dataset run**（sa_eval_item 惰性同步为 Langfuse dataset 条目，runName=eval-run-{runId}，指标 score 挂 traceId+datasetRunId，UI 可跨 run 对比；rag.eval.langfuse.* 配置，无凭据自动 no-op）。评测的答案生成输入改用线上同款 RagContextAssembler（评测即真实）。

**仍 stub / 被禁的零散项**（低成本收掉）：

- `WebSearchChannel` —— 桩，`search()` 返回空，未接搜索源
- `EnhancerNode` —— `ENHANCER_ENABLED=false` 空跑
- `SiblingExpansionPostProcessor` —— 代码完整但 `isEnabled()=false`
- `FixedSize` 分块 —— ChunkerNode 自动改写成 STRUCTURE_AWARE，实际只一种切分
- `IntentTree` / `QueryTermMapping` —— 未建

**下一阶段方向（平台级，待选型）**：

1. **评测深化**：~~检索指标 + 答案侧打分~~ 已落地（含 Langfuse dataset run 推送，见进度节）；剩 must_contain/rubric 维度启用、线上对话自动回流评测集（现仅 LiveRAG 导入）、评测报告定期推送。
2. **调优 + 反馈闭环**：RRF 权重 / 相似度阈值 / topK / 分块粒度做成可实验参数；前端点赞点踩、badcase 标注回流评测集。
3. **Agentic / 多步检索**：查询分解、检索结果自评、不达标再检索（self-RAG / corrective RAG），扩展现有 intent 分发。
4. **权限与多租户**：2026-12-04 已做 RBAC、会话隔离、文档可见范围与授权、检索与缓存按范围过滤（见「鉴权与访问控制」「数据隔离」）。**未做**：多租户、登录失败锁定、刷新令牌、改密码后让旧 token 立即失效、审计日志、评测数据按人隔离、对象存储私有桶与预签名地址（现在私有文档的源文件地址被别人拿到仍可直接访问）。
5. **缓存层**：~~embedding 缓存 + 语义查询缓存~~ **已全部落地**（2026-09-10，见决策 9：五层 Redis 缓存 + Sentinel-lite 频率准入/热度 TTL + 熔断联动动态限流 + pgvector 语义答案缓存）。反馈类失效（点踩回流）明确不做；可演进项：双窗口趋势判定（升降温自适应准入）、断路器恢复 AIMD 渐进放量。
6. **向量增量维护**：upsert/delete，文档更新/删除时同步（当前只增不改）。
7. **知识图谱 / GraphRAG**：结构化关系增强，补纯向量检索的多跳推理短板。
8. **前端管理后台**：pipeline 可视化编排（控制台 / 文档管理 / Prompt 资产 / 评测看板 / Bad Case 归集 / 链路查询 / MCP 调试台 / Agent 对照与轨迹页已落地；2026-12-04 整体迁到 Vben 5 并补了登录、用户与角色管理）。2026-12-04 用户看过页面后要求去掉三处，不要再加回来：控制台页下方的「接口操作台」（13 个后端接口的一键调用面板）、「可观测看板」页面、「缓存面板」页面。后端接口都保留——看板数据接口（`ObserveController`）、缓存管理接口（`CacheStatsController`）和 MCP `oo_*` 工具；权限目录里的菜单权限点 `observe:dashboard`、`observe:cache` 也还在，它们下面的按钮权限（`observe:dashboard:view`、`observe:cache:manage`）管着这些接口。
