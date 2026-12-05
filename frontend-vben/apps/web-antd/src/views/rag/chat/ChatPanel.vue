<script setup lang="ts">
import { computed, ref } from 'vue';

import ChatView from './ChatView.vue';
import ConversationList from './ConversationList.vue';
import { useHorizontalSplitter } from '#/composables/useSplitter';

/**
 * 桌面端对话面板：会话列表（可拖拽调宽 + 可收起）+ 聊天视图。
 */
const convSplit = useHorizontalSplitter({
  initial: 220,
  max: 340,
  min: 180,
  storageKey: 'rag_conv_w',
});
const convWidthStyle = computed(() => `${convSplit.width.value}px`);

const convCollapsed = ref(localStorage.getItem('rag_conv_collapsed') === '1');

const convShellWidth = computed(() => {
  if (convCollapsed.value) {
    return '0px';
  }
  return convWidthStyle.value;
});

function toggleConv() {
  convCollapsed.value = !convCollapsed.value;
  let flag = '0';
  if (convCollapsed.value) {
    flag = '1';
  }
  localStorage.setItem('rag_conv_collapsed', flag);
}
</script>

<template>
  <div class="chat-layout">
    <aside
      class="conv-shell"
      :class="{ collapsed: convCollapsed }"
      :style="{ width: convShellWidth }"
    >
      <ConversationList show-collapse @collapse="toggleConv" />
    </aside>

    <div
      v-if="!convCollapsed"
      class="splitter-bar"
      :class="{ dragging: convSplit.dragging.value }"
      @pointerdown="convSplit.start"
    ></div>

    <ChatView :conv-collapsed="convCollapsed" @toggle-conv="toggleConv" />
  </div>
</template>

<style scoped>
.chat-layout {
  display: flex;
  height: 100%;
  flex: 1;
  min-width: 0;
}
.conv-shell {
  flex-shrink: 0;
  min-width: 0;
  overflow: hidden;
  border-right: 1px solid var(--color-border);
  transition: width 0.2s ease, opacity 0.2s ease;
}
.conv-shell.collapsed {
  opacity: 0;
  border-right: none;
}
</style>
