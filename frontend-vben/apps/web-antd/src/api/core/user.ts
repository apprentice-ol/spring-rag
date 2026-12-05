import { requestClient } from '#/api/request';

export namespace UserApi {
  /** 当前用户信息 */
  export interface UserInfoResult {
    homePath: string;
    id: number;
    permissions: string[];
    realName: string;
    roles: string[];
    username: string;
  }
}

/**
 * 获取当前用户信息
 */
export async function getUserInfoApi() {
  return requestClient.get<UserApi.UserInfoResult>('/user/info');
}
