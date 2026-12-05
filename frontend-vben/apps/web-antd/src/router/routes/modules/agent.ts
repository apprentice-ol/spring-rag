import type { RouteRecordRaw } from 'vue-router';

import { ArrowRightLeft, Grid, List, ListOrdered } from '@vben/icons';

const routes: RouteRecordRaw[] = [
  {
    name: 'AgentGroup',
    path: '/admin/agent',
    meta: {
      authority: ['agent:registry', 'agent:trace', 'agent:compare'],
      icon: Grid,
      order: 5,
      title: 'Agent',
    },
    children: [
      {
        name: 'AdminAgents',
        path: '/admin/agents',
        component: () => import('#/views/rag/agents/index.vue'),
        meta: {
          authority: ['agent:registry'],
          icon: List,
          title: 'Agent 清单',
        },
      },
      {
        name: 'AdminAgentTraces',
        path: '/admin/agent-traces',
        component: () => import('#/views/rag/agent-traces/index.vue'),
        meta: {
          authority: ['agent:trace'],
          icon: ListOrdered,
          title: 'Agent 轨迹',
        },
      },
      {
        name: 'AdminCompare',
        path: '/admin/compare',
        component: () => import('#/views/rag/compare/index.vue'),
        meta: {
          authority: ['agent:compare'],
          icon: ArrowRightLeft,
          title: 'Agent 对照',
        },
      },
    ],
  },
];

export default routes;
