import type { RouteRecordRaw } from 'vue-router';

import { BookOpenText } from '@vben/icons';

const routes: RouteRecordRaw[] = [
  {
    name: 'KnowledgeGroup',
    path: '/admin/knowledge',
    meta: {
      authority: ['knowledge:document'],
      icon: BookOpenText,
      order: 2,
      title: '知识库',
    },
    children: [
      {
        name: 'AdminDocs',
        path: '/admin/docs',
        component: () => import('#/views/rag/docs/index.vue'),
        meta: {
          authority: ['knowledge:document'],
          icon: BookOpenText,
          title: '文档管理',
        },
      },
    ],
  },
];

export default routes;
