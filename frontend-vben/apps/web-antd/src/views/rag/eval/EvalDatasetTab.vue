<script setup lang="ts">
import { ref, computed, watch, onMounted } from 'vue'
import { message, Modal } from 'ant-design-vue'
import {
  PlusOutlined,
  CloudDownloadOutlined,
  PlayCircleOutlined,
  EditOutlined,
  DeleteOutlined,
  QuestionCircleOutlined,
} from '@ant-design/icons-vue'
import {
  createDataset,
  updateDataset,
  deleteDataset,
  listItems,
  addItems,
  deleteItem,
  toggleItemEnabled,
  triggerRun,
  importLiveRag,
  type EvalDataset,
  type EvalItem,
} from '#/api/rag/eval'
import { parseDocIds, SOURCE_LABEL, CATEGORY_DESC, activeParadigms, paradigmLabel } from '#/utils/evalShared'
import ParadigmHelp from '#/components/rag/ParadigmHelp.vue'
import { listCollections, type DocCollection } from '#/api/rag/collection'
import { useResizableColumns, vResize } from '#/composables/useResizableColumns'
import { extractErrorMessage } from '#/utils/error';
import { useAccess } from '@vben/access'

// 数据集/条目增删改与导入走 eval:dataset:manage，触发评测走 eval:run:execute（对齐 EvalController / EvalDatasetController）
const { hasAccessByCodes } = useAccess()
const canManageDataset = computed(() => hasAccessByCodes(['eval:dataset:manage']))
const canExecuteRun = computed(() => hasAccessByCodes(['eval:run:execute']))

const props = defineProps<{ datasets: EvalDataset[] }>()
const emit = defineEmits<{ 'need-reload-datasets': [] }>()

const selectedDatasetId = ref<number | null>(null)
const items = ref<EvalItem[]>([])
const importing = ref(false)
const importSampleSize = ref(50)
const newQuestion = ref('')
const newExpected = ref('')
const newExpectedAnswer = ref('')

const dsColumns = useResizableColumns([
  { title: '名称', dataIndex: 'name', key: 'name', ellipsis: true },
  { title: '描述', dataIndex: 'description', key: 'description', ellipsis: true },
  { title: '题数', dataIndex: 'itemCount', key: 'itemCount', width: 80 },
  { title: '关联集合', key: 'collection', width: 150, ellipsis: true },
  { title: '操作', key: 'action', width: 170 },
])

const selectedDataset = computed(() => props.datasets.find((d) => d.id === selectedDatasetId.value) || null)

// 条目表分页（受控）：非受控 + 内联对象字面量时，任何重渲染都会重建 pagination 对象
// 把 pageSize 重置回初始值——size 选择器选了立即弹回，表现为"不能选择"
const itemPage = ref(1)
const itemPageSize = ref(10)
const itemPagination = computed(() => ({
  current: itemPage.value,
  pageSize: itemPageSize.value,
  showSizeChanger: true,
  pageSizeOptions: ['10', '20', '50', '100'],
  showTotal: (t: number) => `共 ${t} 条`,
}))
function onItemTableChange(pag: { current?: number; pageSize?: number }) {
  itemPage.value = pag.current ?? 1
  itemPageSize.value = pag.pageSize ?? 10
}

watch(selectedDatasetId, async (id) => {
  itemPage.value = 1
  if (!id) {
    items.value = []
    return
  }
  try {
    items.value = await listItems(id)
  } catch {
    items.value = []
  }
})

function onRowClick(record: EvalDataset) {
  // toggle：点已选中行则折叠条目面板
  if (selectedDatasetId.value === record.id) {
    selectedDatasetId.value = null
  } else {
    selectedDatasetId.value = record.id
  }
}

/** 表格行选中态类名 */
function rowClassOf(record: { id: number }): string {
  if (record.id === selectedDatasetId.value) {
    return 'row-selected'
  }
  return ''
}

