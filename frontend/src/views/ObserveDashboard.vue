<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import {
  AlertOutlined,
  ClockCircleOutlined,
  CopyOutlined,
  DatabaseOutlined,
  DesktopOutlined,
  ReloadOutlined,
  RobotOutlined,
  ThunderboltOutlined,
} from '@ant-design/icons-vue'
import {
  fetchObserveErrors,
  fetchObserveHealth,
  fetchObserveLlmUsage,
  fetchObserveSlowTraces,
  type ObserveErrorsResponse,
  type ObserveHealthSummary,
  type ObserveHeapPool,
  type ObserveLlmUsageSummary,
  type ObserveSlowTracesResponse,
} from '../api/observe'
import { copyWithToast } from '../composables/useClipboard'

const windowOptions = [
  { label: '近 15 分钟', value: 15 },
  { label: '近 1 小时', value: 60 },
  { label: '近 6 小时', value: 360 },
  { label: '近 24 小时', value: 1440 },
  { label: '近 7 天', value: 10080 },
]

const serviceName = ref('')
const windowMinutes = ref(60)
const minDurationMs = ref(500)
const loading = ref(false)

const health = ref<ObserveHealthSummary | null>(null)
const healthError = ref('')
const llmUsage = ref<ObserveLlmUsageSummary | null>(null)
const llmError = ref('')
const errorsData = ref<ObserveErrorsResponse | null>(null)
const errorsError = ref('')
const slowData = ref<ObserveSlowTracesResponse | null>(null)
const slowError = ref('')

const llmColumns = [
  { title: '模型', dataIndex: 'model', key: 'model', width: 200 },
  { title: '调用数', dataIndex: 'calls', key: 'calls', width: 100, align: 'right' as const },
  { title: '错误率', dataIndex: 'errorRate', key: 'errorRate', width: 96, align: 'right' as const },
  { title: '输入 Token', dataIndex: 'inputTokens', key: 'inputTokens', width: 115, align: 'right' as const },
  { title: '输出 Token', dataIndex: 'outputTokens', key: 'outputTokens', width: 115, align: 'right' as const },
  { title: '总费用', dataIndex: 'totalCost', key: 'totalCost', width: 105, align: 'right' as const },
  { title: 'Avg (ms)', dataIndex: 'avgMs', key: 'avgMs', width: 95, align: 'right' as const },
  { title: 'P95 (ms)', dataIndex: 'p95Ms', key: 'p95Ms', width: 95, align: 'right' as const },
]

const errorColumns = [
  { title: '报错模式', dataIndex: 'pattern', key: 'pattern', ellipsis: true },
  { title: 'Logger', dataIndex: 'logger', key: 'logger', width: 200, ellipsis: true },
  { title: '次数', dataIndex: 'count', key: 'count', width: 80, align: 'right' as const },
  { title: '最近发生', dataIndex: 'latestTime', key: 'latestTime', width: 168 },
  { title: '样本 TraceId', dataIndex: 'sampleTraceId', key: 'sampleTraceId', width: 185 },
]

const slowColumns = [
  { title: '服务', dataIndex: 'serviceName', key: 'serviceName', width: 140, ellipsis: true },
  { title: '操作 / Span', dataIndex: 'operationName', key: 'operationName', width: 220, ellipsis: true },
  { title: '耗时', dataIndex: 'durationMs', key: 'durationMs', width: 105, align: 'right' as const },
  { title: '状态', dataIndex: 'status', key: 'status', width: 92 },
  { title: 'TraceId', dataIndex: 'traceId', key: 'traceId', width: 185 },
  { title: 'DB / SQL 语句', dataIndex: 'dbQueryText', key: 'dbQueryText' },
]

const healthStatusLabel = computed(() => {
  const status = health.value?.status
  if (!status) {
    return 'UNKNOWN'
  }
  return status.toUpperCase()
})

const healthStatusColor = computed(() => {
  const status = healthStatusLabel.value
  if (status === 'HEALTHY') {
    return 'green'
  }
  if (status === 'DEGRADED') {
    return 'orange'
  }
  if (status === 'CRITICAL') {
    return 'red'
  }
  return 'default'
})

