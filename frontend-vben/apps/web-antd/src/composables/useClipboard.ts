import { message } from 'ant-design-vue';

/**
 * 复制文本到剪贴板，优先 Clipboard API，降级 textarea + execCommand。
 */
export async function copyText(text: string): Promise<boolean> {
  try {
    if (navigator.clipboard && window.isSecureContext) {
      await navigator.clipboard.writeText(text);
      return true;
    }
  } catch {
    // 降级走 textarea
  }
  try {
    const ta = document.createElement('textarea');
    ta.value = text;
    ta.style.position = 'fixed';
    ta.style.opacity = '0';
    document.body.append(ta);
    ta.select();
    const ok = document.execCommand('copy');
    ta.remove();
    return ok;
  } catch {
    return false;
  }
}

export function copyWithToast(text: string, label = 'traceId'): void {
  void copyText(text).then((ok) => {
    if (ok) {
      message.success(`${label} 已复制`);
    } else {
      message.info('复制失败，请手动选中复制');
    }
  });
}
