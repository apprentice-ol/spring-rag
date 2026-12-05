import { defineConfig } from '@vben/vite-config';

export default defineConfig(async () => {
  return {
    application: {},
    vite: {
      server: {
        proxy: {
          '/api': {
            changeOrigin: true,
            // 保留 /api 前缀以对齐后端 context-path=/api/rag
            target: 'http://localhost:9081',
            ws: true,
          },
        },
      },
    },
  };
});