const heapPercent = computed(() => {
  const val = health.value?.metrics?.jvm?.heapUsagePercent
  if (typeof val !== 'number' || Number.isNaN(val)) {
    return 0
  }
  return Math.min(100, Math.max(0, Number(val.toFixed(1))))
})

const cpuPercent = computed(() => {
  const val = health.value?.metrics?.cpu?.processUsagePercent
  if (typeof val !== 'number' || Number.isNaN(val)) {
    return 0
  }
  return Math.min(100, Math.max(0, Number(val.toFixed(1))))
})

const hikariPercent = computed(() => {
  const val = health.value?.metrics?.hikari?.usagePercent
  if (typeof val !== 'number' || Number.isNaN(val)) {
    return 0
  }
  return Math.min(100, Math.max(0, Number(val.toFixed(1))))
})

// trace 流数组格式化成「名称 文档数」紧凑文本：原始 JSON 直接渲染可读性差
const traceStreamsText = computed(() => {
  const streams = health.value?.streams?.traces
  if (!Array.isArray(streams) || streams.length === 0) {
    return '—'
  }
  const items = streams.map((stream) => {
    const name = String(stream.name || '—')
    const docCount = Number(stream.docCount || 0)
    return `${name} ${docCount.toLocaleString('en-US')}`
  })
  if (items.length > 3) {
    return `${items.slice(0, 3).join(' · ')} 等 ${items.length} 个`
  }
  return items.join(' · ')
})

interface NormalizedPool {
  name: string
  detail: string
}

const heapPoolList = computed<NormalizedPool[]>(() => {
  const raw = health.value?.metrics?.jvm?.heapPools
  if (!raw) {
    return []
  }
  const result: NormalizedPool[] = []
  if (Array.isArray(raw)) {
    for (const item of raw as ObserveHeapPool[]) {
      const name = String(item.name || item.pool || item.area || 'pool')
      const parts: string[] = []
      if (typeof item.usedMb === 'number') {
        parts.push(`${item.usedMb.toFixed(1)} MB`)
      }
      if (typeof item.maxMb === 'number' && item.maxMb > 0) {
        parts.push(`/ ${item.maxMb.toFixed(1)} MB`)
      }
      if (typeof item.usagePercent === 'number') {
        parts.push(`(${item.usagePercent.toFixed(1)}%)`)
      }
      result.push({ name, detail: parts.join(' ') || '—' })
    }
    return result
  }
  for (const [key, val] of Object.entries(raw)) {
    if (typeof val === 'number') {
      result.push({ name: key, detail: `${val.toFixed(1)} MB` })
    } else if (val && typeof val === 'object') {
      const poolObj = val as ObserveHeapPool
      if (typeof poolObj.usedMb === 'number') {
        result.push({ name: key, detail: `${poolObj.usedMb.toFixed(1)} MB` })
      } else {
        result.push({ name: key, detail: JSON.stringify(val) })
      }
    } else {
      result.push({ name: key, detail: String(val) })
    }
  }
  return result
})

function percentStrokeColor(pct: number): string {
  if (pct >= 85) {
    return '#f93920'
  }
  if (pct >= 70) {
    return '#fbad2d'
  }
  return '#0064fa'
}

function alertTagColor(level: string): string {
  const upper = (level || '').toUpperCase()
  if (upper === 'CRITICAL' || upper === 'ERROR') {
    return 'red'
  }
  if (upper === 'WARNING' || upper === 'WARN' || upper === 'DEGRADED') {
    return 'orange'
  }
  return 'blue'
}

function traceStatusColor(status: string): string {
  const upper = (status || '').toUpperCase()
  if (upper === 'ERROR' || upper === 'FAIL' || upper === 'FAILED') {
    return 'red'
  }
  if (upper === 'OK' || upper === 'UNSET') {
    return 'green'
  }
  return 'default'
}

function fmtInt(val: number | undefined | null): string {
  if (typeof val !== 'number' || Number.isNaN(val)) {
    return '—'
  }
  return Math.round(val).toLocaleString('en-US')
}

function fmtMs(val: number | undefined | null): string {
  if (typeof val !== 'number' || Number.isNaN(val)) {
    return '—'
  }
  return `${val.toFixed(1)} ms`
}

