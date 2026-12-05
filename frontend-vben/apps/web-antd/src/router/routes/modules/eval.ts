import type { RouteRecordRaw } from 'vue-router';

import { CircleAlert, SquareCheckBig } from '@vben/icons';

const routes: RouteRecordRaw[] = [
  {
    name: 'EvalGroup',
    path: '/admin/evaluation',
    meta: {
      authority: ['eval:run', 'eval:badcase'],
      icon: SquareCheckBig,
      order: 4,
      title: '评测',
    },
    children: [
      {
        name: 'AdminEval',
        path: '/admin/eval',
        component: () => import('#/views/rag/eval/index.vue'),
        meta: {
          authority: ['eval:run'],
          // 带 ?dataset= / ?tab= 的地址共用同一个页签和组件实例，不各开一个「评测看板」
          fullPathKey: false,
          icon: SquareCheckBig,
          title: '评测看板',
        },
      },
      {
        name: 'AdminEvalRun',
        // 只接受数字的运行 id：其他地址落到 404，不会带着 NaN 去请求接口
        path: String.raw`/admin/eval/runs/:id(\d+)`,
        component: () => import('#/views/rag/eval/run.vue'),
        meta: {
          // 运行详情：不进菜单、不单开页签，侧边菜单继续高亮「评测看板」
          activePath: '/admin/eval',
          authority: ['eval:run'],
          hideInMenu: true,
          hideInTab: true,
          icon: SquareCheckBig,
          title: '运行详情',
        },
      },
      {
        name: 'AdminBadcase',
        path: '/admin/badcase',
        component: () => import('#/views/rag/badcase/index.vue'),
        meta: {
          authority: ['eval:badcase'],
          icon: CircleAlert,
          title: 'Badcase',
        },
      },
    ],
  },
];

export default routes;
