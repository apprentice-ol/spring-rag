import { reactive } from 'vue';

import { getRegistry } from '#/api/rag/agentRegistry';

export interface MetricKnow {
  label: string;
  stage: string;
  dir: string;
  desc: string;
  judge: (mean: number) => string;
}

export const METRIC_KNOWLEDGE: Record<string, MetricKnow> = {
  answer_correctness: {
    desc: '生成答案与黄金答案在关键事实/数字/实体上的一致程度（LLM-as-judge，0~1）。',
    dir: '越高越好',
    judge: (m) => {
      if (m >= 0.8) {
        return '当前值优秀：关键事实与黄金答案基本一致。';
      }
      if (m >= 0.5) {
        return '当前值一般：部分关键事实缺失或表述有偏差。';
      }
      return '当前值偏低：答案与黄金答案事实层面存在明显分歧。';
    },
    label: '答案正确性',
    stage: '答案质量',
  },
  answer_faithfulness: {
    desc: '生成答案是否严格基于检索上下文、未编造上下文外事实（LLM-as-judge，0~1）。',
    dir: '越高越好',
    judge: (m) => {
      if (m >= 0.8) {
        return '当前值优秀：答案忠于检索上下文，无明显编造。';
      }
      if (m >= 0.5) {
        return '当前值一般：存在少量上下文外推断或幻觉。';
      }
      return '当前值偏低：答案大量依赖上下文外信息。';
    },
    label: '答案忠实度',
    stage: '答案质量',
  },
  context_precision: {
    desc: '推送给 LLM 的上下文里，有多少篇是黄金文档。分母是上下文里实际出现的文档数（动态），不是 k —— 衡量「喂给模型的资料干不干净」，1.0 表示上下文里只有黄金文档、没有干扰。',
    dir: '越高越好',
    judge: (m) => {
      if (m >= 0.99) {
        return '当前值优秀：上下文里的文档几乎全是黄金文档，没有干扰。';
      }
      if (m >= 0.8) {
        return '当前值良好：偶有无关文档混入上下文，可收紧 Rerank 阈值或减小 contextTopK。';
      }
      return '当前值偏低：上下文里混入了较多无关文档，会稀释模型注意力，优先查 Rerank 阈值与上下文条数。';
    },
    label: '上下文精确率 Context Precision',
    stage: '精排环节',
  },
  context_recall: {
    desc: '黄金文档里有多少篇真的进了最后推送给 LLM 的上下文（文档级去重后计数）。与召回率@k 之差即为经过 contextTopK 裁剪与合并后的损耗，是调 contextTopK 的直接依据。',
    dir: '越高越好',
    judge: (m) => {
      if (m >= 0.95) {
        return '当前值优秀：黄金文档基本都进了上下文。';
      }
      if (m >= 0.8) {
        return '当前值良好：个别题的支持文档没进上下文，可调大 contextTopK。';
      }
      return '当前值偏低：支持文档常被挡在上下文之外，优先查 contextTopK 与精排阈值。';
    },
    label: '上下文召回 Context Recall',
    stage: '精排环节',
  },
  mrr: {
    desc: '第一个正确文档出现位置的倒数，再取平均。1.0 表示全部题目首位即命中正确文档。',
    dir: '越高越好',
    judge: (m) => {
      if (m >= 0.95) {
        return '当前值优秀：正确文档几乎都在第 1 位。';
      }
      if (m >= 0.7) {
        return '当前值良好：多数首位命中，个别题正确文档靠后，可调 Rerank 力度。';
      }
      return '当前值偏低：正确文档常排在后面，优先调精排环节。';
    },
    label: '平均倒数排名 MRR',
    stage: '排序环节',
  },
  ndcg_at: {
    desc: '按位置加权（排名越靠前权重越大）的相关性总和，与理想排序的比值。整体排序质量的综合评价。',
    dir: '越高越好',
    judge: (m) => {
      if (m >= 0.95) {
        return '当前值优秀：排序质量接近理想。';
      }
      if (m >= 0.7) {
        return '当前值良好：排序基本合理，个别位置需要优化。';
      }
      return '当前值偏低：排序整体欠佳，与 Precision@k 一起看定位问题。';
    },
    label: '归一化折损累计增益 nDCG@k',
    stage: '排序环节',
  },
  precision_at: {
    desc: '前 k 条结果中期望文档的占比（分母固定为 k）。衡量结果的「纯度」—— 混入的无关文档越多越低。',
    dir: '越高越好',
    judge: (m) => {
      if (m >= 0.6) {
        return '当前值优秀：前 k 条几乎全是期望文档。';
      }
      if (m >= 0.3) {
        return '当前值一般：前 k 条混入了不少语义相近的干扰文档。';
      }
      return '当前值偏低：检索结果宽泛、排序不够精准，是 Rerank / 阈值 / RRF 权重调优的主要对象。';
    },
    label: '精确率 Precision@k',
    stage: '排序环节',
  },
  recall_at: {
    desc: '期望文档在前 k 条检索结果中被命中的比例（文档级去重后计算）。能否把相关文档「捞回来」是 RAG 的下限指标 —— 漏检的文档答案必错，该项直接归零。',
    dir: '越高越好',
    judge: (m) => {
      if (m >= 0.95) {
        return '当前值优秀：支持文档几乎全部被召回，检索无遗漏。';
      }
      if (m >= 0.8) {
        return '当前值良好：少量题漏检，可调大 recallBudget / 降低相似度阈值。';
      }
      return '当前值偏低：存在系统性漏检，优先查分块粒度与多通道召回参数。';
    },
    label: '召回率 Recall@k',
    stage: '检索环节',
  },
};

