<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { useRoute } from 'vue-router';

import { Profile } from '@vben/common-ui';
import { useUserStore } from '@vben/stores';

import { useAuthStore } from '#/store';

import ProfileBase from './base-setting.vue';
import ProfilePasswordSetting from './password-setting.vue';

defineOptions({ name: 'UserProfile' });

const route = useRoute();
const userStore = useUserStore();
const authStore = useAuthStore();

const tabsValue = ref<string>('basic');

const tabs = computed(() => {
  const items = [
    {
      label: '基本设置',
      value: 'basic',
    },
  ];
  if (authStore.authEnabled) {
    items.push({
      label: '修改密码',
      value: 'password',
    });
  }
  return items;
});

watch(
  [() => route.query.tab, () => authStore.authEnabled],
  ([tab, authEnabled]) => {
    if (tab === 'password' && authEnabled) {
      tabsValue.value = 'password';
      return;
    }
    if (tab === 'basic' || !authEnabled) {
      tabsValue.value = 'basic';
    }
  },
  { immediate: true },
);
</script>

<template>
  <Profile
    v-model:model-value="tabsValue"
    :tabs="tabs"
    :user-info="userStore.userInfo"
    title="个人中心"
  >
    <template #content>
      <ProfileBase v-if="tabsValue === 'basic'" />
      <ProfilePasswordSetting
        v-if="authStore.authEnabled && tabsValue === 'password'"
      />
    </template>
  </Profile>
</template>
