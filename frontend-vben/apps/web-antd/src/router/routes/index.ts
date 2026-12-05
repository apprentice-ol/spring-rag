import type { RouteRecordRaw } from 'vue-router';

import { mergeRouteModules, traverseTreeValues } from '@vben/utils';

import { authRouteNames, coreRoutes, fallbackNotFoundRoute } from './core';

const dynamicRouteFiles = import.meta.glob('./modules/**/*.ts', {
  eager: true,
});

/** 动态路由 */
const dynamicRoutes: RouteRecordRaw[] = mergeRouteModules(dynamicRouteFiles);

const staticRoutes: RouteRecordRaw[] = [];
const externalRoutes: RouteRecordRaw[] = [];

/** 初始路由列表 */
const routes: RouteRecordRaw[] = [
  ...coreRoutes,
  ...externalRoutes,
  fallbackNotFoundRoute,
];

/** 基本路由名称列表 */
const coreRouteNames = traverseTreeValues(coreRoutes, (route) => route.name);

/** 需要权限过滤的路由列表 */
const accessRoutes = [...dynamicRoutes, ...staticRoutes];

export { accessRoutes, authRouteNames, coreRouteNames, routes };
