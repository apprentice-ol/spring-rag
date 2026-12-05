import type { AgentStep, StepMeta } from '#/api/rag/chat';

export type { StepMeta };

export type StepKind =
  | 'condition'
  | 'fail'
  | 'human'
  | 'llm'
  | 'parallel'
  | 'plain'
  | 'sub'
  | 'tool';

const KIND_BY_NODE_TYPE: Record<string, StepKind> = {
  CONDITION: 'condition',
  HUMAN: 'human',
  LLM: 'llm',
  PARALLEL: 'parallel',
  SUB_WORKFLOW: 'sub',
  TOOL: 'tool',
};

const KIND_LABELS: Record<StepKind, string> = {
  condition: '条件',
  fail: '失败',
  human: '人工',
  llm: 'LLM',
  parallel: '并行',
  plain: '',
  sub: '子流程',
  tool: '工具',
};

export function kindLabel(kind: StepKind): string {
  return KIND_LABELS[kind] ?? '';
}

const LEGACY_KIND: Record<string, StepKind> = {
  answer: 'llm',
  ask_user: 'human',
  auto_gate: 'condition',
  chitchat: 'llm',
  classify: 'llm',
  conclude: 'llm',
  escalate_node: 'human',
  retrieve: 'tool',
  rewrite: 'llm',
  route: 'condition',
  slots_gate: 'condition',
  slots_regate: 'condition',
};

const NODE_KINDS: Record<string, StepKind> = {
  answer: 'llm',
  kb_classify: 'llm',
  kb_critique: 'condition',
  kb_done: 'plain',
  kb_normalize: 'plain',
  kb_retrieve: 'tool',
  kb_rewrite: 'llm',
  kb_route: 'condition',
  kb_route_gate: 'condition',
  kb_shortcircuit: 'condition',
};

export function metaOf(step: AgentStep): null | StepMeta {
  const detail = step.detail as StepMeta | undefined;
  if (
    detail &&
    typeof detail === 'object' &&
    ('nodeType' in detail || 'slotWrites' in detail || 'toolCall' in detail)
  ) {
    return detail;
  }
  return null;
}

export function kindOf(step: AgentStep): StepKind {
  const meta = metaOf(step);
  if (meta?.status === 'FAILED' || meta?.error) {
    return 'fail';
  }
  if (meta?.nodeType) {
    const mapped = KIND_BY_NODE_TYPE[meta.nodeType];
    if (mapped) {
      return mapped;
    }
    if ((meta.promptTokens ?? 0) + (meta.completionTokens ?? 0) > 0) {
      return 'llm';
    }
  }
  const declared = NODE_KINDS[step.action];
  if (declared) {
    return declared;
  }
  if (/_think$/.test(step.action) || /^replan/.test(step.action)) {
    return 'llm';
  }
  if (/_act$/.test(step.action) || step.action === 'kb_retrieve') {
    return 'tool';
  }
  if (
    /_decide$/.test(step.action) ||
    /_gate$/.test(step.action) ||
    /_regate$/.test(step.action)
  ) {
    return 'condition';
  }
  return LEGACY_KIND[step.action] ?? 'plain';
}

const NODE_LABELS: Record<string, string> = {
  answer: '生成答案',
  auto_gate: '补全门禁',
  auto_resolve: '自主补全',
  collect_slots: '一次问齐',
  conclude: '结论直答',
  escalate_node: '升级转人工',
  extract_slots: '槽位抽取',
  finish: '汇总',
  grade: '评分',
  inv_act: '定位 · 执行工具',
  inv_decide: '定位 · 是否继续',
  inv_think: '定位 · 推理',
  kb_classify: '意图识别',
  kb_critique: '充分性判定',
  kb_done: '检索完成',
  kb_normalize: '归一化',
  kb_retrieve: '知识检索',
  kb_rewrite: '问题重写',
  kb_route: '路由',
  kb_route_gate: '路由闸门',
  kb_shortcircuit: '短路直答',
  react_act: '执行工具',
  react_decide: '是否继续',
  react_think: '推理',
  replan_1: '阶段评估 Ⅰ',
  replan_2: '阶段评估 Ⅱ',
  rerank: '重排',
  res_act: '报文 · 执行工具',
  res_decide: '报文 · 是否继续',
  res_think: '报文 · 推理',
  retrieve: '检索',
  rewrite: '问题重写',
  slots_gate: '信息门禁',
  slots_regate: '补答再判定',
  think: '推理',
  ver_act: '校验 · 执行工具',
  ver_decide: '校验 · 是否继续',
  ver_think: '校验 · 推理',
};

