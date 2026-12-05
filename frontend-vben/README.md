# 前端（Vben 5 轻量版）

RAG 平台的现役前端，取代仓库里旧的手写前端 `frontend/`。

来源是 [Vue Vben Admin](https://github.com/vbenjs/vue-vben-admin) 的 `v5.7.0` tag，按官方的精简方式处理：

- 只保留 `apps/web-antd`（Ant Design Vue 版）和它依赖的 `packages/`、`internal/`、`scripts/`；
- 删除其余 app（`web-ele` / `web-naive` / `web-tdesign` / `web-antdv-next`）、`apps/backend-mock`、`playground`、`docs`，以及应用内的演示页；
- `VITE_NITRO_MOCK=false`，所有数据来自后端。

模板自带的工程化配置（ESLint / Stylelint / cspell / changeset / `.github` 等）原样保留，没有逐个清理。根 `package.json` 里模板的 `prepare` 钩子（`lefthook install`）已删除：这个目录不是独立仓库，lefthook 会把钩子装进外层仓库的 `.git/hooks`。

## 环境

- Node `^22.18.0 || ^24.0.0`，pnpm `>= 10`（`packageManager` 指定 `pnpm@10.33.4`）
- `.npmrc` 使用 npmmirror 源

## 常用命令（都在本目录执行）

```bash
pnpm install                              # 首次
pnpm dev                                  # 开发服务器 http://localhost:5666，/api 代理到 9081
pnpm -F @vben/web-antd run typecheck      # 类型检查
pnpm build                                # 生产构建，产物在 apps/web-antd/dist/
```

## 目录

```
apps/web-antd/
├── .env / .env.development / .env.production   应用标题、接口地址（/api/rag）、hash 路由
└── src/
    ├── api/request.ts          请求客户端：后端直接返回数据；自动带 Bearer token；401 / 403 处理
    ├── api/core/               登录、用户信息、权限码、修改密码、用户与角色管理
    ├── api/rag/                业务接口（对话、文档、可见范围、评测、Prompt、Agent、可观测…）
    ├── router/guard.ts         守卫：探测鉴权开关 → 登录态 → 权限码 → 生成可访问路由
    ├── router/routes/modules/  路由（meta.authority 填菜单级权限码）
    ├── store/auth.ts           鉴权开关与登录态
    ├── views/rag/              业务页面，按域分目录
    ├── views/system/           用户管理、角色管理
    ├── views/_core/            登录、403 / 404、个人中心
    ├── components/rag/         跨页共用的小组件
    └── styles/legacy-tokens.css  旧页面用到的 CSS 变量与骨架样式
```

## 权限与路由

- **前端静态路由**：路由写在前端，`meta.authority` 是菜单级权限码；守卫拿到 `GET /auth/codes` 后过滤。
- **按钮级权限**：页面里的写操作按钮用 `useAccess().hasAccessByCodes([...])` 显隐，权限码与后端接口的 `@PreAuthorize` 对应。权限码全集在后端 `platform-bootstrap/src/main/resources/sql/init.sql` 的 `sys_permission` 种子里。
- **免登模式**：后端 `rag.auth.enabled=false` 时，守卫不要求 token，直接以 `local-admin` 身份进入，并隐藏「退出登录」和「修改密码」入口（用户下拉、对话台顶栏、个人中心的标签）；免登时对话台顶栏的用户按钮改为进入「个人中心」。
- hash 路由（`#/...`），生产 `VITE_BASE=/api/rag/`。

## 约定

- 不写三元运算符，用 `if / else` 或计算属性。
- 不在模块顶层发请求；请求放在组件挂载或事件回调里。
- 不新增 `any`；接口类型写在 `api/` 下。
- 对话台记住的当前会话（`localStorage` 的 `rag_active_conv`）在 `useChatState.initChatState` 里恢复前先核对会话列表，只恢复列表里确实存在的会话；没发过消息的新对话不写入。否则换了账号或会话被删后，一进页面就会弹「会话不存在」。
- 模板文案不要直接改 `packages/` 里的语言包：登录页的标题、说明在 `src/locales/langs/{zh-CN,en-US}/authentication.json` 里覆盖同名键；页脚的 Vben 版权用 `src/preferences.ts` 的 `copyright.enable=false` 关掉。
- 子页面注册成真正的路由（如运行详情 `/admin/eval/runs/:id` → `views/rag/eval/run.vue`），页面之间用 `router.push` 跳转，不要自己拼 `location.hash`：没有对应路由的地址会被 `/:path(.*)*` 接住进 404。不进菜单、不单开页签的子页面用 `meta.hideInMenu` + `meta.hideInTab` + `meta.activePath`（指回所属页面，菜单继续高亮它）。同一个页面带不同查询参数（`?dataset=`、`?tab=`）时加 `meta.fullPathKey: false`，否则每种子地址各开一个页签。

## 相对上游的改动（`packages/`）

只动了 `packages/@core/preferences` 两处，升级上游时要带上：

- `src/config.ts`：默认主题 `theme.mode` 从 `dark` 改为 `light`。
- `src/preferences.ts`：`initPreferences` 的合并顺序改为「项目配置 > 用户缓存 > 默认值」。上游 v5.7.0 写的是 `merge({}, this.initialPreferences, cachedPreferences)`，而 `initialPreferences` 已经带着全部默认值，缓存永远不生效——界面上改的主题、侧栏折叠状态一刷新就丢。用户的另外两个 Vben 项目（`33_finance-system`、`36_novel-ai-java`）和官方模板 `30_vue-vben-admin` 是同样的上游写法，没有跟着改。

`.env` 的 `VITE_APP_NAMESPACE` 是 `customer-platform.rag-vben`（原来是 `customer-platform.rag`）。偏好设置和登录态都按它分桶，换名字是为了让浏览器丢掉之前按深色默认值自动存下的偏好；以后要让所有人恢复默认界面偏好或重新登录，改这一个值。

## 构建与部署

产物会打进后端 jar。完整流程（前端构建 → 同步到 `platform-bootstrap/src/main/resources/static/` → `mvn package`）由仓库根的 `scripts/build-local.sh` 一条命令完成。新增了顶层产物目录时，要同步更新后端 `platform-auth` 的 `SecurityConfig` 里的静态资源放行清单，否则页面会白屏。

`.env` 里的 `VITE_APP_STORE_SECURE_KEY` 是模板占位值，对外部署前换掉。
