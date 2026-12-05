import {
  createRouter,
  createWebHashHistory,
  createWebHistory,
} from 'vue-router';

import { resetStaticRoutes } from '@vben/utils';

import { createRouterGuard } from './guard';
import { routes } from './routes';

let routerHistory = createWebHistory(import.meta.env.VITE_BASE);
if (import.meta.env.VITE_ROUTER_HISTORY === 'hash') {
  routerHistory = createWebHashHistory(import.meta.env.VITE_BASE);
}

/**
 * 创建 vue-router 实例
 */
const router = createRouter({
  history: routerHistory,
  routes,
  scrollBehavior: (to, _from, savedPosition) => {
    if (savedPosition) {
      return savedPosition;
    }
    if (to.hash) {
      return { behavior: 'smooth', el: to.hash };
    }
    return { left: 0, top: 0 };
  },
});

function resetRoutes() {
  resetStaticRoutes(router, routes);
  const root = router.getRoutes().find((item) => item.name === 'Root');
  if (root && Array.isArray(root.children)) {
    root.children.length = 0;
  }
}

// 创建路由守卫
createRouterGuard(router);

export { resetRoutes, router };
