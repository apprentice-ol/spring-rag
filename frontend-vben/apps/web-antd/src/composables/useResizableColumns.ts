import type { Directive, Ref } from 'vue';

import { ref } from 'vue';

const MIN_COL_WIDTH = 60;

export function useResizableColumns<C extends { key: string; width?: number }>(
  initial: C[],
): Ref<C[]> {
  return ref(initial.map((c) => ({ ...c }))) as Ref<C[]>;
}

export const vResize: Directive<
  HTMLElement,
  Array<{ key: string; width?: number }>
> = {
  mounted(el, binding) {
    const handle = document.createElement('span');
    handle.className = 'th-resizer';
    handle.style.cssText =
      'position:absolute;top:0;right:-7px;bottom:0;width:14px;cursor:col-resize;z-index:1';
    el.append(handle);
    handle.addEventListener('mousedown', (e: MouseEvent) => {
      e.preventDefault();
      e.stopPropagation();
      const th = el.parentElement as HTMLElement;
      const startX = e.clientX;
      const startWidth = th.getBoundingClientRect().width;
      const cols = binding.value;
      const key = binding.arg;
      handle.classList.add('dragging');
      const onMove = (ev: MouseEvent) => {
        const width = Math.max(
          MIN_COL_WIDTH,
          Math.round(startWidth + ev.clientX - startX),
        );
        const idx = cols.findIndex((c) => c.key === key);
        if (idx >= 0) {
          const target = cols[idx];
          if (target) {
            cols[idx] = { ...target, width };
          }
        }
      };
      const onUp = () => {
        document.removeEventListener('mousemove', onMove);
        document.removeEventListener('mouseup', onUp);
        handle.classList.remove('dragging');
        document.body.style.cursor = '';
        document.body.style.userSelect = '';
      };
      document.body.style.cursor = 'col-resize';
      document.body.style.userSelect = 'none';
      document.addEventListener('mousemove', onMove);
      document.addEventListener('mouseup', onUp);
    });
  },
};
