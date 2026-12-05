<script setup lang="ts">
import { computed } from 'vue';
import { useRoute, useRouter } from 'vue-router';

import { useAccessStore } from '@vben/stores';

import { ArrowLeftOutlined } from '@ant-design/icons-vue';

import { useHorizontalSplitter } from '#/composables/useSplitter';
import { resolveHomePath } from '#/router/home';
import DocPreview from './DocPreview.vue';

const route = useRoute()
const router = useRouter()
const accessStore = useAccessStore()

const docId = computed(() => {
  const raw = route.params.docId
  if (Array.isArray(raw)) {
    return raw.join('/')
  }
  return String(raw || '')
})

const previewSplit = useHorizontalSplitter({
  initial: 960,
  min: 420,
  max: 2400,
  storageKey: 'rag_preview_w',
})

function closePreview() {
  if (window.history.length <= 1) {
    try {
      window.close()
    } catch {
      // 浏览器禁止脚本关闭非脚本打开的标签页，直接回退站内主页
    }
  }
  router.push(resolveHomePath(accessStore.accessCodes))
}
</script>

<template>
  <div class="full-preview-page">
    <header class="full-preview-header">
      <a-button type="text" class="back-btn" @click="closePreview">
        <template #icon><ArrowLeftOutlined /></template>
        返回主页
      </a-button>
      <span class="preview-page-label">文档预览</span>
    </header>
    <div class="full-preview-body">
      <div class="preview-pane" :style="{ width: previewSplit.width.value + 'px' }">
        <DocPreview v-if="docId" :doc-id="docId" :key="docId" />
      </div>
      <div
        class="preview-splitter"
        :class="{ dragging: previewSplit.dragging.value }"
        @pointerdown="previewSplit.start"
      ></div>
    </div>
  </div>
</template>

<style scoped>
.full-preview-page {
  display: flex;
  flex-direction: column;
  height: 100vh;
  overflow: hidden;
  background: var(--color-bg);
}
.full-preview-header {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 8px 20px;
  border-bottom: 1px solid var(--color-border);
  flex-shrink: 0;
  background: var(--color-surface);
}
.full-preview-body {
  flex: 1;
  min-height: 0;
  overflow: hidden;
  display: flex;
}
.preview-pane {
  flex-shrink: 0;
  height: 100%;
  min-width: 0;
  max-width: calc(100vw - 80px);
}
.preview-splitter {
  flex-shrink: 0;
  width: 7px;
  cursor: col-resize;
  border-right: 1px solid var(--color-border);
  background: transparent;
  transition: background 0.15s;
}
.preview-splitter:hover,
.preview-splitter.dragging {
  background: var(--color-primary);
}
.preview-page-label {
  font-size: 13px;
  color: var(--color-ink-secondary);
}
.back-btn {
  font-size: 16px;
  color: var(--color-primary);
  flex-shrink: 0;
}
</style>
