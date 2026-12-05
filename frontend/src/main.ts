import { createApp } from 'vue'
import { createPinia } from 'pinia'
import Antd from 'ant-design-vue'
import 'ant-design-vue/dist/reset.css'
import 'github-markdown-css/github-markdown.css'
import 'highlight.js/styles/github.css'
// JetBrains Mono 本地打包：品牌名 / KPI 数字 / traceId 的真等宽（--font-display 首选）
import '@fontsource/jetbrains-mono/400.css'
import '@fontsource/jetbrains-mono/500.css'
import '@fontsource/jetbrains-mono/700.css'
import App from './App.vue'
import router from './router'
import { setUnauthorizedHandler } from './api/client'
import { useAuthStore } from './stores/auth'
import './style.css'

const app = createApp(App)
const pinia = createPinia()

app.use(pinia)
app.use(router)
app.use(Antd)

setUnauthorizedHandler(() => {
  const authStore = useAuthStore(pinia)
  authStore.handleSessionExpired()
  // 首次导航尚未完成时 matched 为空：此时改写 URL 会和路由守卫生成的 redirect
  // 参数竞态（守卫会用真正的目标路径生成 redirect），直接交给守卫处理
  if (router.currentRoute.value.matched.length === 0) {
    return
  }
  if (router.currentRoute.value.path !== '/login') {
    router.replace({
      path: '/login',
      query: { redirect: router.currentRoute.value.fullPath },
    })
  }
})

app.mount('#app')
