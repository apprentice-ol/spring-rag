<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import {
  ApiOutlined,
  CopyOutlined,
  PlayCircleOutlined,
  ReloadOutlined,
  ThunderboltOutlined,
} from '@ant-design/icons-vue'
import { message } from 'ant-design-vue'
import {
  callMcpTool,
  fetchMcpTools,
  type McpCallResponse,
  type McpToolItem,
  type McpToolsResponse,
} from '#/api/rag/mcp'
import { copyWithToast } from '#/composables/useClipboard'
import { useAccess } from '@vben/access'

// McpAdminController 类级 observe:mcp:admin：工具清单（GET /mcp/admin/tools）和
// 「执行调用」（POST /mcp/admin/call）都要这个权限码，无权限时不发请求、页面显示说明
const { hasAccessByCodes } = useAccess()
const canAdminMcp = computed(() => hasAccessByCodes(['observe:mcp:admin']))

const loadingTools = ref(false)
const toolsError = ref('')
const toolsMeta = ref<McpToolsResponse | null>(null)
const keyword = ref('')

const selectedToolName = ref('')
const argsJson = ref('{}')
const calling = ref(false)
const callResult = ref<McpCallResponse | null>(null)
const callError = ref('')

const allTools = computed<McpToolItem[]>(() => {
  if (!toolsMeta.value || !Array.isArray(toolsMeta.value.tools)) {
    return []
  }
  return toolsMeta.value.tools
})

const filteredTools = computed<McpToolItem[]>(() => {
  const kw = keyword.value.trim().toLowerCase()
  if (!kw) {
    return allTools.value
  }
  return allTools.value.filter((tool) => {
    const inName = tool.name.toLowerCase().includes(kw)
    const inDesc = (tool.description || '').toLowerCase().includes(kw)
    const inSource = (tool.source || '').toLowerCase().includes(kw)
    return inName || inDesc || inSource
  })
})

interface ToolGroup {
  source: string
  label: string
  items: McpToolItem[]
}

function sourceLabel(source: string): string {
  const lower = (source || '').toLowerCase()
  if (lower === 'knowledge') {
    return '知识检索 (knowledge)'
  }
  if (lower === 'observability') {
    return '可观测排障 (observability)'
  }
  if (!source) {
    return '其他工具'
  }
  return source
}

const groupedTools = computed<ToolGroup[]>(() => {
  const map = new Map<string, McpToolItem[]>()
  for (const tool of filteredTools.value) {
    const key = tool.source || 'other'
    const list = map.get(key)
    if (list) {
      list.push(tool)
    } else {
      map.set(key, [tool])
    }
  }

  const order = ['knowledge', 'observability']
  const groups: ToolGroup[] = []
  for (const preferred of order) {
    const list = map.get(preferred)
    if (list && list.length > 0) {
      groups.push({ source: preferred, label: sourceLabel(preferred), items: list })
      map.delete(preferred)
    }
  }
  for (const [src, list] of map.entries()) {
    groups.push({ source: src, label: sourceLabel(src), items: list })
  }
  return groups
})

const selectedTool = computed<McpToolItem | null>(() => {
  if (!selectedToolName.value) {
    return null
  }
  const found = allTools.value.find((item) => item.name === selectedToolName.value)
  if (!found) {
    return null
  }
  return found
})

function parseInputSchemaObject(schemaRaw: unknown): Record<string, unknown> | null {
  if (!schemaRaw) {
    return null
  }
  if (typeof schemaRaw === 'object') {
    return schemaRaw as Record<string, unknown>
  }
  if (typeof schemaRaw === 'string') {
    try {
      const parsed = JSON.parse(schemaRaw)
      if (parsed && typeof parsed === 'object') {
        return parsed as Record<string, unknown>
      }
    } catch {
      return null
    }
  }
  return null
}

const formattedSchema = computed(() => {
  if (!selectedTool.value) {
    return ''
  }
  const parsed = parseInputSchemaObject(selectedTool.value.inputSchema)
  if (parsed) {
    return JSON.stringify(parsed, null, 2)
  }
  if (typeof selectedTool.value.inputSchema === 'string') {
    return selectedTool.value.inputSchema
  }
  return '{}'
})