export function nodeLabel(nodeId: string): string {
  return NODE_LABELS[nodeId] ?? nodeId;
}

const SLOT_LABELS: Record<string, string> = {
  clarify_question: '追问问题',
  critique_reason: '判定理由',
  escalate_reason: '升级原因',
  final_output: '最终输出',
  history: '对话历史',
  inferred_slots: '补全溯源',
  intent: '意图域',
  intent_confidence: '置信度',
  kb_chunks: '检索预览',
  kb_chunks_data: '命中数据',
  llm_calls: 'LLM 调用数',
  missing_count: '缺项数',
  needs_retrieval: '需要检索',
  normalized_query: '归一化查询',
  pending_ask: '待答问题',
  pending_ask_slots: '期望补充',
  replan_note: '修正要求',
  replan_verdict: '裁决',
  rewrite_round: '重写轮次',
  rewritten_query: '改写查询',
  route_target: '路由目标',
  scratchpad: '过程记录',
  slot_extract_raw: '抽槽原文',
  sufficiency: '充分性',
  tool_chunks: '命中累积',
  trace_id: 'traceId',
  user_clarify: '用户补充',
};

export function slotLabel(key: string): string {
  return SLOT_LABELS[key] ?? key;
}

const PHASE_DEFS = [
  {
    key: 'intake',
    label: '入口问齐',
    match:
      /^(extract_slots|slots_gate|auto_resolve|auto_gate|collect_slots|slots_regate)$/,
  },
  { key: 'inv', label: '① 定位', match: /^(inv_|replan_1)/ },
  { key: 'res', label: '② 纠正', match: /^(res_|replan_2)/ },
  { key: 'ver', label: '③ 校验', match: /^(ver_)/ },
  { key: 'terminal', label: '终态', match: /^(escalate_node|conclude)$/ },
  { key: 'react', label: '工具循环', match: /^(react_|kb_)/ },
];

export function isDiagnosisTrace(steps: AgentStep[]): boolean {
  return steps.some((s) =>
    /^(inv_|res_|ver_|extract_slots|collect_slots)/.test(s.action),
  );
}

export function parseToolCall(
  output?: string,
): null | { args: Record<string, unknown>; tool: string } {
  if (typeof output !== 'string' || !output.trimStart().startsWith('{')) {
    return null;
  }
  try {
    const parsed = JSON.parse(output.trim()) as {
      args?: Record<string, unknown>;
      tool?: unknown;
    };
    if (parsed && typeof parsed.tool === 'string') {
      return { args: parsed.args ?? {}, tool: parsed.tool };
    }
  } catch {
    // 非协议输出不参与工具配对
  }
  return null;
}

export function translateDecision(output?: string): null | string {
  if (typeof output !== 'string' || !output.trimStart().startsWith('{')) {
    return null;
  }
  let parsed: Record<string, unknown>;
  try {
    parsed = JSON.parse(output.trim()) as Record<string, unknown>;
  } catch {
    return null;
  }
  if (typeof parsed.answer === 'string' && parsed.answer.trim()) {
    return `给出结论：${parsed.answer}`;
  }
  if (typeof parsed.ask_user === 'string' && parsed.ask_user.trim()) {
    let slots = '';
    if (Array.isArray(parsed.slots) && parsed.slots.length > 0) {
      slots = `（期望补充：${parsed.slots.join('、')}）`;
    }
    return `向用户提问：${parsed.ask_user}${slots}`;
  }
  if (typeof parsed.escalate === 'string' && parsed.escalate.trim()) {
    return `升级人工：${parsed.escalate}`;
  }
  return null;
}

export function hitCountOf(result?: string): null | number {
  if (!result) {
    return null;
  }
  if (/无命中|未检索到/.test(result)) {
    return 0;
  }
  const matched = result.match(/命中\s*(\d+)\s*条/);
  if (matched && matched[1] !== undefined) {
    return Number(matched[1]);
  }
  return null;
}

export function describeWindow(args?: Record<string, unknown>): string {
  let start = '';
  if (args?.start) {
    start = String(args.start).replace('T', ' ').slice(0, 16);
  }
  let end = '';
  if (args?.end) {
    end = String(args.end).replace('T', ' ').slice(0, 16);
  }
  if (start && end) {
    return `${start} ~ ${end}`;
  }
  return start || '不限时间';
}

