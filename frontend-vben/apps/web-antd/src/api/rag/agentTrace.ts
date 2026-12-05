import type { AgentStepDetail, AgentTrace } from './chat';

import { requestClient } from '#/api/request';

export interface AgentTraceStep {
  stepIndex: number;
  action: string;
  thought: string;
  inputSummary: string;
  outputSummary: string;
  latencyMs: number;
  detail?: AgentStepDetail;
}

export interface AgentTraceRecord {
  id: number;
  conversationId: null | string;
  messageId: null | number;
  traceId: null | string;
  paradigm: string;
  workflowId?: null | string;
  promptHash?: null | string;
  question: null | string;
  steps: null | string;
  llmCallCount: null | number;
  totalLatencyMs: null | number;
  createTime: string;
}

export interface AgentTracePage {
  total: number;
  records: AgentTraceRecord[];
}

export interface AgentTraceStat {
  paradigm: string;
  cnt: number;
  avg_steps: number;
}

export function parseSteps(s: null | string): AgentTraceStep[] {
  if (!s) {
    return [];
  }
  try {
    return JSON.parse(s) as AgentTraceStep[];
  } catch {
    return [];
  }
}

export function toAgentTrace(rec: AgentTraceRecord): AgentTrace {
  return {
    llmCallCount: rec.llmCallCount ?? 0,
    paradigm: rec.paradigm,
    promptHash: rec.promptHash ?? null,
    startTimeMs: 0,
    steps: parseSteps(rec.steps),
    totalLatencyMs: rec.totalLatencyMs ?? undefined,
    workflowId: rec.workflowId ?? null,
  };
}

export async function getAgentTraceByMessage(
  messageId: number,
): Promise<AgentTraceRecord | null> {
  return requestClient.get<AgentTraceRecord | null>(
    '/agent/traces/by-message',
    { params: { messageId } },
  );
}

export async function listAgentTraces(opts: {
  keyword?: string;
  page?: number;
  paradigm?: string;
  size?: number;
}): Promise<AgentTracePage> {
  return requestClient.get<AgentTracePage>('/agent/traces', { params: opts });
}

export async function getAgentTrace(id: number): Promise<AgentTraceRecord> {
  return requestClient.get<AgentTraceRecord>(`/agent/traces/${id}`);
}

export async function agentTraceStats(): Promise<AgentTraceStat[]> {
  return requestClient.get<AgentTraceStat[]>('/agent/traces/stats');
}