const formattedResultText = computed(() => {
  if (!callResult.value) {
    return ''
  }
  if (callResult.value.result !== undefined && callResult.value.result !== null) {
    if (typeof callResult.value.result === 'string') {
      try {
        return JSON.stringify(JSON.parse(callResult.value.result), null, 2)
      } catch {
        return callResult.value.result
      }
    }
    return JSON.stringify(callResult.value.result, null, 2)
  }
  if (callResult.value.rawText) {
    try {
      return JSON.stringify(JSON.parse(callResult.value.rawText), null, 2)
    } catch {
      return callResult.value.rawText
    }
  }
  return JSON.stringify(callResult.value, null, 2)
})

// 内置工具的专属示例参数：按字段类型机械生成的示例跑不出有意义的结果
// （如 knowledge_retrieve 的 threshold 曾生成 10，超出 0~1 取值范围），
// 这些工具优先查表，保证示例开箱即得、能命中数据
const builtinSampleArgs: Record<string, Record<string, unknown>> = {
  knowledge_retrieve: { query: '销售订单', topK: 5 },
  knowledge_assemble_context: { query: '销售订单', topK: 3 },
  knowledge_list_documents: {},
  oo_service_health_summary: { windowMinutes: 60 },
  oo_llm_usage_summary: { windowMinutes: 60 },
  oo_top_error_patterns: { windowMinutes: 60, limit: 10 },
  oo_find_slow_traces: { minDurationMs: 500, windowMinutes: 60, limit: 20 },
  oo_search_logs: { level: 'ERROR', limit: 20 },
  oo_query_trace_spans: { traceId: '', limit: 100 },
  oo_query_logs_by_trace: { traceId: '', limit: 20 },
}

function buildSampleArgs(tool: McpToolItem): Record<string, unknown> {
  const builtin = builtinSampleArgs[tool.name]
  if (builtin) {
    return JSON.parse(JSON.stringify(builtin)) as Record<string, unknown>
  }

  const schema = parseInputSchemaObject(tool.inputSchema)
  if (!schema) {
    return {}
  }
  const props = schema.properties
  if (!props || typeof props !== 'object') {
    return {}
  }
  // 只为 required 字段生成值，可选字段交给后端默认值（可选字段乱填容易跑出空结果）
  let requiredList: string[] = []
  if (Array.isArray(schema.required)) {
    requiredList = schema.required.filter((item): item is string => typeof item === 'string')
  }
  if (requiredList.length === 0) {
    return {}
  }

  const sample: Record<string, unknown> = {}
  const typedProps = props as Record<string, unknown>
  for (const key of requiredList) {
    const rawDef = typedProps[key]
    if (!rawDef || typeof rawDef !== 'object') {
      continue
    }
    const def = rawDef as Record<string, unknown>
    if (def.default !== undefined) {
      sample[key] = def.default
      continue
    }
    if (Array.isArray(def.enum) && def.enum.length > 0) {
      sample[key] = def.enum[0]
      continue
    }
    const lowerKey = key.toLowerCase()
    const descText = String(def.description || '').toLowerCase()
    const propType = String(def.type || 'string').toLowerCase()
    if (propType === 'integer' || propType === 'number') {
      if (descText.includes('0~1') || lowerKey.includes('threshold') || lowerKey.includes('score') || lowerKey.includes('percent')) {
        sample[key] = 0.5
      } else if (lowerKey.includes('window')) {
        sample[key] = 60
      } else if (lowerKey.includes('limit') || lowerKey.includes('topk') || lowerKey.includes('count')) {
        sample[key] = 5
      } else if (lowerKey.includes('duration') || lowerKey.includes('ms')) {
        sample[key] = 500
      } else {
        sample[key] = 1
      }
    } else if (propType === 'boolean') {
      sample[key] = false
    } else if (propType === 'array') {
      sample[key] = []
    } else if (propType === 'object') {
      sample[key] = {}
    } else {
      if (lowerKey.includes('query') || lowerKey.includes('question')) {
        sample[key] = '销售订单'
      } else {
        sample[key] = ''
      }
    }
  }
  return sample
}