/** 表格行点击事件挂载 */
function customRowOf(record: EvalDataset): { onClick: () => void } {
  return { onClick: () => onRowClick(record) }
}

// 新建 / 编辑
const createModalOpen = ref(false)
const editingName = ref('')
const editingDesc = ref('')
const editingId = ref<number | null>(null)

/** 数据集弹窗标题 */
const datasetModalTitle = computed(() => {
  if (editingId.value !== null) {
    return '编辑数据集'
  }
  return '新建数据集'
})

function openCreate() {
  editingId.value = null
  editingName.value = ''
  editingDesc.value = ''
  createModalOpen.value = true
}
function openEdit(d: EvalDataset) {
  editingId.value = d.id
  editingName.value = d.name
  editingDesc.value = d.description || ''
  createModalOpen.value = true
}
async function saveDataset() {
  if (!editingName.value.trim()) {
    message.warning('请输入名称')
    return
  }
  try {
    if (editingId.value) {
      await updateDataset(editingId.value, editingName.value.trim(), editingDesc.value)
      message.success('已更新')
    } else {
      const { id } = await createDataset(editingName.value.trim(), editingDesc.value)
      selectedDatasetId.value = id
      message.success('已创建')
    }
    createModalOpen.value = false
    emit('need-reload-datasets')
  } catch (e: unknown) {
    message.error(extractErrorMessage(e, '保存失败'))
  }
}

function confirmDeleteDataset(d: EvalDataset) {
  Modal.confirm({
    title: '删除数据集',
    content: `确定删除「${d.name}」？含 ${d.itemCount} 条评测条目，不可恢复。`,
    okText: '删除',
    okType: 'danger',
    cancelText: '取消',
    onOk: async () => {
      try {
        await deleteDataset(d.id)
        if (selectedDatasetId.value === d.id) selectedDatasetId.value = null
        message.success('已删除')
        emit('need-reload-datasets')
      } catch (e: unknown) {
        message.error(extractErrorMessage(e, '删除失败'))
      }
    },
  })
}

async function doAddItem() {
  if (!selectedDatasetId.value) return
  if (!newQuestion.value.trim()) {
    message.warning('请输入问题')
    return
  }
  const expected = newExpected.value.split(/[,\n，]/).map((s) => s.trim()).filter(Boolean)
  try {
    await addItems(selectedDatasetId.value, [
      {
        question: newQuestion.value.trim(),
        expectedDocIds: expected,
        expectedAnswer: newExpectedAnswer.value.trim() || undefined,
      },
    ])
    message.success('已添加')
    newQuestion.value = ''
    newExpected.value = ''
    newExpectedAnswer.value = ''
    items.value = await listItems(selectedDatasetId.value)
    emit('need-reload-datasets')
  } catch (e: unknown) {
    message.error(extractErrorMessage(e, '添加失败'))
  }
}

function confirmDeleteItem(it: EvalItem) {
  if (!selectedDatasetId.value) return
  Modal.confirm({
    title: '删除条目',
    content: '确定删除该评测条目？',
    okText: '删除',
    okType: 'danger',
    cancelText: '取消',
    onOk: async () => {
      try {
        await deleteItem(selectedDatasetId.value!, it.id)
        message.success('已删除')
        items.value = await listItems(selectedDatasetId.value!)
        emit('need-reload-datasets')
      } catch (e: unknown) {
        message.error(extractErrorMessage(e, '删除失败'))
      }
    },
  })
}

async function doToggle(it: EvalItem) {
  if (!selectedDatasetId.value) return
  let val = 1
  if (it.enabled === 1) {
    val = 0
  }
  try {
    await toggleItemEnabled(selectedDatasetId.value!, it.id, val)
    it.enabled = val
  } catch (e: unknown) {
    message.error(extractErrorMessage(e, '切换失败'))
  }
}

