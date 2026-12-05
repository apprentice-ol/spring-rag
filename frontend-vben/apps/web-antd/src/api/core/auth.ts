import type { AxiosResponse } from '@vben/request';

import { useAccessStore } from '@vben/stores';

import { baseRequestClient, requestClient } from '#/api/request';

export namespace AuthApi {
  /** 登录请求参数 */
  export interface LoginParams {
    password: string;
    username: string;
  }

  /** 登录响应中的用户信息 */
  export interface LoginUser {
    id: number;
    permissions: string[];
    realName: string;
    roles: string[];
    username: string;
  }

  /** 登录响应 */
  export interface LoginResult {
    accessToken: string;
    expiresIn: number;
    tokenType: string;
    user: LoginUser;
  }

  /** 通用操作结果 */
  export interface OkResult {
    ok: boolean;
  }

  /** 修改密码请求参数 */
  export interface ChangePasswordParams {
    newPassword: string;
    oldPassword: string;
  }

  /** 登录页默认填写的普通用户账号（后端开启登录预填时才有；密码明文只在内网 / 演示环境下发） */
  export interface LoginPrefill {
    password: string;
    username: string;
  }

  /** 系统引导配置（GET /system/bootstrap） */
  export interface SystemBootstrapResult {
    appName?: string;
    authEnabled: boolean;
    enabledModules?: string[];
    loginPrefill?: LoginPrefill;
    mcpEndpoint?: string;
    mcpToolsCount?: number;
  }
}

/**
 * 探测系统引导配置（认证开关与启用模块）
 */
export async function getSystemBootstrapApi(): Promise<AuthApi.SystemBootstrapResult> {
  // baseRequestClient 未挂载解包拦截器，返回完整的 AxiosResponse
  const response =
    await baseRequestClient.get<AxiosResponse<AuthApi.SystemBootstrapResult>>(
      '/system/bootstrap',
    );
  return response.data;
}

/**
 * 账号密码登录
 */
export async function loginApi(data: AuthApi.LoginParams) {
  return requestClient.post<AuthApi.LoginResult>('/auth/login', data);
}

/**
 * 退出登录
 */
export async function logoutApi() {
  const accessStore = useAccessStore();
  const headers: Record<string, string> = {};
  if (accessStore.accessToken) {
    headers.Authorization = `Bearer ${accessStore.accessToken}`;
  }
  return baseRequestClient.post<AuthApi.OkResult>('/auth/logout', undefined, {
    headers,
  });
}

/**
 * 获取当前用户权限码列表
 */
export async function getAccessCodesApi() {
  return requestClient.get<string[]>('/auth/codes');
}

/**
 * 修改当前用户密码
 */
export async function changePasswordApi(data: AuthApi.ChangePasswordParams) {
  return requestClient.post<AuthApi.OkResult>('/auth/password', data);
}