function selectTool(tool: McpToolItem) {
  selectedToolName.value = tool.name
  callResult.value = null
  callError.value = ''
  argsJson.value = JSON.stringify(buildSampleArgs(tool), null, 2)
}

function fillSampleArgs() {
  if (!selectedTool.value) {
    return
  }
  argsJson.value = JSON.stringify(buildSampleArgs(selectedTool.value), null, 2)
}

async function loadTools() {
  loadingTools.value = true
  toolsError.value = ''
  try {
    const res = await fetchMcpTools()
    toolsMeta.value = res
    if (res.tools.length > 0) {
      const stillExists = res.tools.some((t) => t.name === selectedToolName.value)
      if (!stillExists) {
        const firstTool = res.tools[0]
        if (firstTool) {
          selectTool(firstTool)
        }
      }
    } else {
      selectedToolName.value = ''
    }
  } catch (err: unknown) {
    toolsMeta.value = null
    if (err instanceof Error && err.message) {
      toolsError.value = err.message
    } else {
      toolsError.value = '获取 MCP 工具列表失败'
    }
  } finally {
    loadingTools.value = false
  }
}

async function runTool() {
  if (!selectedTool.value) {
    return
  }
  callError.value = ''
  callResult.value = null

  let parsedArgs: Record<string, unknown> = {}
  const trimmed = argsJson.value.trim()
  if (trimmed) {
    try {
      const raw = JSON.parse(trimmed)
      if (!raw || typeof raw !== 'object' || Array.isArray(raw)) {
        message.error('参数必须是合法的 JSON 对象')
        return
      }
      parsedArgs = raw as Record<string, unknown>
    } catch {
      message.error('参数 JSON 解析失败，请检查语法')
      return
    }
  }

  calling.value = true
  try {
    const res = await callMcpTool(selectedTool.value.name, parsedArgs)
    callResult.value = res
    if (!res.success && res.error) {
      callError.value = res.error
    }
  } catch (err: unknown) {
    if (err instanceof Error && err.message) {
      callError.value = err.message
    } else {
      callError.value = '工具调用失败'
    }
  } finally {
    calling.value = false
  }
}

onMounted(() => {
  if (canAdminMcp.value) {
    loadTools()
  }
})
</script>

