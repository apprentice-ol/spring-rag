# frontend

客户平台前端（Vue 3 + Vite + TypeScript + Ant Design Vue）。

## OpenAPI 类型生成

后端通过 springdoc 暴露 OpenAPI 文档，前端用 `openapi-typescript` 把它生成为 TypeScript 类型定义，供接口模块和组件引用。

### 生成步骤

1. 先启动本地后端。文档地址默认是 `http://127.0.0.1:9081/api/rag/v3/api-docs`（后端 context-path 为 `/api/rag`），`/v3/api-docs` 公开访问，开启鉴权时也无需登录即可拉取。
2. 在 `frontend/` 目录执行：

   ```bash
   npm run gen:api
   ```

   该命令从运行中的后端拉取 OpenAPI 文档，重新生成 `src/api/schema.d.ts`。后端接口变动后重跑一次即可同步类型。

### 在代码中使用生成的类型

`schema.d.ts` 导出 `paths`（按路径索引的接口定义）和 `components["schemas"]`（请求 / 响应模型），用 `import type` 引入：

```ts
import type { paths, components } from './schema'

// 模型类型：请求体、响应体都能直接取
type LoginBody = components['schemas']['LoginRequest']
type ConsoleOverview = components['schemas']['ConsoleOverview']

// 路径类型：取某个接口某方法的响应体
type HealthResponse =
  paths['/observe/health']['get']['responses'][200]['content']['*/*']

export async function login(body: LoginBody): Promise<void> {
  // 请求 / 响应结构由 schema 约束，字段改名会在编译期报错
}
```

生成文件是自动产物，不要手改；后端接口变更后重新执行 `npm run gen:api` 覆盖即可。该文件保留在工作区并纳入版本管理，保证不同环境构建时类型一致。

### 与现有手写接口模块的关系

`src/api/*.ts` 下现有的手写接口模块（`chat.ts`、`eval.ts` 等）保持原样、继续可用，不要求一次性迁移。新增接口或改动较大的模块可按需逐步改为引用 `schema.d.ts` 的类型，旧的模块在改动时顺势切换即可。
