import { onMounted, onUnmounted, ref } from 'vue';

export interface DrawerWidthOptions {
  storageKey: string;
  defaultWidth: number;
  minWidth: number;
  maxWidth: number;
}

export function useDrawerWidth(opts: DrawerWidthOptions) {
  const { defaultWidth, maxWidth, minWidth, storageKey } = opts;

  function clamp(value: number): number {
    let viewport = 800;
    if (typeof window !== 'undefined') {
      viewport = window.innerWidth;
    }
    const max = Math.max(
      minWidth,
      Math.min(maxWidth, Math.round(viewport * 0.92)),
    );
    if (!Number.isFinite(value)) {
      return Math.min(defaultWidth, max);
    }
    return Math.min(max, Math.max(minWidth, Math.round(value)));
  }

  function readStored(): number {
    try {
      const raw = window.localStorage.getItem(storageKey);
      if (raw === null) {
        return defaultWidth;
      }
      return Number(raw);
    } catch {
      return defaultWidth;
    }
  }

  const width = ref(clamp(readStored()));

  function persist() {
    if (!storageKey) {
      return;
    }
    try {
      window.localStorage.setItem(storageKey, String(width.value));
    } catch {
      // 忽略持久化失败
    }
  }

  function startResize(event: PointerEvent) {
    event.preventDefault();
    const onMove = (move: PointerEvent) => {
      width.value = clamp(window.innerWidth - move.clientX);
    };
    const onUp = () => {
      window.removeEventListener('pointermove', onMove);
      window.removeEventListener('pointerup', onUp);
      persist();
    };
    window.addEventListener('pointermove', onMove);
    window.addEventListener('pointerup', onUp);
  }

  function reset() {
    width.value = clamp(defaultWidth);
    persist();
  }

  function nudge(step: number) {
    width.value = clamp(width.value + step);
    persist();
  }

  function onViewportResize() {
    const clamped = clamp(width.value);
    if (clamped !== width.value) {
      width.value = clamped;
    }
  }

  onMounted(() => window.addEventListener('resize', onViewportResize));
  onUnmounted(() => window.removeEventListener('resize', onViewportResize));

  return { nudge, reset, startResize, width };
}