<template>
  <div class="page-scroll mcp-page">
    <div class="page-header">
      <div>
        <span class="eyebrow">MCP Playground</span>
        <h1 class="page-title">MCP 工具调试台</h1>
        <p class="page-desc">查看平台已注册的 MCP 工具定义，构造 JSON 参数在线试调并验证返回载荷</p>
      </div>
      <div class="page-actions">
        <a-tag v-if="toolsMeta?.endpoint" color="blue" class="meta-tag num">
          {{ toolsMeta.endpoint }}
        </a-tag>
        <a-tag v-if="toolsMeta && toolsMeta.authRequired" color="orange" class="meta-tag">
          需鉴权
        </a-tag>
        <a-tag v-else-if="toolsMeta" color="green" class="meta-tag">
          免鉴权
        </a-tag>
        <a-button v-if="canAdminMcp" :loading="loadingTools" @click="loadTools">
          <template #icon><ReloadOutlined /></template>
          刷新工具
        </a-button>
      </div>
    </div>

    <a-alert
      v-if="!canAdminMcp"
      type="info"
      show-icon
      message="需要 observe:mcp:admin 权限才能查看和调试 MCP 工具，请联系管理员"
      class="page-alert"
    />

    <a-alert
      v-else-if="toolsError"
      type="error"
      show-icon
      :message="'无法加载 MCP 工具列表：' + toolsError"
      class="page-alert"
    />

    <div class="mcp-body">
      <!-- 左侧工具列表 -->
      <aside class="tool-sidebar">
        <div class="sidebar-head">
          <a-input
            v-model:value="keyword"
            placeholder="搜索工具名 / 描述…"
            allow-clear
          />
          <span class="tool-count num">{{ filteredTools.length }} / {{ toolsMeta?.count ?? allTools.length }}</span>
        </div>

        <div class="sidebar-list">
          <div v-if="loadingTools && allTools.length === 0" class="center-state">
            <a-spin />
          </div>
          <a-empty v-else-if="groupedTools.length === 0" description="暂无可用 MCP 工具" />
          <div
            v-for="group in groupedTools"
            :key="group.source"
            class="tool-group"
          >
            <div class="group-title">{{ group.label }}</div>
            <button
              v-for="tool in group.items"
              :key="tool.name"
              type="button"
              class="tool-item"
              :class="{ active: selectedToolName === tool.name }"
              @click="selectTool(tool)"
            >
              <div class="tool-item-name num">{{ tool.name }}</div>
              <div class="tool-item-desc">{{ tool.description || '无描述' }}</div>
            </button>
          </div>
        </div>
      </aside>

      <!-- 右侧调试面板 -->
      <section class="playground-main">
        <div v-if="!selectedTool" class="empty-playground">
          <a-empty description="请在左侧选择一个 MCP 工具开始调试" />
        </div>

        <template v-else>
          <div class="panel-card">
            <div class="tool-header">
              <div class="tool-header-left">
                <ApiOutlined class="tool-icon" />
                <span class="tool-title num">{{ selectedTool.name }}</span>
                <a-tag color="blue">{{ selectedTool.source || 'default' }}</a-tag>
              </div>
              <a-button
                size="small"
                type="text"
                @click="copyWithToast(selectedTool.name, '工具名')"
              >
                <template #icon><CopyOutlined /></template>
                复制名称
              </a-button>
            </div>
            <p class="tool-description">{{ selectedTool.description || '该工具未提供描述信息。' }}</p>

            <div class="sub-block">
              <div class="sub-block-head">
                <span class="sub-block-title">Input Schema</span>
              </div>
              <pre class="code-box schema-box">{{ formattedSchema }}</pre>
            </div>
          </div>

          <div class="panel-card">
            <div class="sub-block-head">
              <span class="sub-block-title">调用参数 (JSON)</span>
              <div class="btn-row">
                <a-button size="small" @click="fillSampleArgs">
                  <template #icon><ThunderboltOutlined /></template>
                  填入示例参数
                </a-button>
                <a-button
                  v-if="canAdminMcp"
                  type="primary"
                  size="small"
                  :loading="calling"
                  @click="runTool"
                >
                  <template #icon><PlayCircleOutlined /></template>
                  执行调用
                </a-button>
              </div>
            </div>
            <a-textarea
              v-model:value="argsJson"
              :auto-size="{ minRows: 5, maxRows: 12 }"
              class="args-textarea"
              placeholder="{}"
            />
          </div>

          <div class="panel-card result-card">
            <div class="sub-block-head">
              <div class="result-meta">
                <span class="sub-block-title">返回结果</span>
                <template v-if="callResult">
                  <a-tag v-if="callResult.success" color="green">成功</a-tag>
                  <a-tag v-else color="red">失败</a-tag>
                  <span class="duration-pill num">{{ callResult.durationMs }} ms</span>
                </template>
              </div>
              <a-button
                v-if="formattedResultText"
                size="small"
                type="text"
                @click="copyWithToast(formattedResultText, '返回结果')"
              >
                <template #icon><CopyOutlined /></template>
                复制 JSON
              </a-button>
            </div>

            <a-alert
              v-if="callError"
              type="error"
              show-icon
              :message="callError"
              class="result-alert"
            />

            <pre v-if="formattedResultText" class="code-box result-box">{{ formattedResultText }}</pre>
            <div v-else-if="!callError" class="result-placeholder">
              点击上方「执行调用」后在此展示响应内容
            </div>
          </div>
        </template>
      </section>
    </div>
  </div>
</template>

<style scoped>
.mcp-page {
  gap: 12px;
}

.meta-tag {
  margin-inline-end: 0;
  line-height: 22px;
}

.page-alert {
  flex-shrink: 0;
}