/** 导入数据来源（目前仅 LiveRAG，select 形式预留多来源扩展） */
const IMPORT_SOURCES = [
  { value: 'liverag', label: 'LiveRAG 基准', desc: 'HuggingFace 实时 RAG 问答集（自动拉取）' },
]
const importModalOpen = ref(false)
const importSource = ref('liverag')
/** LiveRAG 导入目标数据集名：填已有则复用、填新名则自动创建 */
const importDatasetName = ref('LiveRAG')
/** 数据集名自动补全选项（已有数据集名） */
const datasetOptions = computed(() => props.datasets.map((d) => ({ value: d.name })))
/** auto-complete 过滤：输入匹配已有数据集名（忽略大小写） */
function filterDatasetOption(input: string, option: { value: string }): boolean {
  return option.value.toLowerCase().includes(input.toLowerCase())
}
/** 目标数据集实时提示：已存在（重复题跳过）/ 将新建 */
const targetHint = computed(() => {
  const name = importDatasetName.value.trim()
  if (!name) return ''
  const existing = props.datasets.find((d) => d.name === name)
  if (existing) {
    return `数据集「${name}」已存在（${existing.itemCount ?? 0} 题），重复题将自动跳过、新题追加`
  }
  return `将创建新数据集「${name}」`
})

/** 语料归集：可选指定文件集；空 = 自动按数据集名查/建同名集合 */
const importCollectionId = ref<number | undefined>(undefined)
const collections = ref<DocCollection[]>([])

// ── 关联文档集合（显式链接：列展示 + 跳转文档管理）──
onMounted(() => {
  if (collections.value.length === 0) {
    listCollections()
      .then((cs) => (collections.value = cs))
      .catch(() => {})
  }
})
function collectionOf(d: EvalDataset): DocCollection | null {
  if (d.collectionId == null) {
    return null
  }
  return collections.value.find((c) => c.id === d.collectionId) || null
}
function gotoCollection(d: EvalDataset) {
  if (d.collectionId != null) window.location.hash = '#/admin/docs?collection=' + d.collectionId
}
const collectionHint = computed(() => {
  if (importCollectionId.value != null) {
    const c = collections.value.find((x) => x.id === importCollectionId.value)
    if (c) {
      return `语料将归入已有文件集「${c.name}」（${c.docCount ?? 0} 篇）`
    }
    return ''
  }
  const name = importDatasetName.value.trim() || 'LiveRAG'
  return `语料将归入同名文件集「${name}」（没有则自动创建）；评测跑批按期望文档归属隔离检索范围`
})

function openImport() {
  importModalOpen.value = true
  // 集合列表懒加载：首次打开拉一次（归集选择项）
  if (collections.value.length === 0) {
    listCollections()
      .then((cs) => (collections.value = cs))
      .catch(() => {})
  }
}
async function submitImport() {
  const name = importDatasetName.value.trim()
  if (!name) {
    message.warning('请填写目标数据集名称')
    return
  }
  if (importing.value) return
  importing.value = true
  try {
    const r = await importLiveRag({
      sampleSize: importSampleSize.value,
      datasetName: name,
      collectionId: importCollectionId.value,
    })
    message.success(`导入完成：${r.imported} 题新导入，${r.skipped} 题跳过，语料已归入文件集「${r.collectionName}」`)
    emit('need-reload-datasets')
    selectedDatasetId.value = r.datasetId
    importModalOpen.value = false
  } catch (e: unknown) {
    message.error(extractErrorMessage(e, 'LiveRAG 导入失败'))
  } finally {
    importing.value = false
  }
}

const triggerCategory = ref<string | undefined>(undefined)
const triggerLimit = ref<number | undefined>(undefined)
const triggerRewrite = ref(false)
const triggerParadigm = ref('knowledge')
const triggerAnswerEval = ref(false)
const triggerPerQuestion = ref(false)

/** 当前数据集条目的分类选项（去重，用于触发时筛选） */
const categoryOptions = computed(() => {
  const s = new Set<string>()
  for (const it of items.value) if (it.category) s.add(it.category)
  return Array.from(s)
})

