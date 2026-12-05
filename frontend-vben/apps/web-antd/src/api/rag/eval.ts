import { useAccessStore } from '@vben/stores';

import { requestClient } from '#/api/request';

export interface EvalDataset {
  id: number;
  name: string;
  description: string;
  collectionId?: null | number;
  itemCount: number;
}

export interface EvalItem {
  id: number;
  datasetId: number;
  question: string;
  expectedDocIds: null | string;
  expectedAnswer?: null | string;
  category: null | string;
  source: string;
  enabled: number;
}

export interface EvalRun {
  id: number;
  datasetId: number;
  status: string;
  paradigm?: null | string;
  total: null | number;
  done: number;
  paramSnapshot: null | string;
  aggregateMetrics: null | string;
  startedAt: null | string;
  finishedAt: null | string;
}

export interface EvalMetric {
  id: number;
  runId: number;
  itemId: number;
  question: null | string;
  retrievedDocIds: null | string;
  retrievedDocNames: null | string;
  expectedDocIds: null | string;
  expectedDocNames: null | string;
  expectedAnswer?: null | string;
  generatedAnswer?: null | string;
  metricName: string;
  score: number;
  detail: null | string;
  latencyMs: null | number;
  attempt?: null | number;
  remark?: null | string;
  rewrite?: boolean | null;
  perQuestion?: boolean | null;
  paradigm?: null | string;
  category?: null | string;
  traceId?: null | string;
}

export interface MetricsPage {
  total: number;
  records: EvalMetric[];
}

export async function listDatasets(): Promise<EvalDataset[]> {
  return requestClient.get<EvalDataset[]>('/eval/datasets');
}

export async function createDataset(
  name: string,
  description: string,
): Promise<{ id: number }> {
  return requestClient.post<{ id: number }>('/eval/datasets', {
    description,
    name,
  });
}

export async function listItems(datasetId: number): Promise<EvalItem[]> {
  return requestClient.get<EvalItem[]>(`/eval/datasets/${datasetId}/items`);
}

export async function addItems(
  datasetId: number,
  items: Array<{
    category?: string;
    expectedAnswer?: string;
    expectedDocIds: string[];
    question: string;
  }>,
): Promise<{ added: number }> {
  return requestClient.post<{ added: number }>(
    `/eval/datasets/${datasetId}/items`,
    items,
  );
}

export interface LiveRagImportResult {
  datasetId: number;
  sampleSize: number;
  imported: number;
  skipped: number;
  docsIngested: number;
  docsFailed: number;
  itemsSkipped: number;
  collectionId: number;
  collectionName: string;
  elapsedMs: number;
}

export async function importLiveRag(opts: {
  collectionId?: number;
  datasetName?: string;
  forceRefresh?: boolean;
  sampleSize?: number;
}): Promise<LiveRagImportResult> {
  return requestClient.post<LiveRagImportResult>(
    '/eval/datasets/import/liverag',
    opts,
    { timeout: 600_000 },
  );
}

export async function triggerRun(
  datasetId: number,
  opts?: {
    answerEval?: boolean;
    category?: string;
    itemIds?: number[];
    limit?: number;
    paradigm?: string;
    perQuestion?: boolean;
    rewriteEnabled?: boolean;
  },
): Promise<{ runId: number }> {
  return requestClient.post<{ runId: number }>('/eval/runs', {
    datasetId,
    ...opts,
  });
}

export async function listRuns(opts?: {
  datasetId?: number;
  status?: string;
}): Promise<EvalRun[]> {
  return requestClient.get<EvalRun[]>('/eval/runs', { params: opts });
}

export async function getRun(runId: number): Promise<EvalRun> {
  return requestClient.get<EvalRun>(`/eval/runs/${runId}`);
}

export async function getMetrics(
  runId: number,
  page = 1,
  size = 20,
  filter?: { maxScore?: number; metric?: string },
): Promise<MetricsPage> {
  return requestClient.get<MetricsPage>(`/eval/runs/${runId}/metrics`, {
    params: {
      maxScore: filter?.maxScore,
      metric: filter?.metric,
      page,
      size,
    },
  });
}

export async function updateDataset(
  id: number,
  name: string,
  description: string,
): Promise<unknown> {
  return requestClient.put(`/eval/datasets/${id}`, { description, name });
}

export async function deleteDataset(id: number): Promise<unknown> {
  return requestClient.delete(`/eval/datasets/${id}`);
}

export async function deleteItem(
  datasetId: number,
  itemId: number,
): Promise<unknown> {
  return requestClient.delete(`/eval/datasets/${datasetId}/items/${itemId}`);
}

export async function toggleItemEnabled(
  datasetId: number,
  itemId: number,
  enabled: number,
): Promise<unknown> {
  return requestClient.put(
    `/eval/datasets/${datasetId}/items/${itemId}/enabled`,
    { enabled },
  );
}

export async function deleteRun(id: number): Promise<unknown> {
  return requestClient.delete(`/eval/runs/${id}`);
}

export async function retryRun(runId: number): Promise<{ runId: number }> {
  return requestClient.post<{ runId: number }>(`/eval/runs/${runId}/retry`);
}

export async function reevaluateItem(
  runId: number,
  itemId: number,
  opts?: {
    paradigm?: string;
    perQuestion?: boolean;
    remark?: string;
    rewriteEnabled?: boolean;
  },
): Promise<{ attempt: number; itemId: number; runId: number }> {
  return requestClient.post<{ attempt: number; itemId: number; runId: number }>(
    `/eval/runs/${runId}/items/${itemId}/reevaluate`,
    opts,
  );
}

export interface ObserveLinks {
  traceUrl: string;
  logUrl: string;
  traceDetailUrlTemplate: string;
}

export interface ObserveCredentials {
  org: string;
  email: string;
  password: string;
}

export async function getObserveLinks(): Promise<ObserveLinks> {
  return requestClient.get<ObserveLinks>('/observe/links');
}

export async function getObserveCredentials(): Promise<ObserveCredentials> {
  return requestClient.get<ObserveCredentials>('/observe/credentials');
}

let ooTraceTpl = '';
let observeLinksPromise: null | Promise<void> = null;

/** 幂等惰性预取 OO trace 深链模板（仅当用户拥有 observe:link:view 权限时发请求） */
export function ensureObserveLinks(): Promise<void> {
  const accessStore = useAccessStore();
  if (!accessStore.accessCodes.includes('observe:link:view')) {
    return Promise.resolve();
  }
  if (observeLinksPromise) {
    return observeLinksPromise;
  }
  observeLinksPromise = getObserveLinks()
    .then((links) => {
      ooTraceTpl = links.traceDetailUrlTemplate || '';
    })
    .catch(() => {
      // 模板缺省时 traceDetailUrl 返回空串
    });
  return observeLinksPromise;
}

/** 生成 trace 详情深链：tsMs 为消息时间（ms），窗口 ±10min；模板未就绪返回空串。 */
export function traceDetailUrl(traceId: string, tsMs?: number): string {
  if (!ooTraceTpl) {
    return '';
  }
  const base = tsMs ?? Date.now();
  return ooTraceTpl
    .replace('{traceId}', traceId)
    .replace('{from}', String((base - 10 * 60_000) * 1000))
    .replace('{to}', String((base + 10 * 60_000) * 1000));
}