.mcp-body {
  display: flex;
  gap: 14px;
  flex: 1;
  min-height: 520px;
}

.tool-sidebar {
  width: 300px;
  flex-shrink: 0;
  background: var(--color-surface);
  border: 1px solid var(--color-border-light);
  border-radius: var(--radius-lg);
  display: flex;
  flex-direction: column;
  overflow: hidden;
}

.sidebar-head {
  padding: 12px;
  border-bottom: 1px solid var(--color-border-light);
  display: flex;
  align-items: center;
  gap: 8px;
}

.tool-count {
  font-size: 12px;
  color: var(--color-ink-tertiary);
  white-space: nowrap;
}

.sidebar-list {
  flex: 1;
  overflow-y: auto;
  padding: 8px;
}

.center-state {
  display: flex;
  justify-content: center;
  padding: 32px 0;
}

.tool-group {
  margin-bottom: 12px;
}

.group-title {
  font-size: 11px;
  font-weight: 600;
  letter-spacing: 0.04em;
  text-transform: uppercase;
  color: var(--color-ink-tertiary);
  padding: 4px 8px 6px;
}

.tool-item {
  width: 100%;
  text-align: left;
  border: 1px solid transparent;
  background: transparent;
  border-radius: var(--radius-md);
  padding: 8px 10px;
  cursor: pointer;
  display: flex;
  flex-direction: column;
  gap: 3px;
  transition: background 0.15s, border-color 0.15s;
}

.tool-item:hover {
  background: var(--color-hover-bg);
}

.tool-item.active {
  background: var(--color-primary-light);
  border-color: rgba(0, 100, 250, 0.25);
}

.tool-item-name {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--color-ink);
  word-break: break-all;
}

.tool-item-desc {
  font-size: 12px;
  color: var(--color-ink-secondary);
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}

.playground-main {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.empty-playground {
  flex: 1;
  display: flex;
  align-items: center;
  justify-content: center;
  background: var(--color-surface);
  border: 1px solid var(--color-border-light);
  border-radius: var(--radius-lg);
}

.panel-card {
  background: var(--color-surface);
  border: 1px solid var(--color-border-light);
  border-radius: var(--radius-lg);
  padding: 14px 16px;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.tool-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
}

.tool-header-left {
  display: flex;
  align-items: center;
  gap: 8px;
}

.tool-icon {
  color: var(--color-primary);
  font-size: 16px;
}

.tool-title {
  font-size: 15px;
  font-weight: 600;
  color: var(--color-ink);
}

.tool-description {
  margin: 0;
  font-size: 13px;
  color: var(--color-ink-secondary);
  line-height: 1.55;
}

.sub-block {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.sub-block-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
}

.sub-block-title {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--color-ink);
}

.btn-row {
  display: flex;
  align-items: center;
  gap: 8px;
}

.args-textarea {
  font-family: var(--font-display);
  font-size: 12.5px;
  line-height: 1.55;
}

.code-box {
  margin: 0;
  font-family: var(--font-display);
  font-size: 12px;
  line-height: 1.55;
  background: var(--color-surface-secondary);
  border: 1px solid var(--color-border-light);
  border-radius: var(--radius-md);
  padding: 10px 12px;
  overflow: auto;
  white-space: pre-wrap;
  word-break: break-word;
  color: var(--color-ink);
}

.schema-box {
  max-height: 220px;
}

.result-card {
  flex: 1;
}

.result-meta {
  display: flex;
  align-items: center;
  gap: 8px;
}

.duration-pill {
  font-size: 12px;
  color: var(--color-ink-secondary);
  background: var(--color-surface-secondary);
  padding: 2px 8px;
  border-radius: 999px;
}

.result-alert {
  margin-bottom: 4px;
}

.result-box {
  max-height: 420px;
}

.result-placeholder {
  font-size: 12.5px;
  color: var(--color-ink-tertiary);
  padding: 20px 0;
  text-align: center;
}

@media (max-width: 960px) {
  .mcp-body {
    flex-direction: column;
  }
  .tool-sidebar {
    width: 100%;
    max-height: 280px;
  }
}
</style>
