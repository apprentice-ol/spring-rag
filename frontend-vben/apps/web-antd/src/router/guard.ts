import type { Router } from 'vue-router';

import { LOGIN_PATH } from '@vben/constants';
import { preferences } from '@vben/preferences';
import { useAccessStore, useUserStore } from '@vben/stores';
import { startProgress, stopProgress } from '@vben/utils';

import { getAccessCodesApi } from '#/api';
import { accessRoutes, authRouteNames } from '#/router/routes';
import { useAuthStore } from '#/store';

import { generateAccess } from './access';
import { resolveFirstAdminPath, resolveHomePath } from './home';

/**
 * 通用守卫配置
 */
function setupCommonGuard(router: Router) {
  const loadedPaths = new Set<string>();

  router.beforeEach((to) => {
    to.meta.loaded = loadedPaths.has(to.path);

    if (!to.meta.loaded && preferences.transition.progress) {
      startProgress();
    }
    return true;
  });

  router.afterEach((to) => {
    loadedPaths.add(to.path);

    if (preferences.transition.progress) {
      stopProgress();
    }
  });
}

/**
 * 权限访问守卫配置
 */
function setupAccessGuard(router: Router) {
  router.beforeEach(async (to, from) => {
    const accessStore = useAccessStore();
    const userStore = useUserStore();
    const authStore = useAuthStore();

    const routeName = String(to.name || '');

    // 首次进入先探测后端认证开关（免登模式 authEnabled=false 跳过登录页与 token 校验）
    const authEnabled = await authStore.ensureAuthMode();

    // 登录相关匿名路由处理：免登模式或已持有 token 时访问登录页直接跳首页
    if (authRouteNames.includes(routeName)) {
      if (to.path === LOGIN_PATH && (!authEnabled || accessStore.accessToken)) {
        const rawRedirect = to.query?.redirect;
        if (typeof rawRedirect === 'string' && rawRedirect.length > 0) {
          return decodeURIComponent(rawRedirect);
        }
        if (accessStore.isAccessChecked) {
          return resolveHomePath(accessStore.accessCodes);
        }
        return '/';
      }
      return true;
    }

    // 未登录检查（仅在 authEnabled=true 时强制校验 accessToken）
    if (authEnabled && !accessStore.accessToken) {
      if (to.meta.ignoreAccess) {
        return true;
      }

      if (to.fullPath !== LOGIN_PATH) {
        const query: Record<string, string> = {};
        if (to.fullPath !== '/' && to.fullPath !== preferences.app.defaultHomePath) {
          query.redirect = encodeURIComponent(to.fullPath);
        }
        return {
          path: LOGIN_PATH,
          query,
          replace: true,
        };
      }
      return to;
    }

    // 动态路由已生成：处理 Root 空壳或 /admin 入口跳转
    if (accessStore.isAccessChecked) {
      if (to.name === 'Root') {
        return {
          path: resolveHomePath(accessStore.accessCodes),
          replace: true,
        };
      }
      if (to.path === '/admin') {
        return {
          path: resolveFirstAdminPath(accessStore.accessCodes),
          replace: true,
        };
      }
      return true;
    }

    // 首次进入或刷新页面：拉取用户信息与权限码并生成可访问路由表
    let accessCodes = accessStore.accessCodes;
    try {
      if (!userStore.userInfo) {
        const [userInfo, codes] = await Promise.all([
          authStore.fetchUserInfo(),
          getAccessCodesApi(),
        ]);
        accessCodes = codes;
        accessStore.setAccessCodes(codes);
        userInfo.homePath = resolveHomePath(codes);
        userStore.setUserInfo(userInfo);
      }
    } catch {
      if (authEnabled && !accessStore.accessToken) {
        return { path: LOGIN_PATH, replace: true };
      }
      return false;
    }

    const { accessibleMenus, accessibleRoutes } = await generateAccess({
      // 前端静态路由模式下 meta.authority 填写页面级权限码，传入权限码数组做匹配
      roles: accessCodes,
      router,
      routes: accessRoutes,
    });

    accessStore.setAccessMenus(accessibleMenus);
    accessStore.setAccessRoutes(accessibleRoutes);
    accessStore.setIsAccessChecked(true);

    const homePath = resolveHomePath(accessCodes);
    const rawFromRedirect = from.query.redirect;
    let redirectPath = to.fullPath;
    if (typeof rawFromRedirect === 'string' && rawFromRedirect.length > 0) {
      redirectPath = decodeURIComponent(rawFromRedirect);
    } else if (to.path === '/' || to.name === 'Root') {
      redirectPath = homePath;
    } else if (to.path === '/admin') {
      redirectPath = resolveFirstAdminPath(accessCodes);
    }

    if (redirectPath === '/' && !accessCodes.includes('chat:chat')) {
      redirectPath = homePath;
    }

    return {
      ...router.resolve(redirectPath),
      replace: true,
    };
  });
}

/**
 * 项目守卫配置
 */
function createRouterGuard(router: Router) {
  setupCommonGuard(router);
  setupAccessGuard(router);
}

export { createRouterGuard };
