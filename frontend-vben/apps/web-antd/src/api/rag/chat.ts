import { useAccessStore } from '@vben/stores';

import { requestClient } from '#/api/request';
import { useAuthStore } from '#/store';

export interface ConversationItem {
  id: number;
  conversationId: string;
  title: string;
  createdAt: string;
  updatedAt: string;
}

export interface MessageItem {
  id: number;
  conversationId: string;
  role: 'assistant' | 'user';
  content: string;
  createdAt: string;
  /** 引用溯源 JSON（后端 jsonb 读出的字符串；RAG 回答非空，需 JSON.parse） */
  citations?: null | string;
  /** 关联 Agent 轨迹的 traceId（历史消息加载时后端批量回填，跳 OpenObserve 全链路用） */
  traceId?: null | string;
  /** 澄清/决策卡片载荷 JSON（随消息落库；刷新页面后据此重新渲染卡片） */
  clarify?: null | string;
}

/** 回答引用溯源项（后端 Citation record 镜像）：ref 对应正文 [N] 角标 */
export interface Citation {
  ref: number;
  docId: null | string;
  docName: string;
  chunkCount: number;
  preview: string;
  sourceLocation: null | string;
}

/** 通用分页返回（后端 PageResult 镜像） */
export interface PageResult<T> {
  total: number;
  records: T[];
}

export async function listConversations(
  page = 1,
  size = 20,
): Promise<PageResult<ConversationItem>> {
  return requestClient.get<PageResult<ConversationItem>>(
    '/chat/conversations',
    { params: { page, size } },
  );
}

export async function createConversation(
  title?: string,
): Promise<ConversationItem> {
  return requestClient.post<ConversationItem>('/chat/conversations', { title });
}

/**
 * 会话消息（id 游标分页，按时间升序返回）。
 */
export async function getMessages(
  conversationId: string,
  beforeId?: number,
  limit = 50,
): Promise<MessageItem[]> {
  const params: Record<string, number> = { limit };
  if (beforeId != null) {
    params.beforeId = beforeId;
  }
  return requestClient.get<MessageItem[]>(
    `/chat/conversations/${conversationId}/messages`,
    { params },
  );
}

export async function deleteConversation(
  conversationId: string,
): Promise<void> {
  await requestClient.delete(`/chat/conversations/${conversationId}`);
}

/** 停止生成（服务端 dispose LLM 流 + 部分回答落库）；会话无活动流返回 false */
export async function cancelChat(conversationId: string): Promise<boolean> {
  const data = await requestClient.post<{ cancelled: boolean }>(
    '/chat/cancel',
    null,
    { params: { conversationId } },
  );
  return data.cancelled;
}

// ===== Agent 执行轨迹（后端 AgentTrace/AgentStep 的前端镜像） =====

export interface ChunkHitDetail {
  ref: number;
  score: null | number;
  originalScore: null | number;
  docName: string;
  channel: string;
  preview: string;
}

export interface GradeRowDetail {
  ref: number;
  score: number;
  relevant: boolean;
  reason: string;
}

export interface RerankRowDetail {
  ref: number;
  score: null | number;
}

export interface RetrieveDetail {
  query: string;
  chunks: ChunkHitDetail[];
}

export interface GradeDetail {
  verdict: string;
  relevant: number;
  total: number;
  avgScore: number;
  grades: GradeRowDetail[];
}

export interface RerankDetail {
  topN: number;
  before: number[];
  after: RerankRowDetail[];
}

export type AgentStepDetail =
  | GradeDetail
  | RerankDetail
  | RetrieveDetail
  | StepMeta;

export interface StepMeta {
  nodeType?: string;
  slotWrites?: Record<string, unknown>;
  toolCall?: {
    arguments?: Record<string, unknown>;
    error?: string;
    name?: string;
    ok?: boolean;
  };
  promptTokens?: number;
  completionTokens?: number;
  model?: string;
  routeKind?: string;
  routeTo?: string;
  routeDetail?: string;
  status?: string;
  error?: string;
}

export interface AgentStep {
  stepIndex: number;
  action: string;
  thought: string;
  inputSummary: string;
  outputSummary: string;
  latencyMs: number;
  detail?: AgentStepDetail;
}

export interface AgentTrace {
  paradigm: string;
  workflowId?: null | string;
  promptHash?: null | string;
  steps: AgentStep[];
  llmCallCount: number;
  startTimeMs: number;
  totalLatencyMs?: number;
}

export interface StreamMeta {
  messageId: null | number;
  traceId: null | string;
  paradigm: null | string;
}

export interface ClarifySlotQuestion {
  slot: string;
  question: string;
  hint: null | string;
  required: boolean;
  options?: null | string[];
  value?: null | string;
  provenance?: null | string;
  evidence?: null | string;
}

