<script setup lang="ts">
import type { ObserveCredentials, ObserveLinks } from '#/api/rag/eval';

import { computed, onMounted, ref } from 'vue';

import { useAccess } from '@vben/access';

import {
  CopyOutlined,
  DeploymentUnitOutlined,
  FileSearchOutlined,
  NodeIndexOutlined,
} from '@ant-design/icons-vue';

import {
  ensureObserveLinks,
  getObserveCredentials,
  getObserveLinks,
} from '#/api/rag/eval';
import { copyWithToast } from '#/composables/useClipboard';

/**
 * 链路追踪：跳转 OpenObserve 查看 RAG 全链路 trace / 日志。
 * 账号卡先按 observe:account:view 权限码判定，有权限才请求 /observe/credentials——
 * 避免无权限用户每次进页面都打一发 403；无权限时降级为只读说明。
 */
const { hasAccessByCodes } = useAccess()
const links = ref<ObserveLinks | null>(null)
const loading = ref(true)
const loadError = ref(false)
const creds = ref<ObserveCredentials | null>(null)
const credsDenied = ref(false)
const credsLoading = ref(true)
const pwdVisible = ref(false)

onMounted(async () => {
  void ensureObserveLinks()
  try {
    links.value = await getObserveLinks()
  } catch {
    loadError.value = true
  } finally {
    loading.value = false
  }
  if (!hasAccessByCodes(['observe:account:view'])) {
    credsDenied.value = true
    credsLoading.value = false
    return
  }
  try {
    creds.value = await getObserveCredentials()
  } catch {
    credsDenied.value = true
  } finally {
    credsLoading.value = false
  }
})

const pwdDisplay = computed(() => {
  if (!creds.value) return ''
  if (!pwdVisible.value) return '•••••••••'
  return creds.value.password
})
const pwdToggleText = computed(() => {
  if (pwdVisible.value) return '隐藏'
  return '显示'
})

</script>

<template>
  <div class="trace-page page-scroll">
    <!-- 页头：标题 + 主操作（跳 OpenObserve） -->
    <div class="page-header">
      <div class="page-header-text">
        <span class="eyebrow">Tracing</span>
        <h1 class="page-title">链路追踪</h1>
        <p class="page-desc">查看请求在 RAG 全链路的 trace —— 检索 / 查询改写 / 意图分类 / Rerank / LLM 生成各步骤的 span 与耗时，定位慢环节与异常。</p>
      </div>
      <div class="page-actions">
        <a-button v-if="links" type="primary" :href="links.traceUrl" target="_blank">
          <template #icon><DeploymentUnitOutlined /></template>打开 OpenObserve
        </a-button>
      </div>
    </div>

    <div v-if="loading" class="state"><a-spin /></div>
    <a-alert
      v-else-if="loadError || !links"
      type="error"
      show-icon
      message="无法获取 OpenObserve 配置"
      description="请检查后端 openobserve.web-url 设置后刷新重试。"
    />

    <template v-else>
      <!-- 跳转入口卡：双入口磁贴 -->
      <div class="table-card">
        <div class="table-toolbar"><span class="card-title">跳转入口</span></div>
        <div class="entry-grid">
          <a class="entry-tile" :href="links.traceUrl" target="_blank" rel="noopener">
            <span class="entry-ico"><NodeIndexOutlined /></span>
            <div class="entry-body">
              <div class="entry-name">链路追踪（Traces）</div>
              <div class="entry-desc">按 traceId 查整条调用链，看各步骤耗时与父子 span</div>
            </div>
          </a>
          <a class="entry-tile" :href="links.logUrl" target="_blank" rel="noopener">
            <span class="entry-ico"><FileSearchOutlined /></span>
            <div class="entry-body">
              <div class="entry-name">日志检索（Logs）</div>
              <div class="entry-desc">按 traceId / 关键词反查结构化日志（含步骤、模型、耗时）</div>
            </div>
          </a>
        </div>
      </div>

      <!-- 只读账号卡（单独拉取 /observe/credentials；无权限时降级为只读提示） -->
      <div class="table-card">
        <div class="table-toolbar"><span class="card-title">OpenObserve 查看账号</span></div>
        <div v-if="credsLoading" class="acct-body acct-state"><a-spin size="small" /></div>
        <div v-else-if="credsDenied" class="acct-body">
          <a-alert type="info" show-icon message="当前账号没有查看 OpenObserve 账号的权限，请联系管理员" />
        </div>
        <div v-else-if="creds" class="acct-body">
          <div class="acct-row">
            <span class="acct-label">组织</span>
            <code>{{ creds.org }}</code>
          </div>
          <div class="acct-row">
            <span class="acct-label">账号</span>
            <code>{{ creds.email }}</code>
            <a-button type="text" size="small" class="copy-btn" @click="copyWithToast(creds.email, '账号')">
              <template #icon><CopyOutlined /></template>
            </a-button>
          </div>
          <div class="acct-row">
            <span class="acct-label">密码</span>
            <code>{{ pwdDisplay }}</code>
            <a-button type="link" size="small" @click="pwdVisible = !pwdVisible">{{ pwdToggleText }}</a-button>
            <a-button type="text" size="small" class="copy-btn" :disabled="!pwdVisible" title="先点「显示」再复制" @click="copyWithToast(creds.password, '密码')">
              <template #icon><CopyOutlined /></template>
            </a-button>
          </div>
          <div class="acct-hint">
            打开 OpenObserve 后需要用这里的账号登录（组织选 <code>{{ creds.org }}</code>）。
            <br />注：OO 社区版无只读角色，此账号为 OO 全权账号，仅供查看共享。
          </div>
        </div>
      </div>

      <!-- 使用说明卡 -->
      <div class="table-card">
        <div class="table-toolbar"><span class="card-title">如何根据一次对话查链路？</span></div>
        <div class="tip-body">
          <ol>
            <li>在对话页发起一次问答（日志里每行带 <code>[traceId,spanId]</code>）。</li>
            <li>复制该次问答的 <code>traceId</code>（控制台日志或 OpenObserve 日志里取）。</li>
            <li>打开「链路追踪」，在搜索条件 <code>trace_id = &lt;你的 traceId&gt;</code> 即可看到整条链路。</li>
          </ol>
        </div>
      </div>
    </template>
  </div>
