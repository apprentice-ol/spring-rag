<script setup lang="ts">
import { ref, computed, onMounted, onUnmounted } from 'vue'
import { useRouter } from 'vue-router'
import { ReloadOutlined, EyeOutlined } from '@ant-design/icons-vue'
import { message } from 'ant-design-vue'
import { listRuns, retryRun, type EvalRun } from '#/api/rag/eval'
import { parseAggregate, fmtScore, statusText, paradigmLabel } from '#/utils/evalShared'
import { RUN_STATUS_COLOR as STATUS_COLOR, fmtTime } from '#/utils/format'
import { extractErrorMessage } from '#/utils/error'
import { useResizableColumns, vResize } from '#/composables/useResizableColumns'
import { useAccess } from '@vben/access'

// 重试是写接口（POST /eval/runs/{id}/retry，EvalController 类级 eval:run:execute）
const { hasAccessByCodes } = useAccess()
const canExecuteRun = computed(() => hasAccessByCodes(['eval:run:execute']))

const props = defineProps<{ datasets: { id: number; name: string }[] }>()
const router = useRouter()

const runs = ref<EvalRun[]>([])
const loading = ref(false)
const filterDataset = ref<number | undefined>(undefined)
const filterStatus = ref<string | undefined>(undefined)

// 运行表分页（受控）：非受控 + 内联对象字面量会被重渲染重建、pageSize 被重置，size 选择器选了立即弹回
const runPageSize = ref(20)
const runPage = ref(1)
const runPagination = computed(() => ({
  current: runPage.value,
  pageSize: runPageSize.value,
  showSizeChanger: true,
  pageSizeOptions: ['10', '20', '50'],
  showTotal: (t: number) => `共 ${t} 条`,
}))
function onRunTableChange(pag: { current?: number; pageSize?: number }) {
  runPage.value = pag.current ?? 1
  runPageSize.value = pag.pageSize ?? 20
}

let pollTimer: number | null = null

const datasetNameMap = computed(() => {
  const m = new Map<number, string>()
  for (const d of props.datasets) m.set(d.id, d.name)
  return m
})

async function load() {
  loading.value = true
  runPage.value = 1
  try {
    runs.value = await listRuns({ datasetId: filterDataset.value, status: filterStatus.value })
  } finally {
    loading.value = false
  }
  schedulePoll()
}

function schedulePoll() {
  const hasRunning = runs.value.some((r) => r.status === 'RUNNING' || r.status === 'PENDING')
  if (hasRunning && !pollTimer) {
    pollTimer = window.setInterval(async () => {
      runs.value = await listRuns({ datasetId: filterDataset.value, status: filterStatus.value })
      if (!runs.value.some((r) => r.status === 'RUNNING' || r.status === 'PENDING') && pollTimer) {
        clearInterval(pollTimer)
        pollTimer = null
      }
    }, 2000)
  } else if (!hasRunning && pollTimer) {
    clearInterval(pollTimer)
    pollTimer = null
  }
}

onMounted(load)
onUnmounted(() => {
  if (pollTimer) clearInterval(pollTimer)
})

// 供父组件在切回本 tab 时刷新（tab 面板保活不会重新挂载，别处触发的新 run 不刷新就发现不了）
defineExpose({ reload: load })

function openDetail(id: number) {
  // 进入运行详情页（子路由 /admin/eval/runs/{id}，定义在 router/routes/modules/eval.ts）
  router.push('/admin/eval/runs/' + id)
}

async function retry(run: EvalRun) {
  try {
    const { runId } = await retryRun(run.id)
    message.success(`已重新触发运行 #${runId}`)
    await load()
  } catch (e: unknown) {
    message.error(extractErrorMessage(e, '重试失败'))
  }
}

/** 关键指标摘要：MRR + Recall@10 的 mean */
function keyMetrics(run: EvalRun): string {
  const agg = parseAggregate(run)
  if (!agg) return '—'
  const pick = (k: string): string => {
    const row = agg[k]
    if (!row) {
      return '-'
    }
    return fmtScore(row.mean)
  }
  return `MRR ${pick('mrr')} · R@10 ${pick('recall_at_10')}`
}

const tableData = computed(() =>
  runs.value.map((r) => ({
    ...r,
    datasetName: datasetNameMap.value.get(r.datasetId) || '#' + r.datasetId,
    keyMetrics: keyMetrics(r),
  })),
)