export interface ClarifyChoice {
  value: string;
  label: string;
  description: null | string;
}

export interface ClarifyHypothesis {
  claim: string;
  status: string;
  evidence: string;
  nextAction: string;
}

export interface ClarifyEvent {
  sessionId: null | string;
  summary: string;
  questions: ClarifySlotQuestion[];
  reviewed?: ClarifySlotQuestion[] | null;
  kind?: null | string;
  options?: ClarifyChoice[] | null;
  evidence?: null | string[];
  allowFreeText?: boolean | null;
  hypotheses?: ClarifyHypothesis[] | null;
}

export interface StreamHandlers {
  onContent: (chunk: string) => void;
  onTrace?: (trace: AgentTrace) => void;
  onCitations?: (citations: Citation[]) => void;
  onMeta?: (meta: StreamMeta) => void;
  onClarify?: (clarify: ClarifyEvent) => void;
  onError: (err: unknown) => void;
  onDone: () => void;
}

/**
 * 流式问答（SSE POST）。按 SSE 规范解析 event + data 行。
 */
export async function streamChat(
  question: string,
  conversationId: string,
  handlers: StreamHandlers,
  agent?: string,
  signal?: AbortSignal,
  autonomy?: string,
): Promise<void> {
  const params = new URLSearchParams({ conversationId, question });
  if (autonomy) {
    params.set('autonomy', autonomy);
  }
  if (agent) {
    params.set('agent', agent);
    params.set('agentChoice', agent);
  }

  const headers: Record<string, string> = {
    Accept: 'text/event-stream',
  };
  const accessStore = useAccessStore();
  if (accessStore.accessToken) {
    headers.Authorization = `Bearer ${accessStore.accessToken}`;
  }

  const apiBase = import.meta.env.VITE_GLOB_API_URL || '/api/rag';
  const resp = await fetch(`${apiBase}/chat/stream?${params}`, {
    headers,
    method: 'POST',
    signal,
  });

  if (resp.status === 401) {
    const authStore = useAuthStore();
    if (authStore.authEnabled) {
      accessStore.setAccessToken(null);
      await authStore.logout(true);
    }
    throw new Error('stream failed: 401');
  }
  if (!resp.ok || !resp.body) {
    throw new Error(`stream failed: ${resp.status}`);
  }

  const reader = resp.body.getReader();
  const decoder = new TextDecoder('utf-8');
  let buffer = '';
  let dataLines: string[] = [];
  let currentEvent = 'message';

  const flush = () => {
    if (dataLines.length > 0) {
      let raw = dataLines.join('\n');
      if (raw.startsWith('"')) {
        try {
          raw = JSON.parse(raw);
        } catch {
          // 忽略非 JSON 字符串
        }
      }
      if (raw) {
        if (currentEvent === 'trace') {
          if (handlers.onTrace) {
            try {
              handlers.onTrace(JSON.parse(raw) as AgentTrace);
            } catch {
              // 忽略损坏的 trace
            }
          }
        } else if (currentEvent === 'citations') {
          if (handlers.onCitations) {
            try {
              handlers.onCitations(JSON.parse(raw) as Citation[]);
            } catch {
              // 忽略损坏的 citations
            }
          }
        } else if (currentEvent === 'meta') {
          if (handlers.onMeta) {
            try {
              handlers.onMeta(JSON.parse(raw) as StreamMeta);
            } catch {
              // 忽略损坏的 meta
            }
          }
        } else if (currentEvent === 'clarify') {
          if (handlers.onClarify) {
            try {
              handlers.onClarify(JSON.parse(raw) as ClarifyEvent);
            } catch {
              // 忽略损坏的 clarify
            }
          }
        } else if (currentEvent === 'error') {
          handlers.onError(new Error(raw));
        } else {
          handlers.onContent(raw);
        }
      }
      dataLines = [];
    }
    currentEvent = 'message';
  };

  try {
    for (;;) {
      const { done, value } = await reader.read();
      if (done) {
        break;
      }
      buffer += decoder.decode(value, { stream: true });

      const lines = buffer.split(/\r?\n/);
      buffer = lines.pop() ?? '';

      for (const line of lines) {
        if (!line) {
          flush();
        } else if (line.startsWith(':')) {
          // 注释行，忽略
        } else if (line.startsWith('event:')) {
          currentEvent = line.slice(6).trim();
        } else if (line.startsWith('data:')) {
          dataLines.push(line.slice(5));
        }
      }
    }
    flush();
    handlers.onDone();
  } catch (error) {
    if (error instanceof DOMException && error.name === 'AbortError') {
      handlers.onDone();
    } else {
      handlers.onError(error);
    }
  }
}
