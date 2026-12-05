<script setup lang="ts">
import { computed, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { LogoutOutlined, UserOutlined } from '@ant-design/icons-vue'
import TopTabs, { type MainNavKey } from '../components/TopTabs.vue'
import ChatPanel from '../components/ChatPanel.vue'
import ChatView from '../components/ChatView.vue'
import { useIsMobile } from '../composables/useSplitter'
import { initChatState } from '../composables/useChatState'
import { useAuthStore } from '../stores/auth'

const router = useRouter()
const authStore = useAuthStore()
const isMobile = useIsMobile()

const userDisplayName = computed(() => {
  if (!authStore.user) {
    return ''
  }
  if (authStore.user.displayName) {
    return authStore.user.displayName
  }
  return authStore.user.username
})

function onMainNav(key: MainNavKey) {
  if (key === 'admin') {
    router.push('/admin/console')
    return
  }
  router.push('/')
}

async function onLogout() {
  await authStore.logout()
  await router.replace('/login')
}

onMounted(() => {
  initChatState()
  import('../components/evalShared').then((m) => m.refreshParadigms())
})
</script>

<template>
  <div class="app">
    <header class="app-header">
      <TopTabs
        active="chat"
        :show-chat="true"
        :show-admin="authStore.canAccessAdmin()"
        :app-name="authStore.appName"
        @select="onMainNav"
      >
        <template #right>
          <div
            class="connection-status"
            :class="{
              connected: authStore.backendOnline === true,
              disconnected: authStore.backendOnline === false,
            }"
          >
            <span class="status-dot"></span>
            <span class="status-text">
              <template v-if="authStore.backendOnline === null">检测中…</template>
              <template v-else-if="authStore.backendOnline">后端在线</template>
              <template v-else>后端离线</template>
            </span>
          </div>

          <template v-if="authStore.authEnabled && authStore.user">
            <div class="user-badge">
              <UserOutlined />
              <span class="user-name">{{ userDisplayName }}</span>
              <a-tag v-for="role in authStore.user.roles" :key="role" color="blue" class="role-tag">{{ role }}</a-tag>
            </div>
            <a-button type="text" size="small" class="logout-btn" @click="onLogout">
              <template #icon><LogoutOutlined /></template>
              退出
            </a-button>
          </template>
          <a-tag v-else-if="!authStore.authEnabled" color="default" class="mode-tag">免登模式</a-tag>
        </template>
      </TopTabs>
    </header>

    <div class="app-body">
      <ChatPanel v-if="!isMobile" />
      <main v-else class="mobile-main">
        <div class="mobile-tab-page">
          <ChatView />
        </div>
      </main>
    </div>
  </div>
</template>

<style scoped>
.app {
  display: flex;
  flex-direction: column;
  height: 100vh;
  overflow: hidden;
}

.app-header {
  display: flex;
  align-items: center;
  padding: 0;
  height: 48px;
  background: var(--color-surface);
  border-bottom: 1px solid var(--color-border);
  z-index: 100;
  flex-shrink: 0;
}

.connection-status {
  display: flex;
  align-items: center;
  gap: 7px;
  padding: 4px 12px;
  border-radius: 20px;
  font-size: 12px;
  background: var(--color-surface-secondary);
  border: 1px solid var(--color-border-light);
}

.status-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: var(--color-ink-tertiary);
  transition: background 0.3s;
}

.connection-status.connected .status-dot {
  background: var(--color-success);
  box-shadow: 0 0 6px rgba(63, 191, 79, 0.4);
}

.connection-status.disconnected .status-dot {
  background: var(--color-danger);
  box-shadow: 0 0 6px rgba(249, 57, 32, 0.4);
}

.status-text {
  color: var(--color-ink-secondary);
}

.user-badge {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12.5px;
  color: var(--color-ink);
  line-height: 1;
}

.user-name {
  font-weight: 500;
}

.role-tag,
.mode-tag {
  margin-inline-end: 0;
  line-height: 18px;
  font-size: 11px;
}

.logout-btn {
  color: var(--color-ink-secondary);
}

.app-body {
  flex: 1;
  display: flex;
  min-height: 0;
  overflow: hidden;
  position: relative;
}

.mobile-main {
  flex: 1;
  min-width: 0;
  background: var(--color-bg);
  display: flex;
  flex-direction: column;
}

.mobile-tab-page {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
}

@media (max-width: 768px) {
  .status-text,
  .user-name,
  .mode-tag {
    display: none;
  }
  .connection-status {
    padding: 4px 8px;
  }
}
</style>