async function doTrigger() {
  if (!selectedDatasetId.value) {
    message.warning('请先选择数据集')
    return
  }
  try {
    const opts: {
      category?: string
      limit?: number
      rewriteEnabled?: boolean
      paradigm?: string
      answerEval?: boolean
      perQuestion?: boolean
    } = {}
    if (triggerCategory.value) opts.category = triggerCategory.value
    if (triggerLimit.value && triggerLimit.value > 0) opts.limit = triggerLimit.value
    if (triggerRewrite.value) opts.rewriteEnabled = true
    if (triggerAnswerEval.value) opts.answerEval = true
    if (triggerPerQuestion.value) opts.perQuestion = true
    opts.paradigm = triggerParadigm.value
    const { runId } = await triggerRun(selectedDatasetId.value, opts)
    const scopeParts: string[] = [
      `范式 ${paradigmLabel(triggerParadigm.value)}`,
    ]
    if (triggerCategory.value) {
      scopeParts.push(`分类「${triggerCategory.value}」`)
    }
    if (triggerLimit.value) {
      scopeParts.push(`抽样 ${triggerLimit.value} 条`)
    }
    if (triggerRewrite.value) {
      scopeParts.push('含改写')
    } else {
      scopeParts.push('裸检索')
    }
    if (triggerAnswerEval.value) {
      scopeParts.push('答案评测')
    }
    if (triggerPerQuestion.value) {
      scopeParts.push('限定期望文档')
    }
    let scope = scopeParts.filter(Boolean).join(' · ')
    if (!scope) {
      scope = '全量'
    }
    message.success(`已触发运行 #${runId}（${scope}），到「运行记录」查看进度`)
  } catch (e: unknown) {
    message.error(extractErrorMessage(e, '触发失败'))
  }
}

const itemColumns = useResizableColumns([
  { title: '问题', dataIndex: 'question', key: 'question', ellipsis: true },
  { title: '标准答案', dataIndex: 'expectedAnswer', key: 'expectedAnswer', width: 200, ellipsis: true },
  { title: '分类', dataIndex: 'category', key: 'category', width: 100 },
  { title: '来源', dataIndex: 'source', key: 'source', width: 130 },
  { title: '期望文档', dataIndex: 'expected', key: 'expected', width: 90 },
  { title: '启用', dataIndex: 'enabled', key: 'enabled', width: 70 },
  { title: '操作', key: 'action', width: 90 },
])

const itemSummary = computed(() => {
  const bySource = new Map<string, number>()
  for (const it of items.value) {
    const src = it.source || 'builtin'
    bySource.set(src, (bySource.get(src) ?? 0) + 1)
  }
  return Array.from(bySource.entries()).sort((a, b) => b[1] - a[1])
})

</script>

