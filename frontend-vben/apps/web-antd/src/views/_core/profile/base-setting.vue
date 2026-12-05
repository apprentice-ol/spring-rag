<script setup lang="ts">
import { computed } from 'vue';

import { useUserStore } from '@vben/stores';

import { Descriptions, DescriptionsItem, Space, Tag } from 'ant-design-vue';

defineOptions({ name: 'ProfileBaseSettingView' });

const userStore = useUserStore();

const username = computed(() => userStore.userInfo?.username || '-');
const realName = computed(() => userStore.userInfo?.realName || '-');
const roles = computed<string[]>(() => userStore.userInfo?.roles || []);
</script>

<template>
  <Descriptions :column="1" bordered class="max-w-xl" size="middle">
    <DescriptionsItem label="用户名">{{ username }}</DescriptionsItem>
    <DescriptionsItem label="真实姓名">{{ realName }}</DescriptionsItem>
    <DescriptionsItem label="角色">
      <Space wrap>
        <Tag v-for="role in roles" :key="role" color="blue">{{ role }}</Tag>
        <span v-if="roles.length === 0">-</span>
      </Space>
    </DescriptionsItem>
  </Descriptions>
</template>
