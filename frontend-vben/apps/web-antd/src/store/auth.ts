import type { UserInfo } from '@vben/types';

import type { AuthApi } from '#/api';

import { ref } from 'vue';
import { useRouter } from 'vue-router';

import { LOGIN_PATH } from '@vben/constants';
import { resetAllStores, useAccessStore, useUserStore } from '@vben/stores';
import { resetStaticRoutes } from '@vben/utils';

import { notification } from 'ant-design-vue';
import { defineStore } from 'pinia';

import {
  getAccessCodesApi,
  getSystemBootstrapApi,
  getUserInfoApi,
  loginApi,
  logoutApi,
} from '#/api';
import { $t } from '#/locales';
import { resolveHomePath } from '#/router/home';
import { routes } from '#/router/routes';

export const useAuthStore = defineStore('auth', () => {
  const accessStore = useAccessStore();
  const userStore = useUserStore();
  const router = useRouter();

  const loginLoading = ref(false);
  /** 后端认证开关，默认按 true 保守处理，首次探测由路由守卫触发 */
  const authEnabled = ref(true);
  const authProbed = ref(false);
  /** 登录页默认填写的普通用户账号（后端 RAG_AUTH_LOGIN_PREFILL=true 时探测带回，否则为 null） */
  const loginPrefill = ref<AuthApi.LoginPrefill | null>(null);
  let pendingProbe: null | Promise<boolean> = null;

  /**
   * 探测后端认证模式（仅首次真正请求；失败时默认按 authEnabled=true 保守处理）
   */
  async function ensureAuthMode(): Promise<boolean> {
    if (authProbed.value) {
      return authEnabled.value;
    }
    if (pendingProbe) {
      return pendingProbe;
    }
    pendingProbe = (async () => {
      try {
        const info = await getSystemBootstrapApi();
        authEnabled.value = Boolean(info.authEnabled);
        loginPrefill.value = info.loginPrefill ?? null;
      } catch {
        // 探测失败按开启鉴权保守处理，避免误放行
        authEnabled.value = true;
      } finally {
        authProbed.value = true;
        pendingProbe = null;
      }
      return authEnabled.value;
    })();
    return pendingProbe;
  }

  /**
   * 账号密码登录
   */
  async function authLogin(
    params: AuthApi.LoginParams,
    onSuccess?: () => Promise<void> | void,
  ) {
    let userInfo: null | UserInfo = null;
    try {
      loginLoading.value = true;
      const loginResult = await loginApi({
        password: params.password,
        username: params.username,
      });

      if (loginResult.accessToken) {
        accessStore.setAccessToken(loginResult.accessToken);

        const [fetchedUser, accessCodes] = await Promise.all([
          fetchUserInfo(),
          getAccessCodesApi(),
        ]);

        const homePath = resolveHomePath(accessCodes);
        userInfo = {
          ...fetchedUser,
          homePath,
        };

        userStore.setUserInfo(userInfo);
        accessStore.setAccessCodes(accessCodes);

        if (accessStore.loginExpired) {
          accessStore.setLoginExpired(false);
        } else if (onSuccess) {
          await onSuccess();
        } else {
          await router.push(homePath);
        }

        if (userInfo.realName) {
          notification.success({
            description: `${$t('authentication.loginSuccessDesc')}:${userInfo.realName}`,
            duration: 3,
            message: $t('authentication.loginSuccess'),
          });
        }
      }
    } finally {
      loginLoading.value = false;
    }

    return {
      userInfo,
    };
  }

  /**
   * 退出登录并重置路由与状态
   */
  async function logout(redirect: boolean = true) {
    try {
      await logoutApi();
    } catch {
      // 后端登出失败时不阻塞本地清理
    }
    resetAllStores();
    accessStore.setLoginExpired(false);

    resetStaticRoutes(router, routes);
    const root = router.getRoutes().find((item) => item.name === 'Root');
    if (root && Array.isArray(root.children)) {
      root.children.length = 0;
    }

    const query: Record<string, string> = {};
    if (redirect) {
      query.redirect = encodeURIComponent(router.currentRoute.value.fullPath);
    }
    await router.replace({
      path: LOGIN_PATH,
      query,
    });
  }

  /**
   * 获取当前登录用户信息
   */
  async function fetchUserInfo(): Promise<UserInfo> {
    const raw = await getUserInfoApi();
    const displayName = raw.realName || raw.username;
    const userInfo: UserInfo = {
      avatar: '',
      desc: '',
      homePath: raw.homePath || '',
      realName: displayName,
      roles: raw.roles || [],
      token: accessStore.accessToken || '',
      userId: String(raw.id),
      username: raw.username,
    };
    userStore.setUserInfo(userInfo);
    return userInfo;
  }

  function $reset() {
    loginLoading.value = false;
  }

  return {
    $reset,
    authEnabled,
    authLogin,
    authProbed,
    ensureAuthMode,
    fetchUserInfo,
    loginLoading,
    loginPrefill,
    logout,
  };
});