<template>
  <div class="ds-tab">
    <!-- 页头：标题 + 主操作（导入 / 新建） -->
    <div class="page-header">
      <div class="page-header-text">
        <h1 class="page-title">数据集</h1>
        <p class="page-desc">黄金集题库 · 点击数据集行展开，管理评测条目并触发运行</p>
      </div>
      <div class="page-actions">
        <a-button v-if="canManageDataset" @click="openImport">
          <template #icon><CloudDownloadOutlined /></template>导入数据集
        </a-button>
        <a-button v-if="canManageDataset" type="primary" @click="openCreate">
          <template #icon><PlusOutlined /></template>新建数据集
        </a-button>
      </div>
    </div>

    <!-- 数据集表格卡 -->
    <div class="table-card">
      <div class="table-toolbar">
        <span class="toolbar-hint">共 {{ datasets.length }} 个数据集 · 点击行展开条目</span>
      </div>
      <a-table
        :data-source="datasets"
        :columns="dsColumns"
        size="small"
        row-key="id"
        :pagination="false"
        :scroll="{ x: 760 }"
        :row-class-name="rowClassOf"
        :custom-row="customRowOf"
      >
        <template #headerCell="{ column }">
          <span v-if="typeof column.title === 'string' && !column.sorter" class="th-cell" v-resize:[column.key]="dsColumns">{{ column.title }}</span>
        </template>
        <template #bodyCell="{ column, record }">
          <template v-if="column.key === 'collection'">
            <a v-if="collectionOf(record as EvalDataset)" class="col-link" @click.stop="gotoCollection(record as EvalDataset)">{{ collectionOf(record as EvalDataset)!.name }} ↗</a>
            <span v-else class="col-none">—</span>
          </template>
          <template v-else-if="column.key === 'action'">
            <a-button v-if="canManageDataset" type="link" size="small" @click.stop="openEdit(record as EvalDataset)"><EditOutlined />编辑</a-button>
            <a-button v-if="canManageDataset" type="link" size="small" danger @click.stop="confirmDeleteDataset(record as EvalDataset)"><DeleteOutlined />删除</a-button>
          </template>
        </template>
        <template #emptyText><a-empty description="暂无数据集，请新建或导入" /></template>
      </a-table>
    </div>

    <!-- 选中数据集：触发条件筛选卡 + 条目表格卡 -->
    <template v-if="selectedDataset">
      <!-- 评测范围 + 触发（筛选卡形式，选中数据集即可见） -->
      <div class="filter-card">
        <div class="filter-row">
          <div class="filter-item">
            <span class="filter-label">范式</span>
            <a-select v-model:value="triggerParadigm" style="width: 150px">
              <a-select-option v-for="p in activeParadigms()" :key="p.value" :value="p.value">
                {{ p.label }}
              </a-select-option>
            </a-select>
            <ParadigmHelp :options="activeParadigms()" />
          </div>
          <div class="filter-item">
            <span class="filter-label">评测范围</span>
            <a-select
              v-model:value="triggerCategory"
              placeholder="全部分类"
              allow-clear
              class="w-sm"
              :options="categoryOptions.map((c) => ({ label: c, value: c }))"
            />
          </div>
          <div class="filter-item">
            <span class="filter-label">抽样</span>
            <a-input-number v-model:value="triggerLimit" :min="1" placeholder="数量" style="width: 110px" />
          </div>
          <!-- 别写"不选 = 全量"：留空走的是随机抽 10%，两次留空的运行跑的根本不是同一批题，
               分数差多少都说明不了问题（0.89 与 0.83 的差距全在抽样噪声内） -->
          <span class="filter-hint">
            留空 = 随机抽 10%（约 {{ Math.max(1, Math.ceil(items.length * 0.1)) }} 题，每次不同）；
            填 {{ items.length }} 及以上才是全量
          </span>
          <div class="filter-actions">
            <a-checkbox v-model:checked="triggerRewrite" title="勾选后评测走真实聊天链路（含 LLM 改写，分数更接近线上）">启用查询改写</a-checkbox>
            <a-checkbox v-model:checked="triggerAnswerEval" title="勾选后对每题生成答案，并用 LLM-as-judge 打「答案正确性/忠实度」分（每题多 2 次 LLM 调用）">答案评测</a-checkbox>
            <a-checkbox v-model:checked="triggerPerQuestion" title="实验开关：检索限定在该题期望文档内，模拟官方独立语料（验证混合语料是否唯一瓶颈）">仅检索期望文档</a-checkbox>
            <a-button v-if="canExecuteRun" type="primary" :disabled="!items.length" @click="doTrigger">
              <template #icon><PlayCircleOutlined /></template>触发评测
            </a-button>
          </div>
        </div>
      </div>

      <!-- 条目表格卡：工具栏（数据集名 + 来源统计）+ 追加表单 + 条目表 -->
      <div class="table-card">
        <div class="table-toolbar">
          <div class="toolbar-left">
            <span class="panel-name">{{ selectedDataset.name }}</span>
            <span class="selected-count">{{ items.length }} 条</span>
            <span v-for="[src, n] in itemSummary" :key="src" class="toolbar-hint">{{ SOURCE_LABEL[src] || src }} × {{ n }}</span>
          </div>
          <div class="toolbar-right">
            <a-button type="text" size="small" @click="selectedDatasetId = null">收起</a-button>
          </div>
        </div>

        <!-- 追加评测条目 -->
        <div v-if="canManageDataset" class="add-row">
          <span class="add-row-label"><PlusOutlined />追加条目</span>
          <a-textarea v-model:value="newQuestion" placeholder="用户问题" :auto-size="{ minRows: 1, maxRows: 3 }" class="add-q" />
          <a-input v-model:value="newExpected" placeholder="期望 doc_id（逗号或换行分隔）" class="add-expected" />
          <a-input v-model:value="newExpectedAnswer" placeholder="标准答案（答案评测用，可选）" class="add-answer" />
          <a-button type="primary" @click="doAddItem">
            <template #icon><PlusOutlined /></template>添加
          </a-button>
        </div>

        <a-table
          :data-source="items"
          :columns="itemColumns"
          size="small"
          row-key="id"
          :pagination="itemPagination"
          @change="onItemTableChange"
          :scroll="{ x: 760 }"
        >
          <template #headerCell="{ column }">
            <span v-if="column.key === 'category'" class="th-cell" v-resize:[column.key]="itemColumns">
              分类
              <a-tooltip placement="top" :overlay-style="{ maxWidth: '340px' }">
                <template #title>
                  <div class="cat-tip-title">LiveRAG 问题类型（answer-type）</div>
                  <div v-for="c in CATEGORY_DESC" :key="c.key" class="cat-tip-row">
                    <b>{{ c.key }}</b> {{ c.desc }}
                  </div>
                </template>
                <QuestionCircleOutlined class="col-help" />
              </a-tooltip>
            </span>
            <span v-else-if="typeof column.title === 'string' && !column.sorter" class="th-cell" v-resize:[column.key]="itemColumns">{{ column.title }}</span>
          </template>
          <template #bodyCell="{ column, record }">
            <template v-if="column.key === 'expected'">{{ parseDocIds(record.expectedDocIds).length }}</template>
            <template v-else-if="column.key === 'expectedAnswer'">
              <a-tooltip v-if="record.expectedAnswer" :title="record.expectedAnswer">
                <span class="ans-cell">{{ record.expectedAnswer }}</span>
              </a-tooltip>
              <span v-else class="muted">-</span>
            </template>
            <template v-else-if="column.key === 'source'">{{ SOURCE_LABEL[record.source] || record.source }}</template>
            <template v-else-if="column.key === 'enabled'">
              <a-switch v-if="canManageDataset" :checked="record.enabled === 1" size="small" @change="doToggle(record as EvalItem)" />
            </template>
            <template v-else-if="column.key === 'action'">
              <a-button v-if="canManageDataset" type="link" size="small" danger @click="confirmDeleteItem(record as EvalItem)">删除</a-button>
            </template>
          </template>
        </a-table>
      </div>
    </template>
    <div v-else class="select-hint">点击上方数据集查看与管理其评测条目</div>

    <!-- 新建/编辑 Modal -->
    <a-modal
      :open="createModalOpen"
      :title="datasetModalTitle"
      ok-text="保存"
      cancel-text="取消"
      @update:open="(v: boolean) => (createModalOpen = v)"
      @ok="saveDataset"
    >
      <a-form layout="vertical">
        <a-form-item label="名称"><a-input v-model:value="editingName" placeholder="数据集名称" /></a-form-item>
        <a-form-item label="描述"><a-input v-model:value="editingDesc" placeholder="可选" /></a-form-item>
      </a-form>
    </a-modal>

    <!-- 导入数据集 Modal -->
    <a-modal
      :open="importModalOpen"
      title="导入数据集"
      :confirm-loading="importing"
      ok-text="开始导入"
      cancel-text="取消"
      destroy-on-close
      @update:open="(v: boolean) => (importModalOpen = v)"
      @ok="submitImport"
    >
      <a-form layout="vertical" class="import-form">
        <a-form-item label="数据来源">
          <a-select v-model:value="importSource">
            <a-select-option v-for="s in IMPORT_SOURCES" :key="s.value" :value="s.value">
              {{ s.label }}<span class="opt-desc">{{ s.desc }}</span>
            </a-select-option>
          </a-select>
        </a-form-item>
        <a-form-item label="导入条数">
          <a-input-number v-model:value="importSampleSize" :min="1" :max="895" style="width: 100%" />
        </a-form-item>
        <a-form-item label="导入到数据集">
          <a-auto-complete
            v-model:value="importDatasetName"
            :options="datasetOptions"
            :filter-option="filterDatasetOption"
            placeholder="选已有数据集，或输入新名（自动创建）"
            allow-clear
          />
          <div class="target-hint">{{ targetHint || '输入或选择目标数据集名称' }}</div>
        </a-form-item>
        <a-form-item label="语料归入文件集">
          <a-select
            v-model:value="importCollectionId"
            placeholder="自动：与数据集同名创建/复用"
            allow-clear
          >
            <a-select-option v-for="c in collections" :key="c.id" :value="c.id">
              {{ c.name }}<span class="opt-desc">{{ c.docCount ?? 0 }} 篇</span>
            </a-select-option>
          </a-select>
          <div class="target-hint">{{ collectionHint }}</div>
        </a-form-item>
      </a-form>
    </a-modal>
  </div>
