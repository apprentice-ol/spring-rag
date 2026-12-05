import type { RouteRecordRaw } from 'vue-router';

import {
  InspectionPanel,
  LayoutGrid,
  Search,
  SquareCode,
} from '@vben/icons';

const routes: RouteRecordRaw[] = [
  {
    name: 'ObserveGroup',
    path: '/admin/observability',
    meta: {
      authority: [
        'observe:console',
        'observe:trace',
        'observe:mcp',
      ],
      icon: InspectionPanel,
      order: 1,
      title: '可观测',
    },
    children: [
      {
        name: 'AdminConsole',
        path: '/admin/console',
        component: () => import('#/views/rag/console/index.vue'),
        meta: {
          authority: ['observe:console'],
          icon: LayoutGrid,
          title: '控制台',
        },
      },
      {
        name: 'AdminTrace',
        path: '/admin/trace',
        component: () => import('#/views/rag/trace/index.vue'),
        meta: {
          authority: ['observe:trace'],
          icon: Search,
          title: '链路查询',
        },
      },
      {
        name: 'AdminMcp',
        path: '/admin/mcp',
        component: () => import('#/views/rag/mcp/index.vue'),
        meta: {
          authority: ['observe:mcp'],
          icon: SquareCode,
          title: 'MCP 调试台',
        },
      },
    ],
  },
];

export default routes;