function fmtMb(val: number | undefined | null): string {
  if (typeof val !== 'number' || Number.isNaN(val)) {
    return '—'
  }
  return `${val.toFixed(1)} MB`
}

function fmtPercent(val: number | undefined | null): string {
  if (typeof val !== 'number' || Number.isNaN(val)) {
    return '—'
  }
  return `${val.toFixed(2)}%`
}

function fmtCost(val: number | undefined | null): string {
  if (typeof val !== 'number' || Number.isNaN(val)) {
    return '¥0.0000'
  }
  return `¥${val.toFixed(4)}`
}

function extractErrorMsg(reason: unknown): string {
  if (reason instanceof Error && reason.message) {
    return reason.message
  }
  return '接口请求失败'
}

async function loadAll() {
  loading.value = true
  healthError.value = ''
  llmError.value = ''
  errorsError.value = ''
  slowError.value = ''

  const baseParams = {
    serviceName: serviceName.value,
    windowMinutes: windowMinutes.value,
  }

  const [healthRes, llmRes, errRes, slowRes] = await Promise.allSettled([
    fetchObserveHealth(baseParams),
    fetchObserveLlmUsage(baseParams),
    fetchObserveErrors({ ...baseParams, limit: 10 }),
    fetchObserveSlowTraces({ ...baseParams, minDurationMs: minDurationMs.value, limit: 20 }),
  ])

  if (healthRes.status === 'fulfilled') {
    health.value = healthRes.value
    if (healthRes.value.success === false && healthRes.value.error) {
      healthError.value = healthRes.value.error
    }
  } else {
    health.value = null
    healthError.value = extractErrorMsg(healthRes.reason)
  }

  if (llmRes.status === 'fulfilled') {
    llmUsage.value = llmRes.value
    if (llmRes.value.success === false && llmRes.value.error) {
      llmError.value = llmRes.value.error
    }
  } else {
    llmUsage.value = null
    llmError.value = extractErrorMsg(llmRes.reason)
  }

  if (errRes.status === 'fulfilled') {
    errorsData.value = errRes.value
    if (errRes.value.success === false && errRes.value.error) {
      errorsError.value = errRes.value.error
    }
  } else {
    errorsData.value = null
    errorsError.value = extractErrorMsg(errRes.reason)
  }

  if (slowRes.status === 'fulfilled') {
    slowData.value = slowRes.value
    if (slowRes.value.success === false && slowRes.value.error) {
      slowError.value = slowRes.value.error
    }
  } else {
    slowData.value = null
    slowError.value = extractErrorMsg(slowRes.reason)
  }

  loading.value = false
}

onMounted(() => {
  loadAll()
})
</script>

