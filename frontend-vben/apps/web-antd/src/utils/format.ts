export const EMPTY = '—';

export function fmtTime(v?: null | number | string): string {
  if (v == null || v === '') {
    return EMPTY;
  }
  const d = new Date(v);
  if (Number.isNaN(d.getTime())) {
    return String(v);
  }
  const p = (n: number) => String(n).padStart(2, '0');
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`;
}

export function fmtLatency(ms?: null | number): string {
  if (ms == null) {
    return EMPTY;
  }
  if (ms < 1000) {
    return `${Math.round(ms)} ms`;
  }
  return `${(ms / 1000).toFixed(2)} s`;
}

export const INGEST_STATUS_COLOR: Record<string, string> = {
  DONE: 'green',
  FAILED: 'red',
  PENDING: 'orange',
  PROCESSING: 'processing',
};

export const INGEST_STATUS_TEXT: Record<string, string> = {
  DONE: '完成',
  FAILED: '失败',
  PENDING: '待处理',
  PROCESSING: '处理中',
};

export const RUN_STATUS_COLOR: Record<string, string> = {
  DONE: 'green',
  FAILED: 'red',
  PENDING: 'orange',
  RUNNING: 'processing',
};