export function metricKey(name: string): string {
  return name.replace(/_\d+$/, '');
}

const METRIC_CN: Record<string, string> = {
  answer_correctness: '答案正确性',
  answer_faithfulness: '答案忠实度',
  context_precision: '上下文精确率',
  context_recall: '上下文召回',
  mrr: 'MRR',
  ndcg_at: 'nDCG',
  precision_at: '精确率',
  recall_at: '召回率',
};

export function metricLabel(name: string): string {
  const base = metricKey(name);
  const cn = METRIC_CN[base];
  if (!cn) {
    return name;
  }
  if (base === 'mrr') {
    return cn;
  }
  const m = name.match(/_(\d+)$/);
  if (m && m[1]) {
    return `${cn}@${m[1]}`;
  }
  return cn;
}

export function isRetrievalMetric(name: string): boolean {
  return metricKey(name) === 'recall_at';
}

export function metricStage(name: string): {
  cls: 'stage-answer' | 'stage-ret' | 'stage-sort';
  label: string;
} {
  const base = metricKey(name);
  if (base === 'recall_at') {
    return { cls: 'stage-ret', label: '检索' };
  }
  if (base === 'answer_correctness' || base === 'answer_faithfulness') {
    return { cls: 'stage-answer', label: '答案质量' };
  }
  return { cls: 'stage-sort', label: '精排' };
}

export function scoreTone(mean: number): 'bad' | 'good' | 'mid' {
  if (mean >= 0.8) {
    return 'good';
  }
  if (mean >= 0.5) {
    return 'mid';
  }
  return 'bad';
}

export function fmtScore(v: unknown): string {
  if (v == null) {
    return '-';
  }
  const n = Number(v);
  if (Number.isFinite(n)) {
    return n.toFixed(4);
  }
  return String(v);
}

export function hasDistribution(
  m: null | { max?: unknown; median?: unknown; min?: unknown },
): boolean {
  if (!m) {
    return false;
  }
  return m.median != null || m.min != null || m.max != null;
}

export function parseDocIds(json: null | string): string[] {
  if (!json) {
    return [];
  }
  try {
    return JSON.parse(json) as string[];
  } catch {
    return [];
  }
}

export function parseDetail(json: null | string): null | {
  expectedCount?: number;
  expectedDocIds?: string[];
  expectedDocNames?: string[];
  hitCount?: number;
  retrievedCount?: number;
} {
  if (!json) {
    return null;
  }
  try {
    return JSON.parse(json) as {
      expectedCount?: number;
      expectedDocIds?: string[];
      expectedDocNames?: string[];
      hitCount?: number;
      retrievedCount?: number;
    };
  } catch {
    return null;
  }
}

const STATUS_TEXT_MAP: Record<string, string> = {
  DONE: '完成',
  FAILED: '失败',
  PENDING: '等待',
  RUNNING: '运行中',
};

export function statusText(s: string): string {
  return STATUS_TEXT_MAP[s] || s;
}

export const SOURCE_LABEL: Record<string, string> = {
  builtin: '人工构造',
  feedback: 'badcase 回流',
  liverag: 'LiveRAG 自动导入',
};

export type AggregateMetricsMap = Record<
  string,
  { count: number; max: number; mean: number; median: number; min: number }
>;

