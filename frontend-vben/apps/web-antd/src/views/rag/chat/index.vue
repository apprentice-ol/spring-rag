<script setup lang="ts">
import { computed, onMounted } from 'vue';
import { useRouter } from 'vue-router';

import { useAccessStore, useUserStore } from '@vben/stores';

import { message } from 'ant-design-vue';
import {
  LogoutOutlined,
  SettingOutlined,
  UserOutlined,
} from '@ant-design/icons-vue';

import { useAuthStore } from '#/store';
import { resolveFirstAdminPath } from '#/router/home';
import ChatPanel from './ChatPanel.vue';
import ChatView from './ChatView.vue';
import SelectionCopyBar from './SelectionCopyBar.vue';
import { initChatState } from '#/composables/useChatState';
import { refreshParadigms } from '#/utils/evalShared';
import { useIsMobile } from '#/composables/useSplitter';

const router = useRouter();
const authStore = useAuthStore();
const accessStore = useAccessStore();
const userStore = useUserStore();
const isMobile = useIsMobile();

const adminCodes = [
  'observe:console',
  'observe:trace',
  'observe:mcp',
  'knowledge:document',
  'prompt:template',
  'eval:run',
  'eval:badcase',
  'agent:registry',
  'agent:trace',
  'agent:compare',
  'system:user',
  'system:role',
];

const canAccessAdmin = computed(() => {
  const codeSet = new Set(accessStore.accessCodes);
  return adminCodes.some((code) => codeSet.has(code));
});

const firstAdminPath = computed(() =>
  resolveFirstAdminPath(accessStore.accessCodes),
);

const userDisplayName = computed(() => {
  const info = userStore.userInfo;
  if (!info) {
    return '';
  }
  if (info.realName) {
    return info.realName;
  }
  return info.username || '';
});

const profileBtnTitle = computed(() => {
  if (authStore.authEnabled) {
    return '修改密码';
  }
  return '个人中心';
});

function goAdmin() {
  router.push(firstAdminPath.value);
}

function goProfile() {
  if (authStore.authEnabled) {
    router.push('/profile?tab=password');
    return;
  }
  router.push('/profile');
}

async function onLogout() {
  if (!authStore.authEnabled) {
    message.info('当前为免登模式，无需退出登录');
    return;
  }
  await authStore.logout(false);
}

onMounted(() => {
  void initChatState();
  void refreshParadigms();
});
</script>

<template>
  <div class="app">
    <header class="app-header">
      <div class="brand">
        <span class="brand-icon" aria-hidden="true">
          <svg fill="none" viewBox="0 0 24 24" xmlns="http://www.w3.org/2000/svg">
            <path
              d="M4.5 9.5V6.3c0-1 .8-1.8 1.8-1.8h3.2"
              stroke="currentColor"
              stroke-linecap="round"
              stroke-width="2.4"
            />
            <path
              d="M19.5 14.5v3.2c0 1-.8 1.8-1.8 1.8h-3.2"
              stroke="currentColor"
              stroke-linecap="round"
              stroke-width="2.4"
            />
            <circle cx="12" cy="12" fill="currentColor" r="2.5" />
          </svg>
        </span>
        <span class="brand-name">RAG 工作台</span>
      </div>
      <div class="header-right">
        <button
          v-if="canAccessAdmin"
          class="header-btn"
          title="进入管理后台"
          @click="goAdmin"
        >
          <SettingOutlined />
          <span class="header-btn-text">管理后台</span>
        </button>
        <button class="header-btn" :title="profileBtnTitle" @click="goProfile">
          <UserOutlined />
          <span class="header-btn-text">{{ userDisplayName || '个人中心' }}</span>
        </button>
        <button
          v-if="authStore.authEnabled"
          class="header-btn"
          title="退出登录"
          @click="onLogout"
        >
          <LogoutOutlined />
          <span class="header-btn-text">退出</span>
        </button>
        <a-tag v-else color="default" class="mode-tag">免登模式</a-tag>
      </div>
    </header>

    <div class="app-body">
      <ChatPanel v-if="!isMobile" />
      <main v-else class="mobile-main">
        <div class="mobile-tab-page">
          <ChatView />
        </div>
      </main>
    </div>

    <SelectionCopyBar />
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
  justify-content: space-between;
  padding: 0 16px;
  height: 48px;
  background: var(--color-surface);
  border-bottom: 1px solid var(--color-border);
  z-index: 100;
  flex-shrink: 0;
}

.brand {
  display: flex;
  align-items: center;
  gap: 9px;
}

.brand-icon {
  width: 26px;
  height: 26px;
  display: flex;
  align-items: center;
  justify-content: center;
  background: var(--color-primary);
  color: #fff;
  border-radius: 7px;
}

.brand-icon svg {
  width: 16px;
  height: 16px;
}

.brand-name {
  font-family: var(--font-display);
  font-size: 13px;
  font-weight: 700;
  letter-spacing: 0.01em;
  color: var(--color-ink);
  white-space: nowrap;
}

.header-right {
  display: flex;
  align-items: center;
  gap: 8px;
}

.header-btn {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  border: none;
  background: none;
  padding: 5px 10px;
  font-size: 12.5px;
  color: var(--color-ink-secondary);
  cursor: pointer;
  border-radius: var(--radius-sm);
  transition: color 0.15s, background 0.15s;
}

.header-btn:hover {
  color: var(--color-primary);
  background: var(--color-primary-light);
}

.mode-tag {
  margin-inline-end: 0;
  line-height: 18px;
  font-size: 11px;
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
  .header-btn-text,
  .brand-name,
  .mode-tag {
    display: none;
  }
}
</style>
