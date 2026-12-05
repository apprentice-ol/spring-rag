import { requestClient } from '#/api/request';

export namespace SystemApi {
  /** 用户关联的角色摘要 */
  export interface UserRoleBrief {
    code: string;
    id: number;
    name: string;
  }

  /** 用户列表项 */
  export interface UserView {
    createdAt: null | string;
    email: null | string;
    id: number;
    lastLoginAt: null | string;
    phone: null | string;
    realName: string;
    roles: UserRoleBrief[];
    status: number;
    username: string;
  }

  /** 用户分页返回 */
  export interface UserPageResult {
    page: number;
    records: UserView[];
    size: number;
    total: number;
  }

  /** 查询用户参数 */
  export interface UserListParams {
    keyword?: string;
    page?: number;
    size?: number;
  }

  /** 新建用户参数 */
  export interface CreateUserParams {
    password: string;
    realName: string;
    roleIds: number[];
    username: string;
  }

  /** 更新用户参数 */
  export interface UpdateUserParams {
    realName: string;
    status: number;
  }

  /** 角色视图 */
  export interface RoleView {
    builtin: boolean | number;
    code: string;
    id: number;
    name: string;
    permissionIds: number[];
    status: number;
    userCount: number;
  }

  /** 新建角色参数 */
  export interface CreateRoleParams {
    code: string;
    name: string;
  }

  /** 更新角色参数 */
  export interface UpdateRoleParams {
    name: string;
    status: number;
  }

  /** 权限点树节点 */
  export interface PermissionNode {
    children: PermissionNode[];
    code: string;
    id: number;
    name: string;
    parentId: number;
    sort: number;
    status: number;
    type: 'BUTTON' | 'DIR' | 'MENU';
  }

  /** 通用操作结果 */
  export interface OkResult {
    ok: boolean;
  }
}

/** 分页查询用户 */
export async function getUserListApi(params: SystemApi.UserListParams) {
  return requestClient.get<SystemApi.UserPageResult>('/system/users', {
    params,
  });
}

/** 新建用户 */
export async function createUserApi(data: SystemApi.CreateUserParams) {
  return requestClient.post<SystemApi.UserView>('/system/users', data);
}

/** 更新用户 */
export async function updateUserApi(
  id: number,
  data: SystemApi.UpdateUserParams,
) {
  return requestClient.put<SystemApi.UserView>(`/system/users/${id}`, data);
}

/** 分配用户角色 */
export async function assignUserRolesApi(id: number, roleIds: number[]) {
  return requestClient.put<SystemApi.OkResult>(`/system/users/${id}/roles`, {
    roleIds,
  });
}

/** 重置用户密码 */
export async function resetUserPasswordApi(id: number, password: string) {
  return requestClient.put<SystemApi.OkResult>(`/system/users/${id}/password`, {
    password,
  });
}

/** 停用用户 */
export async function disableUserApi(id: number) {
  return requestClient.delete<SystemApi.OkResult>(`/system/users/${id}`);
}

/** 查询全部角色 */
export async function getRoleListApi() {
  return requestClient.get<SystemApi.RoleView[]>('/system/roles');
}

/** 新建角色 */
export async function createRoleApi(data: SystemApi.CreateRoleParams) {
  return requestClient.post<{ id: number }>('/system/roles', data);
}

/** 更新角色 */
export async function updateRoleApi(
  id: number,
  data: SystemApi.UpdateRoleParams,
) {
  return requestClient.put<SystemApi.OkResult>(`/system/roles/${id}`, data);
}

/** 停用角色 */
export async function disableRoleApi(id: number) {
  return requestClient.delete<SystemApi.OkResult>(`/system/roles/${id}`);
}

/** 分配角色权限点 */
export async function assignRolePermissionsApi(
  id: number,
  permissionIds: number[],
) {
  return requestClient.put<SystemApi.OkResult>(
    `/system/roles/${id}/permissions`,
    { permissionIds },
  );
}

/** 查询权限点树 */
export async function getPermissionTreeApi() {
  return requestClient.get<SystemApi.PermissionNode[]>('/system/permissions');
}
