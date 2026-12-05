import axios, { AxiosHeaders, type InternalAxiosRequestConfig } from 'axios'

const TOKEN_STORAGE_KEY = 'rag_auth_token'

type UnauthorizedHandler = () => void

let unauthorizedHandler: UnauthorizedHandler | null = null

export function setUnauthorizedHandler(handler: UnauthorizedHandler | null): void {
  unauthorizedHandler = handler
}

export function getAuthToken(): string {
  try {
    const raw = localStorage.getItem(TOKEN_STORAGE_KEY)
    if (!raw) {
      return ''
    }
    return raw
  } catch {
    return ''
  }
}

export function setAuthToken(token: string): void {
  try {
    if (!token) {
      localStorage.removeItem(TOKEN_STORAGE_KEY)
      return
    }
    localStorage.setItem(TOKEN_STORAGE_KEY, token)
  } catch {
    // 隐私模式或 storage 不可用时静默忽略
  }
}

export function clearAuthToken(): void {
  try {
    localStorage.removeItem(TOKEN_STORAGE_KEY)
  } catch {
    // 忽略 storage 异常
  }
}

export function buildAuthHeaders(extra?: Record<string, string>): Record<string, string> {
  const headers: Record<string, string> = {}
  if (extra) {
    for (const [k, v] of Object.entries(extra)) {
      headers[k] = v
    }
  }
  const token = getAuthToken()
  if (token) {
    headers.Authorization = `Bearer ${token}`
  }
  return headers
}

export function triggerUnauthorized(): void {
  clearAuthToken()
  if (unauthorizedHandler) {
    unauthorizedHandler()
  }
}

export const http = axios.create({
  baseURL: '/api/rag',
  timeout: 60000,
})

http.interceptors.request.use((config: InternalAxiosRequestConfig) => {
  const token = getAuthToken()
  if (!token) {
    return config
  }
  if (config.headers instanceof AxiosHeaders) {
    config.headers.set('Authorization', `Bearer ${token}`)
  } else {
    const headers = new AxiosHeaders(config.headers)
    headers.set('Authorization', `Bearer ${token}`)
    config.headers = headers
  }
  return config
})

http.interceptors.response.use(
  (response) => response,
  (error: unknown) => {
    if (axios.isAxiosError(error)) {
      const status = error.response?.status
      const url = String(error.config?.url || '')
      if (status === 401 && !url.includes('/auth/login')) {
        triggerUnauthorized()
      }
    }
    return Promise.reject(error)
  },
)
