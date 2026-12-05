<script setup lang="ts">
import { ref } from 'vue';

import { Empty } from 'ant-design-vue';
import {
  DeleteOutlined,
  MenuFoldOutlined,
  MessageOutlined,
  PlusOutlined,
} from '@ant-design/icons-vue';

import {
  activeId,
  conversationTotal,
  conversations,
  loadMoreConversations,
  newConversation,
  removeConversation,
  selectConversation,
} from '#/composables/useChatState';

const emit = defineEmits<{ chat: []; collapse: [] }>();

const aEmpty = Empty;

defineProps<{ showCollapse?: boolean }>();

const loadingMore = ref(false);

async function onScrollBottom(e: Event) {
  const el = e.target as HTMLElement;
  if (
    loadingMore.value ||
    conversations.value.length >= conversationTotal.value
  ) {
    return;
  }
  if (el.scrollTop + el.clientHeight < el.scrollHeight - 8) {
    return;
  }
  loadingMore.value = true;
  try {
    await loadMoreConversations();
  } finally {
    loadingMore.value = false;
  }
}

async function onSelect(convId: string) {
  await selectConversation(convId);
  emit('chat');
}

function onNew() {
  newConversation();
  emit('chat');
}

async function onRemove(convId: string) {
  await removeConversation(convId);
  emit('chat');
}
</script>

<template>
  <div class="conv-panel">
    <div class="conv-head">
      <span class="conv-head-title">对话</span>
      <div class="conv-head-actions">
        <a-button
          v-if="showCollapse"
          class="conv-collapse-btn"
          size="small"
          title="收起会话栏"
          type="text"
          @click="emit('collapse')"
        >
          <template #icon><MenuFoldOutlined /></template>
        </a-button>
        <a-button
          class="conv-new-btn"
          size="small"
          title="新建对话"
          type="text"
          @click="onNew"
        >
          <template #icon><PlusOutlined /></template>
        </a-button>
      </div>
    </div>
    <div class="conv-list" @scroll.passive="onScrollBottom">
      <transition-group name="fade-up">
        <div
          v-for="c in conversations"
          :key="c.conversationId"
          class="conv-item"
          :class="{ active: c.conversationId === activeId }"
          @click="onSelect(c.conversationId)"
        >
          <MessageOutlined class="conv-item-icon" />
          <span class="conv-item-title">{{ c.title }}</span>
          <a-button
            class="conv-item-del"
            size="small"
            type="text"
            @click.stop="onRemove(c.conversationId)"
          >
            <template #icon><DeleteOutlined /></template>
          </a-button>
        </div>
      </transition-group>
      <div v-if="loadingMore" class="conv-empty">
        <a-spin size="small" />
      </div>
      <a-empty
        v-else-if="conversations.length === 0"
        :image="aEmpty.PRESENTED_IMAGE_SIMPLE"
        class="conv-empty-img"
      >
        <template #description>
          <span class="conv-empty">暂无对话，点击右上角 + 新建</span>
        </template>
      </a-empty>
    </div>
  </div>
</template>

<style scoped>
.conv-panel {
  height: 100%;
  display: flex;
  flex-direction: column;
  background: var(--color-surface);
}
.conv-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 4px;
  padding: 12px 14px 8px;
  border-bottom: 1px solid var(--color-border-light);
  flex-shrink: 0;
}
.conv-head-title {
  font-family: var(--font-display);
  font-size: 11px;
  font-weight: 500;
  letter-spacing: 0.08em;
  color: var(--color-ink-tertiary);
  text-transform: uppercase;
}
.conv-new-btn {
  color: var(--color-ink-secondary);
}
.conv-head-actions {
  display: flex;
  align-items: center;
  gap: 0;
  flex-shrink: 0;
}
.conv-collapse-btn {
  color: var(--color-ink-tertiary);
}
.conv-collapse-btn:hover {
  color: var(--color-primary);
}
.conv-list {
  flex: 1;
  overflow-y: auto;
  padding: 4px 0;
}
.conv-item {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 8px 14px;
  cursor: pointer;
  transition: background 0.12s;
  font-size: 13px;
  color: var(--color-ink);
}
.conv-item:hover {
  background: var(--color-surface-secondary);
}
.conv-item.active {
  background: var(--color-primary-light);
  color: var(--color-primary);
}
.conv-item-icon {
  font-size: 12px;
  flex-shrink: 0;
  color: var(--color-ink-tertiary);
}
.conv-item-title {
  flex: 1;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.conv-item-del {
  opacity: 0;
  color: var(--color-ink-tertiary);
  flex-shrink: 0;
}
.conv-item:hover .conv-item-del {
  opacity: 1;
}
.conv-item-del:hover {
  color: var(--color-danger);
}
.conv-empty {
  padding: 20px;
  text-align: center;
  font-size: 12px;
  color: var(--color-ink-tertiary);
}
.conv-empty-img {
  padding-top: 32px;
}

@media (max-width: 768px) {
  .conv-item-del {
    opacity: 1;
  }
}
</style>