</template>

<style scoped>
/* 卡片统一 12px 节奏（页头自带下边距） */
.trace-page .table-card {
  margin-bottom: 12px;
}
/* 卡片工具栏标题 */
.card-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--color-ink);
}
.state {
  padding: 32px;
  text-align: center;
  font-size: 13px;
  color: var(--color-ink-tertiary);
}
.state.error {
  color: var(--color-danger);
}
.state code {
  background: var(--color-surface-secondary);
  padding: 0 5px;
  border-radius: var(--radius-sm);
  font-size: 12px;
}
/* 跳转入口磁贴 */
.entry-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 12px;
  padding: 16px 20px;
}
.entry-tile {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 16px;
  background: var(--color-surface-secondary);
  border: 1px solid transparent;
  border-radius: var(--radius-md);
  transition: all 0.15s;
}
a.entry-tile {
  color: inherit;
  text-decoration: none;
}
.entry-tile:hover {
  background: var(--color-surface);
  border-color: var(--color-primary);
}
.entry-ico {
  flex-shrink: 0;
  width: 36px;
  height: 36px;
  display: flex;
  align-items: center;
  justify-content: center;
  border-radius: var(--radius-sm);
  background: var(--color-primary-light);
  color: var(--color-primary);
  font-size: 17px;
}
.entry-name {
  font-size: 14px;
  font-weight: 600;
  color: var(--color-ink);
  margin-bottom: 2px;
}
.entry-desc {
  font-size: 12px;
  color: var(--color-ink-tertiary);
  line-height: 1.5;
}
/* 账号卡内容 */
.acct-body {
  padding: 12px 20px 16px;
}
.acct-state {
  text-align: center;
  padding: 20px 20px;
}
.acct-row {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 4px 0;
  font-size: 13px;
}
.acct-label {
  width: 40px;
  color: var(--color-ink-tertiary);
}
.acct-row code {
  background: var(--color-surface-secondary);
  padding: 1px 8px;
  border-radius: var(--radius-sm);
  font-family: var(--font-display);
  color: var(--color-ink);
}
.copy-btn {
  color: var(--color-ink-tertiary);
}
.acct-hint {
  margin-top: 10px;
  padding-top: 10px;
  border-top: 1px dashed var(--color-border-light);
  font-size: 12px;
  color: var(--color-ink-tertiary);
  line-height: 1.7;
}
/* 说明卡内容 */
.tip-body {
  padding: 12px 20px 16px;
}
.tip-body ol {
  margin: 0;
  padding-left: 20px;
  font-size: 13px;
  color: var(--color-ink-secondary);
  line-height: 1.9;
}
.tip-body code {
  background: var(--color-surface-secondary);
  padding: 0 5px;
  border-radius: var(--radius-sm);
  font-size: 12px;
}
@media (max-width: 768px) {
  .entry-grid {
    grid-template-columns: 1fr;
  }
}
</style>
