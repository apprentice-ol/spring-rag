import { createRouter, createWebHashHistory, type RouteRecordRaw } from 'vue-router'
import type { Component } from 'vue'
import { message } from 'ant-design-vue'
import { useAuthStore } from '../stores/auth'
import { ensureObserveLinks } from '../api/eval'
import { ADMIN_ROUTES, type AdminRouteKey } from './adminRoutes'

import LoginView from '../views/LoginView.vue'
import PreviewView from '../views/PreviewView.vue'
import ObserveDashboard from '../views/ObserveDashboard.vue'
import McpPlayground from '../views/McpPlayground.vue'
import SystemUsersView from '../views/SystemUsersView.vue'
import SystemRolesView from '../views/SystemRolesView.vue'
import ChatLayout from '../layouts/ChatLayout.vue'
import AdminLayout from '../layouts/AdminLayout.vue'

import ConsoleDashboard from '../components/ConsoleDashboard.vue'
import DocumentManage from '../components/DocumentManage.vue'
import CacheDashboard from '../components/CacheDashboard.vue'
import PromptManage from '../components/PromptManage.vue'
import AgentRegistryPanel from '../components/AgentRegistryPanel.vue'
import EvalDashboard from '../components/EvalDashboard.vue'
import BadcasePanel from '../components/BadcasePanel.vue'
import TraceView from '../components/TraceView.vue'
import ComparePanel from '../components/ComparePanel.vue'
import AgentTracePanel from '../components/AgentTracePanel.vue'

declare module 'vue-router' {
  interface RouteMeta {
    public?: boolean
    requireAdmin?: boolean
    requireModule?: string
    /** 进入该路由需要的权限码（管理页子路由逐层检查） */
    permission?: string
  }
}

// 管理页子路由的页面组件：key 与 adminRoutes.ts 的 ADMIN_ROUTES 一一对应（缺 key 会编译报错）
const ADMIN_COMPONENTS: Record<AdminRouteKey, Component> = {
  console: ConsoleDashboard,
  docs: DocumentManage,
  cache: CacheDashboard,
  prompt: PromptManage,
  agents: AgentRegistryPanel,
  eval: EvalDashboard,
  badcase: BadcasePanel,
  observe: ObserveDashboard,
  mcp: McpPlayground,
  trace: TraceView,
  compare: ComparePanel,
  'agent-traces': AgentTracePanel,
  'system/users': SystemUsersView,
  'system/roles': SystemRolesView,
}

const adminChildren: RouteRecordRaw[] = ADMIN_ROUTES.map((def) => ({
  path: def.path ?? def.key,
  name: `admin-${def.key.replace('/', '-')}`,
  component: ADMIN_COMPONENTS[def.key],
  meta: { permission: def.permission, requireModule: def.module },
}))

const routes: RouteRecordRaw[] = [
  {
    path: '/login',
    name: 'login',
    component: LoginView,
    meta: { public: true },
  },
  {
    path: '/',
    name: 'chat',
    component: ChatLayout,
    meta: { requireModule: 'business' },
  },
  {
    path: '/preview/:docId(.*)',
    name: 'preview',
    component: PreviewView,
  },
  {
    path: '/admin',
    component: AdminLayout,
    redirect: '/admin/console',
    children: adminChildren,
  },
  {
    path: '/:pathMatch(.*)*',
    redirect: '/',
  },
]

export const router = createRouter({
  history: createWebHashHistory(),
  routes,
})

/** 按路由表顺序找第一个「模块与权限都满足」的管理页；一个都没有时返回 null */
function firstAccessibleAdminPath(authStore: ReturnType<typeof useAuthStore>): string | null {
  for (const def of ADMIN_ROUTES) {
    if (def.module && !authStore.hasModule(def.module)) {
      continue
    }
    if (!authStore.hasPermission(def.permission)) {
      continue
    }
    return `/admin/${def.key}`
  }
  return null
}

router.beforeEach(async (to) => {
  const authStore = useAuthStore()
  if (!authStore.initialized) {
    await authStore.bootstrap()
  }

  if (to.path === '/login') {
    if (!authStore.authEnabled || authStore.isAuthenticated) {
      if (authStore.hasModule('business')) {
        return { path: '/' }
      }
      return { path: '/admin/console' }
    }
    return true
  }

  if (authStore.authEnabled && !authStore.isAuthenticated) {
    return {
      path: '/login',
      query: { redirect: to.fullPath },
    }
  }

  // 管理页访问控制：先查模块（不满足静默跳走），再逐层查权限码（不满足提示后跳走）。
  // 落地页按路由表顺序取第一个可访问的管理页；一个都没有时回对话页或登录页。
  for (const record of to.matched) {
    const requiredModule = record.meta.requireModule
    if (typeof requiredModule === 'string' && !authStore.hasModule(requiredModule)) {
      const fallback = firstAccessibleAdminPath(authStore)
      if (fallback && fallback !== to.path) {
        return { path: fallback }
      }
      if (fallback) {
        return true
      }
      if (authStore.hasModule('business')) {
        return { path: '/' }
      }
      return { path: '/login' }
    }
  }

  for (const record of to.matched) {
    const requiredPermission = record.meta.permission
    if (typeof requiredPermission === 'string' && !authStore.hasPermission(requiredPermission)) {
      message.warning('当前账号没有访问该页面的权限')
      const fallback = firstAccessibleAdminPath(authStore)
      if (fallback) {
        return { path: fallback }
      }
      if (authStore.hasModule('business')) {
        return { path: '/' }
      }
      return { path: '/login' }
    }
  }

  return true
})

// OO trace 深链模板预取：ensureObserveLinks 幂等，整个会话只会真正请求一次。
// 鉴权开启且未登录时不请求（避免 401）；登录后的首次导航完成时补上预取。
router.afterEach(() => {
  const authStore = useAuthStore()
  if (authStore.isAuthenticated) {
    void ensureObserveLinks()
  }
})

export default router
