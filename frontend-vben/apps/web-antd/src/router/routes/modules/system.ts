import type { RouteRecordRaw } from 'vue-router';

import { LockKeyhole, Settings, UserRoundPen } from '@vben/icons';

const routes: RouteRecordRaw[] = [
  {
    name: 'SystemGroup',
    path: '/admin/system',
    meta: {
      authority: ['system:user', 'system:role'],
      icon: Settings,
      order: 6,
      title: '系统管理',
    },
    children: [
      {
        name: 'SystemUser',
        path: '/admin/system/user',
        component: () => import('#/views/system/user/index.vue'),
        meta: {
          authority: ['system:user'],
          icon: UserRoundPen,
          title: '用户管理',
        },
      },
      {
        name: 'SystemRole',
        path: '/admin/system/role',
        component: () => import('#/views/system/role/index.vue'),
        meta: {
          authority: ['system:role'],
          icon: LockKeyhole,
          title: '角色管理',
        },
      },
    ],
  },
];

export default routes;