export function argsLine(args?: Record<string, unknown>): string {
  const pairs = Object.entries(args ?? {})
    .map(([key, value]) => `${key}=${String(value).slice(0, 40)}`)
    .join(', ');
  return `{${pairs}}`;
}

export function clip(text: null | string | undefined, max = 40): string {
  let value = '';
  if (typeof text === 'string') {
    value = text;
  }
  const flat = value
    .replaceAll(/```[a-z]*/gi, ' ')
    .replaceAll('`', '')
    .replaceAll(/\s+/g, ' ')
    .trim();
  if (flat.length > max) {
    return `${flat.slice(0, max)}…`;
  }
  return flat;
}

export interface ChunkRow {
  ref?: number;
  content?: string;
  score?: number;
  originalScore?: number;
  channel?: string;
  docName?: null | string;
  heading?: null | string;
}

export interface TracePhase {
  key: string;
  label: string;
  steps: AgentStep[];
  iterations: number;
  durationMs: number;
  notices: TraceNotice[];
}

export interface TraceNotice {
  kind: 'empty' | 'loop';
  stepIndex: number;
  text: string;
}

export interface TraceToolCall {
  tool: string;
  args: Record<string, unknown>;
  model: string;
  ok: boolean | null;
  error: string;
  result: string;
  hits: null | number;
  thinkIndex: number;
  actIndex: number;
  thinkDurationMs: number;
  durationMs: number;
}

export interface TraceAnalysis {
  phases: TracePhase[];
  toolCalls: TraceToolCall[];
  notices: TraceNotice[];
}

export function analyzeTrace(steps: AgentStep[]): TraceAnalysis {
  const phases = PHASE_DEFS.map((def) => ({
    ...def,
    durationMs: 0,
    iterations: 0,
    notices: [] as TraceNotice[],
    steps: [] as AgentStep[],
  }));
  const phaseOf = (nodeId: string) =>
    phases.find((phase) => phase.match.test(nodeId));

  for (const step of steps) {
    const phase = phaseOf(step.action);
    if (phase) {
      phase.steps.push(step);
      phase.durationMs += step.latencyMs ?? 0;
    }
  }
  for (const phase of phases) {
    phase.iterations = phase.steps.filter((step) =>
      /_think$/.test(step.action),
    ).length;
  }

  const toolCalls: TraceToolCall[] = [];
  for (const [index, step] of steps.entries()) {
    const parsed = parseToolCall(step.outputSummary);
    if (!parsed) {
      continue;
    }
    const act = steps.slice(index + 1).find((next) => /_act$/.test(next.action));
    let actMeta: null | StepMeta = null;
    if (act) {
      actMeta = metaOf(act);
    }
    const call = actMeta?.toolCall;
    const result = act?.outputSummary ?? '';
    let ok: boolean | null = null;
    if (call) {
      ok = call.ok !== false;
    }
    toolCalls.push({
      actIndex: act?.stepIndex ?? -1,
      args: (call?.arguments as Record<string, unknown>) ?? parsed.args ?? {},
      durationMs: act?.latencyMs ?? 0,
      error: call?.error ?? '',
      hits: hitCountOf(result),
      model: metaOf(step)?.model ?? '',
      ok,
      result,
      thinkDurationMs: step.latencyMs ?? 0,
      thinkIndex: step.stepIndex,
      tool: call?.name ?? parsed.tool,
    });
  }

  const notices: TraceNotice[] = [];
  for (const step of steps) {
    const meta = metaOf(step);
    if (meta?.routeDetail && /max_iterations/.test(meta.routeDetail)) {
      notices.push({
        kind: 'loop',
        stepIndex: step.stepIndex,
        text: `${meta.routeDetail}（达到循环治理上限）`,
      });
    }
  }
  for (const call of toolCalls) {
    if (call.tool === 'query_logs' && call.hits === 0) {
      notices.push({
        kind: 'empty',
        stepIndex: call.thinkIndex,
        text: `日志查询无命中：关键字「${String(call.args.keyword ?? call.args.trace_id ?? '')}」（${describeWindow(call.args)}）`,
      });
    }
  }
  for (const phase of phases) {
    const indexes = new Set(phase.steps.map((step) => step.stepIndex));
    phase.notices = notices.filter((notice) => indexes.has(notice.stepIndex));
  }

  return {
    notices,
    phases: phases.filter((phase) => phase.steps.length > 0),
    toolCalls,
  };
}
