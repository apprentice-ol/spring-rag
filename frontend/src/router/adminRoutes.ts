/**
 * 管理页子路由清单（唯一来源）：
 * 路由表（router/index.ts 的 /admin children）、侧边栏菜单显示条件（AdminLayout.vue）、
 * 管理入口判断（stores/auth.ts 的 canAccessAdmin）三处都引用这一份数据，
 * 保证「守卫要求的权限码」与「菜单可见性」「管理入口可见性」始终一致。
 */

export type AdminRouteKey =
  | 'console'
  | 'docs'
  | 'cache'
  | 'prompt'
  | 'agents'
  | 'eval'
  | 'badcase'
  | 'observe'
  | 'mcp'
  | 'trace'
  | 'compare'
  | 'agent-traces'
  | 'system/users'
  | 'system/roles'

export interface AdminRouteDef {
  /** 菜单 key，同时也是 /admin 下的路由 path */
  key: AdminRouteKey
  /** 路由 path 需要通配子路径时覆盖（eval 的多级路径） */
  path?: string
  /** 进入该页需要的权限码 */
  permission: string
  /** 需要后端启用的模块；不填表示不限模块 */
  module?: string
}

export const ADMIN_ROUTES: AdminRouteDef[] = [
  { key: 'console', permission: 'console:read' },
  { key: 'docs', permission: 'document:manage' },
  { key: 'cache', permission: 'cache:manage' },
  { key: 'prompt', permission: 'prompt:read' },
  { key: 'agents', permission: 'agent:registry:read', module: 'business' },
  { key: 'eval', permission: 'eval:read', path: 'eval/:rest(.*)*' },
  { key: 'badcase', permission: 'eval:read' },
  { key: 'observe', permission: 'observe:read', module: 'observability' },
  { key: 'mcp', permission: 'mcp:admin', module: 'mcp' },
  { key: 'trace', permission: 'observe:links', module: 'observability' },
  { key: 'compare', permission: 'agent:compare:run', module: 'business' },
  { key: 'agent-traces', permission: 'agent:trace:read_all', module: 'business' },
  { key: 'system/users', permission: 'system:user:manage' },
  { key: 'system/roles', permission: 'system:role:manage' },
]
