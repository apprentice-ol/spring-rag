import { http } from './client'

export interface BootstrapInfo {
  authEnabled: boolean
  appName: string
  enabledModules: string[]
  mcpEndpoint: string
  mcpToolsCount: number
}

export interface AuthUser {
  userId: string
  username: string
  displayName: string
  roles: string[]
  /** 权限码（/auth/me 与登录响应都会返回） */
  permissions: string[]
}

export interface LoginResponse {
  token: string
  expiresAt: string
  user: AuthUser
}

export interface MeResponse extends AuthUser {
  authEnabled: boolean
}

export async function fetchBootstrap(): Promise<BootstrapInfo> {
  const { data } = await http.get<BootstrapInfo>('/system/bootstrap')
  return data
}

export async function login(username: string, password: string): Promise<LoginResponse> {
  const { data } = await http.post<LoginResponse>('/auth/login', { username, password })
  return data
}

export async function fetchMe(): Promise<MeResponse> {
  const { data } = await http.get<MeResponse>('/auth/me')
  return data
}

export async function logout(): Promise<{ ok: boolean }> {
  const { data } = await http.post<{ ok: boolean }>('/auth/logout')
  return data
}

export async function changePassword(oldPassword: string, newPassword: string): Promise<{ ok: boolean }> {
  const { data } = await http.post<{ ok: boolean }>('/auth/password', { oldPassword, newPassword })
  return data
}