<template>
  <div class="page-scroll observe-page">
    <div class="page-header">
      <div>
        <span class="eyebrow">Observability</span>
        <h1 class="page-title">可观测看板</h1>
        <p class="page-desc">服务健康总览 · JVM / CPU / HikariCP 指标 · LLM 用量与成本 · 报错聚类与慢链路</p>
      </div>
      <div class="page-actions">
        <a-tag :color="healthStatusColor" class="health-status-tag">
          健康状态：{{ healthStatusLabel }}
        </a-tag>
        <a-button type="primary" :loading="loading" @click="loadAll">
          <template #icon><ReloadOutlined /></template>
          刷新
        </a-button>
      </div>
    </div>

    <!-- 顶部筛选栏 -->
    <div class="filter-card">
      <div class="filter-row">
        <div class="filter-item">
          <span class="filter-label">服务名</span>
          <a-input
            v-model:value="serviceName"
            placeholder="留空查询全部服务"
            allow-clear
            class="w-md"
            @pressEnter="loadAll"
          />
        </div>
        <div class="filter-item">
          <span class="filter-label">时间窗</span>
          <a-select
            v-model:value="windowMinutes"
            :options="windowOptions"
            class="w-sm"
            @change="loadAll"
          />
        </div>
        <div class="filter-item">
          <span class="filter-label">慢链路阈值 (ms)</span>
          <a-input-number
            v-model:value="minDurationMs"
            :min="50"
            :max="60000"
            :step="100"
            class="w-xs"
          />
        </div>
        <div class="filter-actions">
          <a-button @click="loadAll">查询</a-button>
        </div>
      </div>
    </div>

    <!-- 健康总览区 -->
    <a-alert
      v-if="healthError"
      type="warning"
      show-icon
      :message="'健康总览查询异常：' + healthError"
      class="section-alert"
    />

    <div
      v-if="health && health.alerts && health.alerts.length > 0"
      class="alerts-card"
    >
      <div class="section-head">
        <span class="section-title"><AlertOutlined /> 活跃告警（{{ health.alerts.length }}）</span>
      </div>
      <div class="alert-list">
        <div
          v-for="(item, idx) in health.alerts"
          :key="idx"
          class="alert-row"
        >
          <a-tag :color="alertTagColor(item.level)">{{ item.level }}</a-tag>
          <span class="alert-metric num">{{ item.metric }}</span>
          <span class="alert-val num">{{ item.value }} / 阈值 {{ item.threshold }}</span>
          <span class="alert-msg">{{ item.message }}</span>
        </div>
      </div>
    </div>

    <!-- 4 张核心指标卡片 -->
    <div class="metric-grid">
      <div class="metric-card">
        <div class="metric-card-head">
          <span class="metric-card-title"><ClockCircleOutlined /> 链路延迟与错误率</span>
          <span class="metric-sub num">样本 {{ fmtInt(health?.traces?.sampleSpans) }}</span>
        </div>
        <div class="latency-row">
          <div class="latency-item">
            <span class="latency-k">P50</span>
            <span class="latency-v num">{{ fmtMs(health?.traces?.p50Ms) }}</span>
          </div>
          <div class="latency-item">
            <span class="latency-k">P95</span>
            <span class="latency-v num">{{ fmtMs(health?.traces?.p95Ms) }}</span>
          </div>
          <div class="latency-item">
            <span class="latency-k">P99</span>
            <span class="latency-v num">{{ fmtMs(health?.traces?.p99Ms) }}</span>
          </div>
        </div>
        <div class="metric-kv-list">
          <div class="metric-kv">
            <span>错误率</span>
            <span class="num">{{ fmtPercent(health?.traces?.errorRate) }}</span>
          </div>
          <div class="metric-kv">
            <span>错误 Span / 错误日志</span>
            <span class="num">{{ fmtInt(health?.traces?.errorSpans) }} / {{ fmtInt(health?.logs?.sampledErrorLogs) }}</span>
          </div>
          <div class="metric-kv">
            <span>最大耗时</span>
            <span class="num">{{ fmtMs(health?.traces?.maxMs) }}</span>
          </div>
        </div>
      </div>

      <div class="metric-card">
        <div class="metric-card-head">
          <span class="metric-card-title"><ThunderboltOutlined /> JVM 堆内存</span>
          <span class="metric-sub num">{{ heapPercent }}%</span>
        </div>
        <a-progress
          :percent="heapPercent"
          :stroke-color="percentStrokeColor(heapPercent)"
          size="small"
        />
        <div class="metric-kv-list">
          <div class="metric-kv">
            <span>已用 / 上限</span>
            <span class="num">{{ fmtMb(health?.metrics?.jvm?.heapUsedMb) }} / {{ fmtMb(health?.metrics?.jvm?.heapMaxMb) }}</span>
          </div>
          <div class="metric-kv">
            <span>非堆已用</span>
            <span class="num">{{ fmtMb(health?.metrics?.jvm?.nonHeapUsedMb) }}</span>
          </div>
        </div>
        <div v-if="heapPoolList.length > 0" class="pool-list">
          <div v-for="pool in heapPoolList" :key="pool.name" class="pool-row">
            <span class="pool-name">{{ pool.name }}</span>
            <span class="pool-val num">{{ pool.detail }}</span>
          </div>
        </div>
      </div>

      <div class="metric-card">
        <div class="metric-card-head">
          <span class="metric-card-title"><DesktopOutlined /> 进程 CPU</span>
          <span class="metric-sub num">{{ cpuPercent }}%</span>
        </div>
        <div class="cpu-center">
          <a-progress
            type="dashboard"
            :percent="cpuPercent"
            :width="108"
            :stroke-color="percentStrokeColor(cpuPercent)"
          />
        </div>
        <div class="metric-kv-list">
          <div class="metric-kv">
            <span>时间窗</span>
            <span class="num">{{ windowMinutes }} min</span>
          </div>
          <div class="metric-kv">
            <span>Trace 流</span>
            <span class="num">{{ traceStreamsText }}</span>
          </div>
        </div>
      </div>

      <div class="metric-card">
        <div class="metric-card-head">
          <span class="metric-card-title"><DatabaseOutlined /> HikariCP 连接池</span>
          <span class="metric-sub num">{{ health?.metrics?.hikari?.pool || 'default' }}</span>
        </div>
        <a-progress
          :percent="hikariPercent"
          :stroke-color="percentStrokeColor(hikariPercent)"
          size="small"
        />
        <div class="metric-kv-list">
          <div class="metric-kv">
            <span>活跃 / 总数 / 最大</span>
            <span class="num">
              {{ fmtInt(health?.metrics?.hikari?.active) }} /
              {{ fmtInt(health?.metrics?.hikari?.total) }} /
              {{ fmtInt(health?.metrics?.hikari?.max) }}
            </span>
          </div>
          <div class="metric-kv">
            <span>等待排队 (Pending)</span>
            <span class="num">{{ fmtInt(health?.metrics?.hikari?.pending) }}</span>
          </div>
          <div class="metric-kv">
            <span>池使用率</span>
            <span class="num">{{ fmtPercent(health?.metrics?.hikari?.usagePercent) }}</span>
          </div>
        </div>
      </div>
    </div>

    <!-- LLM 用量与成本区 -->
    <div class="table-card section-block">
      <div class="table-toolbar">
        <div class="toolbar-left">
          <span class="section-title"><RobotOutlined /> LLM 用量与估算成本</span>
        </div>
        <div v-if="llmUsage" class="llm-summary-pills">
          <span class="summary-pill">
            总调用 <strong class="num">{{ fmtInt(llmUsage.sampledCalls) }}</strong>
          </span>
          <span class="summary-pill">
            错误 <strong class="num">{{ fmtInt(llmUsage.errorCalls) }}</strong>
          </span>
          <span class="summary-pill">
            总 Token <strong class="num">{{ fmtInt(llmUsage.totalTokens) }}</strong>
            <span class="pill-sub num">({{ fmtInt(llmUsage.totalInputTokens) }} in / {{ fmtInt(llmUsage.totalOutputTokens) }} out)</span>
          </span>
          <span class="summary-pill highlight">
            估算费用 <strong class="num">{{ fmtCost(llmUsage.totalCost) }}</strong>
          </span>
        </div>
      </div>

      <a-alert
        v-if="llmError"
        type="warning"
        show-icon
        :message="'LLM 用量查询异常：' + llmError"
        class="inner-alert"
      />

      <a-table
        :columns="llmColumns"
        :data-source="llmUsage?.models || []"
        :loading="loading"
        :pagination="false"
        row-key="model"
        size="small"
        :scroll="{ x: 880 }"
      >
        <template #bodyCell="{ column, record }">
          <template v-if="column.key === 'model'">
            <code class="mono-code">{{ record.model }}</code>
          </template>
          <template v-else-if="column.key === 'calls'">
            <span class="num">{{ fmtInt(record.calls) }}</span>
            <span v-if="record.errorCalls > 0" class="err-sub num"> ({{ record.errorCalls }} err)</span>
          </template>
          <template v-else-if="column.key === 'errorRate'">
            <span class="num">{{ fmtPercent(record.errorRate) }}</span>
          </template>
          <template v-else-if="column.key === 'inputTokens'">
            <span class="num">{{ fmtInt(record.inputTokens) }}</span>
          </template>
          <template v-else-if="column.key === 'outputTokens'">
            <span class="num">{{ fmtInt(record.outputTokens) }}</span>
          </template>
          <template v-else-if="column.key === 'totalCost'">
            <span class="num">{{ fmtCost(record.totalCost) }}</span>
          </template>
          <template v-else-if="column.key === 'avgMs'">
            <span class="num">{{ fmtMs(record.avgMs) }}</span>
          </template>
          <template v-else-if="column.key === 'p95Ms'">
            <span class="num">{{ fmtMs(record.p95Ms) }}</span>
          </template>
        </template>
      </a-table>
    </div>

    <!-- Top 报错模式聚类表 -->
    <div class="table-card section-block">
      <div class="table-toolbar">
        <div class="toolbar-left">
          <span class="section-title">Top 报错模式聚类</span>
          <span v-if="errorsData" class="toolbar-hint num">
            样本错误 {{ fmtInt(errorsData.sampledErrors) }} 条 · 聚类 {{ fmtInt(errorsData.count) }} 类
          </span>
        </div>
      </div>

      <a-alert
        v-if="errorsError"
        type="warning"
        show-icon
        :message="'报错模式查询异常：' + errorsError"
        class="inner-alert"
      />

      <a-table
        :columns="errorColumns"
        :data-source="errorsData?.patterns || []"
        :loading="loading"
        :pagination="false"
        row-key="pattern"
        size="small"
        :scroll="{ x: 900 }"
      >
        <template #bodyCell="{ column, record }">
          <template v-if="column.key === 'pattern'">
            <div class="pattern-cell">
              <div class="pattern-text">{{ record.pattern }}</div>
              <div v-if="record.sampleBody" class="pattern-body">{{ record.sampleBody }}</div>
            </div>
          </template>
          <template v-else-if="column.key === 'logger'">
            <code class="mono-code">{{ record.logger || '—' }}</code>
          </template>
          <template v-else-if="column.key === 'count'">
            <a-tag color="red" class="num">{{ fmtInt(record.count) }}</a-tag>
          </template>
          <template v-else-if="column.key === 'latestTime'">
            <span class="num">{{ record.latestTime || '—' }}</span>
          </template>
          <template v-else-if="column.key === 'sampleTraceId'">
            <div v-if="record.sampleTraceId" class="trace-id-cell">
              <code class="mono-code trace-id-text">{{ record.sampleTraceId }}</code>
              <a-button
                type="text"
                size="small"
                @click="copyWithToast(record.sampleTraceId, 'TraceId')"
              >
                <template #icon><CopyOutlined /></template>
              </a-button>
            </div>
            <span v-else>—</span>
          </template>
        </template>
      </a-table>
    </div>

    <!-- 慢链路 / 慢 SQL 表 -->
    <div class="table-card section-block">
      <div class="table-toolbar">
        <div class="toolbar-left">
          <span class="section-title">慢链路 / 慢 SQL</span>
          <span v-if="slowData" class="toolbar-hint num">
            阈值 >= {{ fmtInt(slowData.minDurationMs) }} ms · 命中 {{ fmtInt(slowData.count) }} 条
          </span>
        </div>
      </div>

      <a-alert
        v-if="slowError"
        type="warning"
        show-icon
        :message="'慢链路查询异常：' + slowError"
        class="inner-alert"
      />

      <a-table
        :columns="slowColumns"
        :data-source="slowData?.slowTraces || []"
        :loading="loading"
        :pagination="false"
        row-key="spanId"
        size="small"
        :scroll="{ x: 1020 }"
      >
        <template #bodyCell="{ column, record }">
          <template v-if="column.key === 'durationMs'">
            <span class="num slow-ms">{{ fmtMs(record.durationMs) }}</span>
          </template>
          <template v-else-if="column.key === 'status'">
            <a-tag :color="traceStatusColor(record.status)">{{ record.status || 'UNSET' }}</a-tag>
          </template>
          <template v-else-if="column.key === 'traceId'">
            <div v-if="record.traceId" class="trace-id-cell">
              <code class="mono-code trace-id-text">{{ record.traceId }}</code>
              <a-button
                type="text"
                size="small"
                @click="copyWithToast(record.traceId, 'TraceId')"
              >
                <template #icon><CopyOutlined /></template>
              </a-button>
            </div>
            <span v-else>—</span>
          </template>
          <template v-else-if="column.key === 'dbQueryText'">
            <pre v-if="record.dbQueryText" class="sql-snippet">{{ record.dbQueryText }}</pre>
            <span v-else class="muted-dash">—</span>
          </template>
        </template>
      </a-table>
    </div>
  </div>
