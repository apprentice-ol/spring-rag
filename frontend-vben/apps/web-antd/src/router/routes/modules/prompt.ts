import type { RouteRecordRaw } from 'vue-router';

import { TextQuote } from '@vben/icons';

const routes: RouteRecordRaw[] = [
  {
    name: 'PromptGroup',
    path: '/admin/prompt-assets',
    meta: {
      authority: ['prompt:template'],
      icon: TextQuote,
      order: 3,
      title: 'Prompt 资产',
    },
    children: [
      {
        name: 'AdminPrompt',
        path: '/admin/prompt',
        component: () => import('#/views/rag/prompt/index.vue'),
        meta: {
          authority: ['prompt:template'],
          icon: TextQuote,
          title: 'Prompt 管理',
        },
      },
    ],
  },
];

export default routes;
