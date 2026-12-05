import { computed, ref } from 'vue'
import { defineStore } from 'pinia'
import axios from 'axios'
import {
  fetchBootstrap,
  fetchMe,
  login as apiLogin,
  logout as apiLogout,
  type AuthUser,
  type LoginResponse,
} from '../api/auth'
import { clearAuthToken, getAuthToken, setAuthToken } from '../api/client'
import { ADMIN_ROUTES } from '../router/adminRoutes'

const DEFAULT_MODULES = [
  'ingestion',
  'knowledge',
  'prompt',
  'eval',
  'observability',
  'mcp',
  'business',
]

export const useAuthStore = defineStore('auth', () => {
  const initialized = ref(false)
  const authEnabled = ref(false)
  const appName = ref('RAG Workbench')
  const enabledModules = ref<string[]>([...DEFAULT_MODULES])
  const mcpEndpoint = ref('')
  const mcpToolsCount = ref(0)
  const token = ref(getAuthToken())
  const user = ref<AuthUser | null>(null)
  const backendOnline = ref<boolean | null>(null)

  let pendingBootstrap: Promise<void> | null = null

  const isAuthenticated = computed(() => {
    if (!authEnabled.value) {
      return true
    }
    return Boolean(token.value) && user.value !== null
  })

  async function runBootstrap(): Promise<void> {
    try {
      const info = await fetchBootstrap()
      backendOnline.value = true
      authEnabled.value = Boolean(info.authEnabled)
      if (info.appName) {
        appName.value = info.appName
      } else {
        appName.value = 'RAG Workbench'
      }
      if (Array.isArray(info.enabledModules)) {
        enabledModules.value = [...info.enabledModules]
      } else {
        enabledModules.value = [...DEFAULT_MODULES]
      }
      mcpEndpoint.value = info.mcpEndpoint || ''
      if (typeof info.mcpToolsCount === 'number') {
        mcpToolsCount.value = info.mcpToolsCount
      } else {
        mcpToolsCount.value = 0
      }
    } catch (error: unknown) {
      // 旧后端尚未实现 /system/bootstrap 时返回 404，降级为免登全模块模式
      if (axios.isAxiosError(error) && error.response?.status === 404) {
        backendOnline.value = true
      } else {
        try {
          const resp = await fetch('/api/rag/ping/health')
          backendOnline.value = resp.ok
        } catch {
          backendOnline.value = false
        }
      }
      authEnabled.value = false
      appName.value = 'RAG Workbench'
      enabledModules.value = [...DEFAULT_MODULES]
      mcpEndpoint.value = ''
      mcpToolsCount.value = 0
    }

    token.value = getAuthToken()
    if (authEnabled.value && token.value) {
      try {
        const me = await fetchMe()
        let userRoles: string[] = []
        if (Array.isArray(me.roles)) {
          userRoles = [...me.roles]
        }
        let userPermissions: string[] = []
        if (Array.isArray(me.permissions)) {
          userPermissions = [...me.permissions]
        }
        user.value = {
          userId: me.userId,
          username: me.username,
          displayName: me.displayName,
          roles: userRoles,
          permissions: userPermissions,
        }
      } catch {
        clearAuthToken()
        token.value = ''
        user.value = null
      }
    } else if (!authEnabled.value) {
      user.value = null
    }

    initialized.value = true
  }

  async function bootstrap(force = false): Promise<void> {
    if (initialized.value && !force) {
      return
    }
    if (pendingBootstrap && !force) {
      return pendingBootstrap
    }
    pendingBootstrap = runBootstrap().finally(() => {
      pendingBootstrap = null
    })
    return pendingBootstrap
  }

  async function login(username: string, password: string): Promise<LoginResponse> {
    const res = await apiLogin(username, password)
    setAuthToken(res.token)
    token.value = res.token
    user.value = res.user
    return res
  }

  async function logout(): Promise<void> {
    try {
      if (token.value) {
        await apiLogout()
      }
    } catch {
      // 退出接口失败也必须清理本地登录态
    } finally {
      clearAuthToken()
      token.value = ''
      user.value = null
    }
  }

  function handleSessionExpired(): void {
    clearAuthToken()
    token.value = ''
    user.value = null
  }

  function hasModule(mod: string): boolean {
    return enabledModules.value.includes(mod)
  }

  function hasPermission(code: string): boolean {
    if (!authEnabled.value) {
      return true
    }
    if (!user.value || !Array.isArray(user.value.permissions)) {
      return false
    }
    return user.value.permissions.includes(code)
  }

  // 管理入口是否可见：管理页任意一个权限码命中即可（清单与路由表同源于 ADMIN_ROUTES）
  function canAccessAdmin(): boolean {
    if (!authEnabled.value) {
      return true
    }
    return ADMIN_ROUTES.some((def) => hasPermission(def.permission))
  }

  function isAdmin(): boolean {
    if (!authEnabled.value) {
      return true
    }
    if (!user.value || !Array.isArray(user.value.roles)) {
      return false
    }
    return user.value.roles.some((role) => {
      const upper = role.toUpperCase()
      return upper === 'ADMIN' || upper === 'ROLE_ADMIN'
    })
  }

  return {
    initialized,
    authEnabled,
    appName,
    enabledModules,
    mcpEndpoint,
    mcpToolsCount,
    token,
    user,
    backendOnline,
    isAuthenticated,
    bootstrap,
    login,
    logout,
    handleSessionExpired,
    hasModule,
    hasPermission,
    canAccessAdmin,
    isAdmin,
  }
})
