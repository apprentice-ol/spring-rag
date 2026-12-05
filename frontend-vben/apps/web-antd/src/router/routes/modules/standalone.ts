import type { RouteRecordRaw } from 'vue-router';

import { Eye, MessageSquareCode } from '@vben/icons';

const routes: RouteRecordRaw[] = [
  {
    name: 'Chat',
    path: '/',
    component: () => import('#/views/rag/chat/index.vue'),
    meta: {
      authority: ['chat:chat'],
      hideInBreadcrumb: true,
      hideInMenu: true,
      hideInTab: true,
      icon: MessageSquareCode,
      noBasicLayout: true,
      title: '对话工作台',
    },
  },
  {
    name: 'DocumentPreview',
    path: '/preview/:docId(.*)',
    component: () => import('#/views/rag/preview/PreviewView.vue'),
    meta: {
      authority: ['knowledge:document:read'],
      hideInBreadcrumb: true,
      hideInMenu: true,
      hideInTab: true,
      icon: Eye,
      noBasicLayout: true,
      title: '文档预览',
    },
  },
];

export default routes;