</template>

<style scoped>
.ds-tab {
  display: flex;
  flex-direction: column;
}
/* 页头/筛选卡自带下边距，这里给表格卡之间补 12px 节奏 */
.ds-tab .table-card {
  margin-bottom: 12px;
}
/* 导入 dialog */
.import-form .opt-desc {
  margin-left: 6px;
  font-size: 11px;
  color: var(--color-ink-tertiary);
}
.target-hint {
  margin-top: 4px;
  font-size: 12px;
  color: var(--color-ink-tertiary);
  min-height: 18px;
}
:deep(.row-selected) {
  background: var(--color-primary-light) !important;
}
/* 分类列表头问号 tooltip */
.col-help {
  margin-left: 4px;
  font-size: 12px;
  color: var(--color-ink-tertiary);
  cursor: help;
}
.cat-tip-title {
  font-weight: 600;
  margin-bottom: 6px;
}
.cat-tip-row {
  font-size: 12px;
  line-height: 1.7;
}
/* 条目工具栏里的数据集名 */
.panel-name {
  font-size: 13px;
  font-weight: 600;
  color: var(--color-ink);
}
/* 触发条件提示文案 */
.filter-hint {
  font-size: 12px;
  color: var(--color-ink-tertiary);
}
/* 追加条目表单行（表格卡内、条目表上方）：浅底块 + 行首标签 */
.add-row {
  display: flex;
  gap: 8px;
  align-items: center;
  flex-wrap: wrap;
  margin: 12px 20px;
  padding: 10px 12px;
  border-radius: var(--radius-md);
  background: var(--color-surface-secondary);
}
.add-row-label {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 12px;
  font-weight: 500;
  color: var(--color-ink-secondary);
  white-space: nowrap;
}
.add-row-label :deep(.anticon) {
  color: var(--color-primary);
  font-size: 12px;
}
.add-q { flex: 2 1 220px; }
.add-expected { flex: 2 1 200px; }
.add-answer { flex: 3 1 260px; }
.select-hint {
  display: flex;
  justify-content: center;
  padding: 32px 24px;
  color: var(--color-ink-tertiary);
  font-size: 13px;
}
.ans-cell {
  display: block;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  color: var(--color-ink-secondary);
}
.muted {
  color: var(--color-ink-tertiary);
}
</style>
