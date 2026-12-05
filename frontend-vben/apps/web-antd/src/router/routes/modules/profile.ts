import type { RouteRecordRaw } from 'vue-router';

import { UserRoundPen } from '@vben/icons';

const routes: RouteRecordRaw[] = [
  {
    name: 'Profile',
    path: '/profile',
    component: () => import('#/views/_core/profile/index.vue'),
    meta: {
      hideInMenu: true,
      icon: UserRoundPen,
      title: '个人中心',
    },
  },
];

export default routes;