const columns = useResizableColumns([
  { title: '运行', dataIndex: 'id', key: 'id', width: 80 },
  { title: '状态', dataIndex: 'status', key: 'status', width: 90 },
  { title: '数据集', dataIndex: 'datasetName', key: 'datasetName', width: 150, ellipsis: true },
  // 130：范式标签最长是「运维诊断」/「ReAct Loop」，110 的框宽会把标签挤到与相邻列贴边
  { title: '范式', dataIndex: 'paradigm', key: 'paradigm', width: 130, ellipsis: true },
  { title: '进度', dataIndex: 'done', key: 'done', width: 90 },
  { title: '关键指标', dataIndex: 'keyMetrics', key: 'keyMetrics', ellipsis: true },
  { title: '时间', dataIndex: 'finishedAt', key: 'finishedAt', width: 160 },
  { title: '操作', key: 'action', width: 100, fixed: 'right' as const },
])
</script>

<template>
  <div class="eval-run-tab">
    <!-- 筛选卡：数据集 / 状态 -->
    <div class="filter-card">
      <div class="filter-row">
        <div class="filter-item">
          <span class="filter-label">数据集</span>
          <a-select
            v-model:value="filterDataset"
            placeholder="全部"
            allow-clear
            class="w-md"
            @change="load"
          >
            <a-select-option v-for="d in datasets" :key="d.id" :value="d.id">{{ d.name }}</a-select-option>
          </a-select>
        </div>
        <div class="filter-item">
          <span class="filter-label">状态</span>
          <a-select
            v-model:value="filterStatus"
            placeholder="全部"
            allow-clear
            class="w-sm"
            @change="load"
          >
            <a-select-option value="DONE">完成</a-select-option>
            <a-select-option value="RUNNING">运行中</a-select-option>
            <a-select-option value="FAILED">失败</a-select-option>
          </a-select>
        </div>
        <div class="filter-actions">
          <a-button type="primary" @click="load">查询</a-button>
        </div>
      </div>
    </div>

    <!-- 表格卡：工具栏 + 运行列表 -->
    <div class="table-card">
      <div class="table-toolbar">
        <span class="toolbar-hint">共 {{ runs.length }} 条运行记录 · 有运行中任务时每 2 秒自动刷新</span>
        <div class="toolbar-right">
          <a-button type="text" size="small" title="刷新" @click="load">
            <template #icon><ReloadOutlined /></template>
          </a-button>
        </div>
      </div>

      <a-table
        :data-source="tableData"
        :columns="columns"
        :loading="loading"
        :pagination="runPagination"
        @change="onRunTableChange"
        size="middle"
        row-key="id"
        :scroll="{ x: 1010 }"
      >
        <template #headerCell="{ column }">
          <span v-if="typeof column.title === 'string' && !column.sorter" class="th-cell" v-resize:[column.key]="columns">{{ column.title }}</span>
        </template>
        <template #bodyCell="{ column, record }">
          <template v-if="column.key === 'id'">
            <a class="run-id" @click="openDetail(record.id)">#{{ record.id }}</a>
          </template>
          <template v-else-if="column.key === 'status'">
            <a-tag :color="STATUS_COLOR[record.status] || 'default'">{{ statusText(record.status) }}</a-tag>
          </template>
          <template v-else-if="column.key === 'paradigm'">
            <a-tag v-if="record.paradigm" color="purple">{{ paradigmLabel(record.paradigm) }}</a-tag>
            <span v-else class="muted">-</span>
          </template>
          <template v-else-if="column.key === 'done'">
            <span class="num">{{ record.done }}/{{ record.total ?? '—' }}</span>
          </template>
          <template v-else-if="column.key === 'keyMetrics'">
            <span class="num key-metrics">{{ record.keyMetrics }}</span>
          </template>
          <template v-else-if="column.key === 'finishedAt'">
            <span class="num">{{ fmtTime(record.finishedAt || record.startedAt) }}</span>
          </template>
          <template v-else-if="column.key === 'action'">
            <a-button type="link" size="small" @click="openDetail(record.id)">
              <template #icon><EyeOutlined /></template>详情
            </a-button>
            <a-button v-if="canExecuteRun && record.status === 'FAILED'" type="link" size="small" @click="retry(record as EvalRun)">
              <template #icon><ReloadOutlined /></template>重试
            </a-button>
          </template>
        </template>
      </a-table>
    </div>
  </div>
</template>

<style scoped>
.eval-run-tab {
  display: flex;
  flex-direction: column;
}
/* 分页外边距全站统一（style.css），此处不再覆盖 */
.run-id {
  color: var(--color-primary);
  font-weight: 600;
  cursor: pointer;
  font-family: var(--font-display);
}
.run-id:hover {
  text-decoration: underline;
}
.muted {
  color: var(--color-ink-tertiary);
}
.key-metrics {
  font-size: 12.5px;
}
</style>
