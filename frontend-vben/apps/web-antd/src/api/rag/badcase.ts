import { requestClient } from '#/api/request';

export interface BadcaseEvidenceChunk {
  ref?: number;
  docId?: string;
  docName?: string;
  score?: number;
  originalScore?: number;
  channel?: string;
  preview?: string;
}

export interface BadcaseEvidence {
  question?: string;
  conversationId?: string;
  answer?: string;
  traceId?: string;
  paradigm?: string;
  hasTrace?: boolean;
  intent?: {
    confidence?: number;
    domain?: string;
    needsRetrieval?: boolean;
    needsWebSearch?: boolean;
    reason?: string;
    routeTarget?: string;
  };
  retrieval?: {
    channelCandidates?: number;
    channels?: Array<{ hits?: number; name?: string }>;
    chunks?: BadcaseEvidenceChunk[];
    finalHits?: number;
  };
  citations?: Array<{ chunkCount?: number; docId?: string; docName?: string }>;
  hitCollections?: Array<{
    collectionId?: number;
    hits?: number;
    name?: string;
  }>;
  note?: string;
}

export interface BadcaseTriage {
  stage?: string;
  auto?: boolean;
  note?: string;
}

export interface BadcaseView {
  id: number;
  datasetId: number;
  question: string;
  origin?: null | string;
  domain?: null | string;
  badcaseStatus?: null | string;
  feedbackReason?: null | string;
  feedbackNote?: null | string;
  evidence?: BadcaseEvidence | null;
  triage?: BadcaseTriage | null;
  expectedAnswer?: null | string;
  expectedDocCount?: null | number;
  createTime?: null | string;
  updateTime?: null | string;
}

export interface BadcaseStats {
  total: number;
  byStatus: Record<string, number>;
  byStage: Record<string, number>;
  byDomain: Record<string, number>;
  byOrigin: Record<string, number>;
}

export interface CandidateDoc {
  docId?: string;
  docName?: string;
  score?: number;
  channel?: string;
  preview?: string;
}

export interface BadcasePage {
  total: number;
  records: BadcaseView[];
}

export async function collectBadcase(payload: {
  domain?: string;
  messageId: number;
  note?: string;
  origin?: string;
  reason?: string;
}): Promise<BadcaseView> {
  return requestClient.post<BadcaseView>('/eval/badcases', payload);
}

export async function createManualBadcase(payload: {
  domain?: string;
  note?: string;
  question: string;
}): Promise<BadcaseView> {
  return requestClient.post<BadcaseView>('/eval/badcases/manual', payload);
}

export async function listBadcases(params: {
  domain?: string;
  keyword?: string;
  origin?: string;
  page?: number;
  size?: number;
  status?: string;
}): Promise<BadcasePage> {
  return requestClient.get<BadcasePage>('/eval/badcases', { params });
}

export async function getBadcase(id: number): Promise<BadcaseView> {
  return requestClient.get<BadcaseView>(`/eval/badcases/${id}`);
}

export async function updateTriage(
  id: number,
  stage: string,
  note?: string,
  domain?: string,
): Promise<BadcaseView> {
  return requestClient.put<BadcaseView>(`/eval/badcases/${id}/triage`, {
    domain,
    note,
    stage,
  });
}

export async function updateBadcaseStatus(
  id: number,
  status: string,
): Promise<BadcaseView> {
  return requestClient.put<BadcaseView>(`/eval/badcases/${id}/status`, {
    status,
  });
}

export async function deleteBadcase(id: number): Promise<void> {
  await requestClient.delete(`/eval/badcases/${id}`);
}

export async function badcaseStats(): Promise<BadcaseStats> {
  return requestClient.get<BadcaseStats>('/eval/badcases/stats');
}

export async function badcaseDomains(): Promise<string[]> {
  return requestClient.get<string[]>('/eval/badcases/domains');
}

export async function feedbackFlags(
  messageIds: number[],
): Promise<Record<string, number>> {
  return requestClient.get<Record<string, number>>(
    '/eval/badcases/feedback-flags',
    {
      params: { messageIds: messageIds.join(',') },
    },
  );
}

export async function searchCandidates(
  id: number,
  targetDatasetId?: null | number,
  topN?: number,
): Promise<CandidateDoc[]> {
  return requestClient.post<CandidateDoc[]>(
    `/eval/badcases/${id}/search-candidates`,
    { targetDatasetId, topN },
  );
}

export async function draftAnswer(
  id: number,
  docIds: string[],
): Promise<string> {
  const data = await requestClient.post<{ answer: string }>(
    `/eval/badcases/${id}/draft-answer`,
    { docIds },
  );
  return data.answer;
}

export async function promoteBadcase(
  id: number,
  payload: {
    domain?: string;
    expectedAnswer?: string;
    expectedDocIds: string[];
    targetDatasetId: number;
  },
): Promise<BadcaseView> {
  return requestClient.post<BadcaseView>(
    `/eval/badcases/${id}/promote`,
    payload,
  );
}

export const FEEDBACK_REASONS = [
  { label: '答非所问', value: 'answer_irrelevant' },
  { label: '内容错误', value: 'content_wrong' },
  { label: '信息不全', value: 'incomplete' },
  { label: '没找到资料', value: 'not_found' },
  { label: '其他', value: 'other' },
];

export const TRIAGE_STAGE_LABEL: Record<string, string> = {
  FILTERED_OUT: '后处理砍光',
  GENERATION: '生成问题',
  INTENT_MISROUTE: '意图误判',
  NO_RECALL: '未召回',
  RANKING: '排序靠后',
  UNKNOWN: '证据不足',
};

export const ORIGIN_LABEL: Record<string, string> = {
  eval_low: '评测低分',
  manual: '手工录入',
  online_dislike: '聊天点踩',
  trace_pick: '巡检挑选',
};

export const BADCASE_STATUS_LABEL: Record<string, string> = {
  DRAFT: '待补标准答案',
  IGNORED: '已忽略',
  READY: '已转正',
};
