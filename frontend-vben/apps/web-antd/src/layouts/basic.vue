<script lang="ts" setup>
import type { NotificationItem } from '@vben/layouts';

import { computed, ref, watch } from 'vue';
import { useRouter } from 'vue-router';

import { AuthenticationLoginExpiredModal } from '@vben/common-ui';
import { useWatermark } from '@vben/hooks';
import { LockKeyhole, MessageSquareCode, UserRoundPen } from '@vben/icons';
import {
  BasicLayout,
  LockScreen,
  Notification,
  UserDropdown,
} from '@vben/layouts';
import { preferences, usePreferences } from '@vben/preferences';
import { useAccessStore, useUserStore } from '@vben/stores';

import { message } from 'ant-design-vue';

import { $t } from '#/locales';
import { useAuthStore } from '#/store';
import LoginForm from '#/views/_core/authentication/login.vue';

const notifications = ref<NotificationItem[]>([]);

const router = useRouter();
const userStore = useUserStore();
const authStore = useAuthStore();
const accessStore = useAccessStore();
const { destroyWatermark, updateWatermark } = useWatermark();
const { isDark } = usePreferences();

const showDot = computed(() =>
  notifications.value.some((item) => !item.isRead),
);

const menus = computed(() => {
  const items = [
    {
      handler: () => {
        router.push({ name: 'Profile', query: { tab: 'basic' } });
      },
      icon: UserRoundPen,
      text: $t('page.auth.profile'),
    },
  ];
  if (authStore.authEnabled) {
    items.push({
      handler: () => {
        router.push({ name: 'Profile', query: { tab: 'password' } });
      },
      icon: LockKeyhole,
      text: '修改密码',
    });
  }
  return items;
});

// 有对话权限时，头部常驻一个「返回对话」按钮：原来只在头像下拉菜单里，每次都要先点开头像
const canBackToChat = computed(() => accessStore.accessCodes.includes('chat:chat'));

function backToChat() {
  router.push('/');
}

const avatar = computed(() => {
  return userStore.userInfo?.avatar || preferences.app.defaultAvatar;
});

const userDescription = computed(() => {
  return userStore.userInfo?.username || '';
});

const authModeTag = computed(() => {
  if (!authStore.authEnabled) {
    return '免登模式';
  }
  return '';
});

async function handleLogout() {
  if (!authStore.authEnabled) {
    message.info('当前为免登模式，无需退出登录');
    return;
  }
  await authStore.logout(false);
}

function handleNoticeClear() {
  notifications.value = [];
}

function markRead(id: number | string) {
  const item = notifications.value.find((entry) => entry.id === id);
  if (item) {
    item.isRead = true;
  }
}

function remove(id: number | string) {
  notifications.value = notifications.value.filter((entry) => entry.id !== id);
}

function handleMakeAll() {
  for (const item of notifications.value) {
    item.isRead = true;
  }
}

function viewAll() {
  // 暂未接入通知中心
}

function handleClick(item: NotificationItem) {
  if (!item.link) {
    return;
  }
  if (item.link.startsWith('http://') || item.link.startsWith('https://')) {
    window.open(item.link, '_blank');
  } else {
    router.push({
      path: item.link,
      query: item.query || {},
      state: item.state,
    });
  }
}

watch(
  () => ({
    enable: preferences.app.watermark,
    content: preferences.app.watermarkContent,
    isDark: isDark.value,
  }),
  async ({ enable, content, isDark: isDarkValue }) => {
    if (enable) {
      let watermarkColor = 'rgba(0, 0, 0, 0.12)';
      if (isDarkValue) {
        watermarkColor = 'rgba(255, 255, 255, 0.12)';
      }

      await updateWatermark({
        advancedStyle: {
          colorStops: [
            {
              color: watermarkColor,
              offset: 0,
            },
            {
              color: watermarkColor,
              offset: 1,
            },
          ],
          type: 'linear',
        },
        content:
          content ||
          `${userStore.userInfo?.username || ''} - ${userStore.userInfo?.realName || ''}`,
      });
    } else {
      destroyWatermark();
    }
  },
  {
    immediate: true,
  },
);
</script>

<template>
  <BasicLayout @clear-preferences-and-logout="handleLogout">
    <template #user-dropdown>
      <button
        v-if="canBackToChat"
        class="mr-1 inline-flex h-8 items-center gap-1 rounded-md px-2 text-sm text-muted-foreground hover:bg-accent hover:text-foreground"
        title="返回对话工作台"
        @click="backToChat"
      >
        <MessageSquareCode class="size-4" />
        <span class="hidden sm:inline">返回对话</span>
      </button>
      <UserDropdown
        :avatar
        :description="userDescription"
        :menus
        :show-logout="authStore.authEnabled"
        :tag-text="authModeTag"
        :text="userStore.userInfo?.realName"
        @clear-preferences-and-logout="handleLogout"
        @logout="handleLogout"
      />
    </template>
    <template #notification>
      <Notification
        :dot="showDot"
        :notifications="notifications"
        @clear="handleNoticeClear"
        @make-all="handleMakeAll"
        @on-click="handleClick"
        @read="(item) => item.id && markRead(item.id)"
        @remove="(item) => item.id && remove(item.id)"
        @view-all="viewAll"
      />
    </template>
    <template #extra>
      <AuthenticationLoginExpiredModal
        v-model:open="accessStore.loginExpired"
        :avatar
      >
        <LoginForm />
      </AuthenticationLoginExpiredModal>
    </template>
    <template #lock-screen>
      <LockScreen :avatar @to-login="handleLogout" />
    </template>
  </BasicLayout>
</template>