</template>

<style scoped>
.observe-page {
  gap: 12px;
}

.health-status-tag {
  font-family: var(--font-display);
  font-size: 12px;
  font-weight: 600;
  padding: 4px 10px;
  line-height: 20px;
}

.section-alert {
  flex-shrink: 0;
}

.inner-alert {
  margin: 12px 16px 0;
}

.alerts-card {
  background: var(--color-surface);
  border: 1px solid var(--color-border-light);
  border-radius: var(--radius-lg);
  padding: 12px 16px;
  flex-shrink: 0;
}

.section-head {
  margin-bottom: 10px;
}

.section-title {
  font-size: 14px;
  font-weight: 600;
  color: var(--color-ink);
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.alert-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.alert-row {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  padding: 6px 10px;
  border-radius: var(--radius-md);
  background: var(--color-surface-secondary);
  font-size: 12.5px;
}

.alert-metric {
  font-weight: 600;
  color: var(--color-ink);
}

.alert-val {
  color: var(--color-ink-secondary);
}

.alert-msg {
  color: var(--color-ink);
}

.metric-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
  flex-shrink: 0;
}

.metric-card {
  background: var(--color-surface);
  border: 1px solid var(--color-border-light);
  border-radius: var(--radius-lg);
  padding: 14px 16px;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.metric-card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.metric-card-title {
  font-size: 13.5px;
  font-weight: 600;
  color: var(--color-ink);
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.metric-sub {
  font-size: 12px;
  color: var(--color-ink-tertiary);
}

.latency-row {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 8px;
}

.latency-item {
  background: var(--color-surface-secondary);
  border-radius: var(--radius-md);
  padding: 8px 10px;
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.latency-k {
  font-size: 11px;
  color: var(--color-ink-tertiary);
}

.latency-v {
  font-size: 13px;
  font-weight: 600;
  color: var(--color-ink);
}

.metric-kv-list {
  display: flex;
  flex-direction: column;
  gap: 6px;
  font-size: 12.5px;
}

.metric-kv {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  color: var(--color-ink-secondary);
}

.pool-list {
  border-top: 1px solid var(--color-border-light);
  padding-top: 8px;
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.pool-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  font-size: 11.5px;
}

.pool-name {
  color: var(--color-ink-secondary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.pool-val {
  color: var(--color-ink);
  flex-shrink: 0;
}

.cpu-center {
  display: flex;
  justify-content: center;
  padding: 4px 0;
}

.section-block {
  flex: none;
}

.llm-summary-pills {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.summary-pill {
  font-size: 12px;
  color: var(--color-ink-secondary);
  background: var(--color-surface-secondary);
  padding: 3px 10px;
  border-radius: 999px;
}

.summary-pill.highlight {
  background: var(--color-primary-light);
  color: var(--color-primary-dark);
}

.pill-sub {
  margin-left: 4px;
  color: var(--color-ink-tertiary);
}

.mono-code {
  font-family: var(--font-display);
  font-size: 12px;
}

.err-sub {
  color: var(--color-danger);
  font-size: 11.5px;
}

.pattern-cell {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.pattern-text {
  font-weight: 500;
  color: var(--color-ink);
  word-break: break-word;
}

.pattern-body {
  font-family: var(--font-display);
  font-size: 11.5px;
  color: var(--color-ink-secondary);
  background: var(--color-surface-secondary);
  padding: 4px 8px;
  border-radius: var(--radius-sm);
  max-height: 64px;
  overflow: auto;
  white-space: pre-wrap;
  word-break: break-all;
}

.trace-id-cell {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  max-width: 175px;
}

.trace-id-text {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.slow-ms {
  font-weight: 600;
  color: var(--color-warning-ink);
}

.sql-snippet {
  margin: 0;
  font-family: var(--font-display);
  font-size: 11.5px;
  color: var(--color-ink);
  background: var(--color-surface-secondary);
  padding: 4px 8px;
  border-radius: var(--radius-sm);
  max-height: 76px;
  overflow: auto;
  white-space: pre-wrap;
  word-break: break-word;
}

.muted-dash {
  color: var(--color-ink-tertiary);
}

@media (max-width: 1280px) {
  .metric-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

@media (max-width: 768px) {
  .metric-grid {
    grid-template-columns: 1fr;
  }
}
</style>