export function parseAggregate(
  run: null | { aggregateMetrics?: null | string },
): AggregateMetricsMap | null {
  if (!run?.aggregateMetrics) {
    return null;
  }
  try {
    return JSON.parse(run.aggregateMetrics) as AggregateMetricsMap;
  } catch {
    return null;
  }
}

export interface RunParams {
  topK?: number;
  threshold?: number;
  recallBudget?: number;
  candidateLimit?: number;
  contextTopK?: number;
  rewrite?: boolean;
  answerEval?: boolean;
  perQuestion?: boolean;
  note?: string;
}

export function parseParamSnapshot(
  run: null | { paramSnapshot?: null | string },
): null | RunParams {
  if (!run?.paramSnapshot) {
    return null;
  }
  try {
    return JSON.parse(run.paramSnapshot) as RunParams;
  } catch {
    return null;
  }
}

export const CATEGORY_DESC: Array<{ desc: string; key: string }> = [
  {
    desc: '事实型 — 询问具体事实（人/地/时间/数量等确定信息）',
    key: 'factoid',
  },
  { desc: '列表型 — 需列举多个答案项', key: 'list' },
  { desc: '是非型 — 是或否的判断', key: 'yes/no' },
  { desc: '定义型 — 概念的定义/含义', key: 'definition' },
  { desc: '解释型 — 原理/原因/机制的解释', key: 'explanation' },
  { desc: '对比型 — 两者或多者比较异同', key: 'comparison' },
  { desc: '多面型 — 涉及多个方面的综合问题', key: 'multi-aspect' },
];

export const CATEGORY_LABEL: Record<string, string> = {
  comparison: '对比型',
  definition: '定义型',
  explanation: '解释型',
  factoid: '事实型',
  list: '列表型',
  'multi-aspect': '多面型',
  'yes/no': '是非型',
};

export function categoryLabel(v: null | string | undefined): string {
  if (!v) {
    return '-';
  }
  return CATEGORY_LABEL[v] ?? v;
}

export interface ParadigmOption {
  desc: string;
  label: string;
  value: string;
}

export const PARADIGMS = reactive<ParadigmOption[]>([
  {
    desc: '知识问答：归一化 → 意图识别 → 路由 → 问题重写 → 多通道检索（向量 + BM25 → RRF → 精排）→ 充分性判定（命中不足则扩词重查，最多 3 轮）→ 终态。单次检索轴，速度最快，评测基线。',
    label: 'Knowledge',
    value: 'knowledge',
  },
  {
    desc: '三阶段排查：定位（查日志/查文档）→ 纠正（生成报文/调整）→ 校验。槽位不全时先追问挂起，阶段间可 replan；不进检索链，直答交付。',
    label: '运维诊断',
    value: 'ops_diagnose',
  },
  {
    desc: '同一段查询理解链，之后交给模型自主循环：think（产出工具调用 JSON）→ act（执行检索）→ decide（还有调用就继续，否则收尾）。跨轮命中累积，轮次有硬上限。',
    label: 'ReAct Loop',
    value: 'react_loop',
  },
]);

const LEGACY_PARADIGM_LABELS: Record<string, string> = {
  crag: 'CRAG',
  naive: 'Naive',
  plan_execute: 'Plan-Execute',
  react: 'ReAct',
  self_rag: 'Self-RAG',
};

export function activeParadigms(): ParadigmOption[] {
  return PARADIGMS;
}

export const AUTO_PARADIGM: ParadigmOption = {
  desc: '意图识别自动路由：报错/日志类进运维诊断，其余走知识检索（推荐默认）',
  label: 'Auto',
  value: '',
};

export function chatParadigmOptions(): ParadigmOption[] {
  return [AUTO_PARADIGM, ...activeParadigms()];
}

export async function refreshParadigms(): Promise<void> {
  try {
    const data = await getRegistry();
    const agents = data?.agents;
    if (Array.isArray(agents) && agents.length > 0) {
      const fresh = agents.map((a) => ({
        desc: a.description || '',
        label: a.label || a.type,
        value: a.type,
      }));
      PARADIGMS.splice(0, PARADIGMS.length, ...fresh);
    }
  } catch {
    // 后端未就绪时保留静态默认
  }
}

export function paradigmLabel(v: null | string | undefined): string {
  if (!v) {
    return '-';
  }
  const found = PARADIGMS.find((p) => p.value === v);
  if (found) {
    return found.label;
  }
  return LEGACY_PARADIGM_LABELS[v] ?? v;
}
