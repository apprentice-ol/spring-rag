import { http } from './client'

/**
 * 系统管理 API：用户管理（system:user:manage）与角色管理（system:role:manage）。
 * 错误信息在 error.response.data.message，403 表示没有对应权限。
 */

export interface UserRoleRef {
  id: number
  code: string
  name: string
}

export interface UserView {
  id: number
  username: string
  displayName: string
  enabled: boolean
  roles: UserRoleRef[]
  createdAt: string
}

export interface RoleView {
  id: number
  code: string
  name: string
  description: string
  builtIn: boolean
  permissions: string[]
  userCount: number
}

export interface PermissionView {
  code: string
  group: string
  description: string
}

export interface UserPage {
  total: number
  page: number
  size: number
  records: UserView[]
}

export interface CreateUserBody {
  username: string
  displayName: string
  password: string
  roleCodes: string[]
}

export interface UpdateUserBody {
  displayName: string
  roleCodes: string[]
}

export interface CreateRoleBody {
  code: string
  name: string
  description: string
  permissions: string[]
}

export interface UpdateRoleBody {
  name: string
  description: string
  permissions: string[]
}

export async function pageUsers(params: { page: number; size: number; keyword?: string }): Promise<UserPage> {
  const { data } = await http.get<UserPage>('/system/users', { params })
  return data
}

export async function createUser(body: CreateUserBody): Promise<UserView> {
  const { data } = await http.post<UserView>('/system/users', body)
  return data
}

export async function updateUser(id: number, body: UpdateUserBody): Promise<UserView> {
  const { data } = await http.put<UserView>(`/system/users/${id}`, body)
  return data
}

export async function resetUserPassword(id: number, newPassword: string): Promise<{ ok: boolean }> {
  const { data } = await http.post<{ ok: boolean }>(`/system/users/${id}/password`, { newPassword })
  return data
}

export async function setUserEnabled(id: number, enabled: boolean): Promise<UserView> {
  const { data } = await http.put<UserView>(`/system/users/${id}/enabled`, { enabled })
  return data
}

export async function listRoles(): Promise<RoleView[]> {
  const { data } = await http.get<RoleView[]>('/system/roles')
  return data
}

export async function createRole(body: CreateRoleBody): Promise<RoleView> {
  const { data } = await http.post<RoleView>('/system/roles', body)
  return data
}

export async function updateRole(id: number, body: UpdateRoleBody): Promise<RoleView> {
  const { data } = await http.put<RoleView>(`/system/roles/${id}`, body)
  return data
}

export async function deleteRole(id: number): Promise<{ ok: boolean }> {
  const { data } = await http.delete<{ ok: boolean }>(`/system/roles/${id}`)
  return data
}

export async function listPermissions(): Promise<PermissionView[]> {
  const { data } = await http.get<PermissionView[]>('/system/permissions')
  return data
}
