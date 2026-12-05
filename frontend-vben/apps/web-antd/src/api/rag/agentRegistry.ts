import { requestClient } from '#/api/request';

export interface SlotView {
  name: string;
  required: boolean;
  question: string;
  hint: null | string;
}

export interface StageView {
  name: string;
  nodeKind: string;
  systemPromptKey: null | string;
  tools: string[];
  maxSteps: number;
  guard: boolean;
  conditional: boolean;
  errorPolicy: null | string;
  targetAgentId: null | string;
}

export interface PolicyView {
  replan: boolean;
  maxAdjustRetries: number;
  maxLlmCalls: number;
  timeoutSeconds: number;
}

export interface AgentView {
  type: string;
  label: string;
  description: string;
  stages: string[];
  tools: string[];
  intentDomain?: string;
  capabilities?: string[];
  workflowId?: string;
  agentPromptKeys?: string[];
  workflowPromptKeys?: string[];
  answerPromptKey?: null | string;
  slotExtractPromptKey?: null | string;
  replanPromptKey?: null | string;
  linkPromptKeys?: string[];
  slots?: SlotView[];
  stageDetails?: StageView[];
  policy?: PolicyView;
}

export interface RegistryView {
  defaultAgent: string;
  agents: AgentView[];
}

export async function getRegistry(): Promise<RegistryView> {
  return requestClient.get<RegistryView>('/agent/registry');
}
