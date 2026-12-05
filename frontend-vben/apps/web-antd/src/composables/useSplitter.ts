import type { Ref } from 'vue';

import { onMounted, onUnmounted, ref } from 'vue';

interface SplitterConfig {
  initial: number;
  min: number;
  max: number;
  storageKey?: string;
}

export interface HorizontalSplitter {
  width: Ref<number>;
  dragging: Ref<boolean>;
  start: (e: PointerEvent) => void;
}

export function useHorizontalSplitter(
  config: SplitterConfig,
): HorizontalSplitter {
  function load(): number {
    if (config.storageKey) {
      const saved = Number(localStorage.getItem(config.storageKey));
      if (!Number.isNaN(saved) && saved >= config.min && saved <= config.max) {
        return saved;
      }
    }
    return config.initial;
  }

  const width = ref(load());
  const dragging = ref(false);
  let startX = 0;
  let startW = 0;

  function onMove(e: PointerEvent) {
    if (!dragging.value) {
      return;
    }
    const delta = e.clientX - startX;
    width.value = Math.min(config.max, Math.max(config.min, startW + delta));
  }

  function onUp() {
    if (!dragging.value) {
      return;
    }
    dragging.value = false;
    document.body.classList.remove('splitter-dragging');
    window.removeEventListener('pointermove', onMove);
    window.removeEventListener('pointerup', onUp);
    if (config.storageKey) {
      localStorage.setItem(config.storageKey, String(width.value));
    }
  }

  function start(e: PointerEvent) {
    dragging.value = true;
    startX = e.clientX;
    startW = width.value;
    document.body.classList.add('splitter-dragging');
    window.addEventListener('pointermove', onMove);
    window.addEventListener('pointerup', onUp);
    e.preventDefault();
  }

  onUnmounted(() => {
    window.removeEventListener('pointermove', onMove);
    window.removeEventListener('pointerup', onUp);
    document.body.classList.remove('splitter-dragging');
  });

  return { dragging, start, width };
}

export function useIsMobile(breakpoint = 768) {
  let initial = false;
  if (typeof window !== 'undefined') {
    initial = window.innerWidth < breakpoint;
  }
  const isMobile = ref(initial);

  function onResize() {
    isMobile.value = window.innerWidth < breakpoint;
  }

  onMounted(() => window.addEventListener('resize', onResize));
  onUnmounted(() => window.removeEventListener('resize', onResize));
  return isMobile;
}
