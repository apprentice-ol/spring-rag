<script setup lang="ts">
defineProps<{
  /** 当前抽屉宽度（px），手柄贴着它左缘 */
  width: number;
}>();

const emit = defineEmits<{
  nudge: [step: number];
  reset: [];
  start: [event: PointerEvent];
}>();
</script>

<template>
  <div
    class="drawer-resizer"
    :style="{ right: `${width}px` }"
    role="separator"
    tabindex="0"
    aria-orientation="vertical"
    aria-label="调整抽屉宽度，双击恢复默认"
    @pointerdown="emit('start', $event)"
    @dblclick="emit('reset')"
    @keydown.left.prevent="emit('nudge', -40)"
    @keydown.right.prevent="emit('nudge', 40)"
  ></div>
</template>

<style scoped>
.drawer-resizer {
  position: fixed;
  top: 0;
  bottom: 0;
  width: 8px;
  z-index: 1001;
  cursor: col-resize;
  outline: none;
}
</style>
