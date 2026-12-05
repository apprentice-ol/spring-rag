import type {
  AgentTrace,
  Citation,
  ClarifyEvent,
  ConversationItem,
} from '#/api/rag/chat';

import { ref } from 'vue';

import { useAccessStore } from '@vben/stores';

import { feedbackFlags } from '#/api/rag/badcase';
import {
  deleteConversation,
  getMessages,
  listConversations,
} from '#/api/rag/chat';

export interface Msg {
  role: 'assistant' | 'user';
  content: string;
  streaming?: boolean;
  id?: number;
  traceId?: string;
  ts?: number;
  trace?: AgentTrace;
  citations?: Citation[];
  clarify?: ClarifyEvent;
  feedbackId?: number;
}

export const conversations = ref<ConversationItem[]>([]);
export const activeId = ref('');
export const messages = ref<Msg[]>([]);
export const conversationTotal = ref(0);
const convPageSize = 20;
let convPage = 1;

export function genId(): string {
  if (
    typeof crypto !== 'undefined' &&
    typeof crypto.randomUUID === 'function'
  ) {
    return crypto.randomUUID();
  }
  return 'xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx'.replace(/[xy]/g, (c) => {
    const r = Math.trunc(Math.random() * 16);
    if (c === 'x') {
      return r.toString(16);
    }
    return ((r & 0x3) | 0x8).toString(16);
  });
}

const ACTIVE_KEY = 'rag_active_conv';

/** 初始化：恢复上次会话并加载列表（仅在聊天页挂载时调用） */
export async function initChatState(): Promise<void> {
  const remembered = localStorage.getItem(ACTIVE_KEY) || '';
  await loadConversations();
  // 记住的 id 可能是没发过消息的新对话、已删除的会话或同一浏览器另一账号的会话，
  // 直接用它拉消息会被接口判 404 并由拦截器弹错，必须先核对本账号会话列表
  if (
    remembered &&
    conversations.value.some((c) => c.conversationId === remembered)
  ) {
    await selectConversation(remembered);
  } else if (conversations.value.length > 0) {
    const first = conversations.value[0];
    if (first) {
      await selectConversation(first.conversationId);
    }
  } else {
    activeId.value = '';
    messages.value = [];
    localStorage.removeItem(ACTIVE_KEY);
  }
}

export const hasEarlierMessages = ref(false);

function toMsg(m: {
  citations?: null | string;
  clarify?: null | string;
  content: string;
  createdAt: string;
  id: number;
  role: 'assistant' | 'user';
  traceId?: null | string;
}): Msg {
  let citations: Citation[] | undefined;
  if (m.citations) {
    try {
      citations = JSON.parse(m.citations) as Citation[];
    } catch {
      // 损坏的引用 JSON 忽略
    }
  }
  let clarify: ClarifyEvent | undefined;
  if (m.clarify) {
    try {
      clarify = JSON.parse(m.clarify) as ClarifyEvent;
    } catch {
      // 损坏的卡片 JSON 忽略
    }
  }
  let ts: number | undefined;
  if (m.createdAt) {
    ts = new Date(m.createdAt).getTime();
  }
  return {
    citations,
    clarify,
    content: m.content,
    id: m.id,
    role: m.role,
    traceId: m.traceId || undefined,
    ts,
  };
}

async function backfillFeedback(msgs: Msg[]): Promise<void> {
  const accessStore = useAccessStore();
  const canQueryFeedback =
    accessStore.accessCodes.includes('chat:feedback:submit') ||
    accessStore.accessCodes.includes('eval:badcase:manage');
  if (!canQueryFeedback) {
    return;
  }
  const ids: number[] = [];
  for (const m of msgs) {
    if (m.role === 'assistant' && m.id != null) {
      ids.push(m.id);
    }
  }
  if (ids.length === 0) {
    return;
  }
  try {
    const flags = await feedbackFlags(ids);
    for (const m of msgs) {
      if (m.id != null) {
        const hit = flags[String(m.id)];
        if (hit) {
          m.feedbackId = hit;
        }
      }
    }
  } catch {
    // 标记回填失败不影响聊天
  }
}

async function loadMessages(convId: string): Promise<void> {
  try {
    const msgs = await getMessages(convId);
    messages.value = msgs.map((item) => toMsg(item));
    await backfillFeedback(messages.value);
    hasEarlierMessages.value = msgs.length >= 50;
  } catch {
    messages.value = [];
    hasEarlierMessages.value = false;
  }
}

export async function loadEarlierMessages(): Promise<boolean> {
  const oldestId = messages.value.find((m) => m.id != null)?.id;
  if (!activeId.value || oldestId == null) {
    return false;
  }
  try {
    const earlier = await getMessages(activeId.value, oldestId);
    if (earlier.length > 0) {
      const earlierMsgs = earlier.map((item) => toMsg(item));
      await backfillFeedback(earlierMsgs);
      messages.value = [...earlierMsgs, ...messages.value];
    }
    hasEarlierMessages.value = earlier.length >= 50;
    return earlier.length > 0;
  } catch {
    return false;
  }
}

export async function loadConversations(): Promise<void> {
  try {
    const page = await listConversations(1, convPageSize);
    conversations.value = page.records;
    conversationTotal.value = page.total;
    convPage = 1;
  } catch {
    conversations.value = [];
    conversationTotal.value = 0;
  }
}

export async function loadMoreConversations(): Promise<boolean> {
  if (conversations.value.length >= conversationTotal.value) {
    return false;
  }
  try {
    const page = await listConversations(convPage + 1, convPageSize);
    convPage += 1;
    conversations.value = [...conversations.value, ...page.records];
    conversationTotal.value = page.total;
    return page.records.length > 0;
  } catch {
    return false;
  }
}

export async function selectConversation(convId: string): Promise<void> {
  activeId.value = convId;
  localStorage.setItem(ACTIVE_KEY, convId);
  await loadMessages(convId);
}

export function newConversation(): void {
  activeId.value = genId();
  localStorage.removeItem(ACTIVE_KEY);
  messages.value = [];
  void loadConversations();
}

export async function removeConversation(convId: string): Promise<void> {
  try {
    await deleteConversation(convId);
  } catch {
    // 忽略删除异常
  }
  if (activeId.value === convId) {
    activeId.value = '';
    messages.value = [];
    const next = conversations.value.find((c) => c.conversationId !== convId);
    if (next) {
      await selectConversation(next.conversationId);
    } else {
      activeId.value = genId();
      localStorage.removeItem(ACTIVE_KEY);
    }
  }
  await loadConversations();
}

export function currentTitle(): string {
  if (!activeId.value) {
    return '新对话';
  }
  const found = conversations.value.find(
    (c) => c.conversationId === activeId.value,
  );
  return found?.title || '新对话';
}
