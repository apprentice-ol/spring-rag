<script setup lang="ts">
import { ref, computed, watch } from 'vue'
import { message } from 'ant-design-vue'
import {
  getCollectionVisibility,
  updateCollectionVisibility,
  getDocumentVisibility,
  updateDocumentVisibility,
  listAclSubjects,
  type AclEntryView,
  type VisibilityView,
  type AclSubjects,
  type DocVisibility,
  type VisibilityUpdateReq,
} from '#/api/rag/visibility'
import { extractErrorMessage } from '#/utils/error';

/**
 * 可见范围与授权对话框：文件集 / 独立文件通用。
 * 公开 = 所有登录用户可检索查看；私有 = 仅上传者、授权的角色/用户和管理员。
 * 文件集内的文档跟随文件集设置（文档自己的设置此时不生效，后端会对集合内文档的独立设置返回 400）。
 */
const props = defineProps<{
  open: boolean
  targetType: 'COLLECTION' | 'DOCUMENT'
  targetId: string
  targetName: string
}>()
const emit = defineEmits<{ 'update:open': [boolean]; saved: [] }>()

const loading = ref(false)
const visibility = ref<DocVisibility>('PUBLIC')
const entries = ref<AclEntryView[]>([])
const subjects = ref<AclSubjects>({ roles: [], users: [] })

// ── 添加行：类型 → 具体对象 ──
const newType = ref<'ROLE' | 'USER'>('ROLE')
const newSubjectId = ref<string | undefined>(undefined)
const saving = ref(false)

const SUBJECT_TYPE_TEXT: Record<string, string> = { ROLE: '角色', USER: '用户' }

const typeLabel = computed(() => {
  if (props.targetType === 'COLLECTION') return '文件集'
  return '文档'
})

/** 用户展示名：realName 优先，兼容旧后端 displayName 字段 */
function userDisplayName(u: { displayName?: string; realName?: string; username: string }): string {
  if (u.realName) {
    return u.realName
  }
  if (u.displayName) {
    return u.displayName
  }
  return u.username
}

/** 下拉候选：已在本列表里的过滤掉 */
const subjectOptions = computed(() => {
  const used = new Set(entries.value.map((e) => e.subjectType + ':' + e.subjectId))
  const opts: Array<{ value: string; label: string }> = []
  if (newType.value === 'ROLE') {
    for (const r of subjects.value.roles) {
      if (!used.has('ROLE:' + r.id)) opts.push({ value: r.id, label: r.name || r.code })
    }
  } else {
    for (const u of subjects.value.users) {
      if (!used.has('USER:' + u.id)) {
        opts.push({ value: u.id, label: userDisplayName(u) })
      }
    }
  }
  return opts
})

function resetState() {
  visibility.value = 'PUBLIC'
  entries.value = []
  subjects.value = { roles: [], users: [] }
  newType.value = 'ROLE'
  newSubjectId.value = undefined
  saving.value = false
  loading.value = false
}

async function loadCurrent(): Promise<VisibilityView> {
  if (props.targetType === 'COLLECTION') {
    return getCollectionVisibility(props.targetId)
  }
  return getDocumentVisibility(props.targetId)
}

async function loadAll() {
  loading.value = true
  try {
    try {
      const view = await loadCurrent()
      visibility.value = view.visibility
      entries.value = view.acl.map((e) => ({ ...e }))
    } catch (e: unknown) {
      message.error(extractErrorMessage(e, '加载可见范围失败'))
    }
    try {
      subjects.value = await listAclSubjects()
    } catch {
      subjects.value = { roles: [], users: [] }
      message.error('授权对象列表加载失败')
    }
  } finally {
    loading.value = false
  }
}

watch(
  () => props.open,
  (op) => {
    if (op) loadAll()
    else resetState()
  },
)

function onNewTypeChange() {
  newSubjectId.value = undefined
}

function addEntry() {
  if (!newSubjectId.value) {
    message.warning('请选择要授权的对象')
    return
  }
  const name = subjectOptions.value.find((o) => o.value === newSubjectId.value)?.label || ''
  entries.value.push({ subjectType: newType.value, subjectId: newSubjectId.value, subjectName: name })
  newSubjectId.value = undefined
}

function removeEntry(entry: AclEntryView) {
  entries.value = entries.value.filter(
    (e) => !(e.subjectType === entry.subjectType && e.subjectId === entry.subjectId),
  )
}

async function save() {
  saving.value = true
  try {
    const body: VisibilityUpdateReq = {
      visibility: visibility.value,
      acl: entries.value.map((e) => ({ subjectType: e.subjectType, subjectId: e.subjectId })),
    }
    if (props.targetType === 'COLLECTION') {
      await updateCollectionVisibility(props.targetId, body)
    } else {
      await updateDocumentVisibility(props.targetId, body)
    }
    message.success('可见范围已保存')
    emit('update:open', false)
    emit('saved')
  } catch (e: unknown) {
    // 文档在文件集里时后端返回 400（提示去文件集上设置），原样展示
    message.error(extractErrorMessage(e, '保存失败'))
  } finally {
    saving.value = false
  }
}

</script>

<template>
  <a-modal
    :open="open"
    :title="`可见范围与授权 · ${typeLabel}「${targetName}」`"
    ok-text="保存"
    cancel-text="取消"
    :confirm-loading="saving"
    @update:open="(v: boolean) => emit('update:open', v)"
    @ok="save"
  >
    <a-spin :spinning="loading">
      <a-radio-group v-model:value="visibility" class="vm-radios">
        <a-radio value="PUBLIC" class="vm-radio">
          <div class="vm-radio-main">
            <div class="vm-radio-name">公开</div>
            <div class="vm-radio-desc">所有登录用户都能检索和查看</div>
          </div>
        </a-radio>
        <a-radio value="PRIVATE" class="vm-radio">
          <div class="vm-radio-main">
            <div class="vm-radio-name">私有</div>
            <div class="vm-radio-desc">只有你、下面授权的角色 / 用户和管理员可见</div>
          </div>
        </a-radio>
      </a-radio-group>
      <div v-if="targetType === 'COLLECTION'" class="vm-follow-hint">文件集内的文档跟随这里的设置</div>

      <div class="vm-acl">
        <div class="vm-acl-title">授权（仅私有生效）</div>
        <template v-if="visibility === 'PRIVATE'">
          <a-table
            :data-source="entries"
            :columns="[
              { title: '类型', key: 'subjectType', width: 80 },
              { title: '名称', key: 'subjectName' },
              { title: '操作', key: 'action', width: 70 },
            ]"
            :pagination="false"
            size="small"
            :row-key="(e: AclEntryView) => e.subjectType + ':' + e.subjectId"
          >
            <template #bodyCell="{ column, record }">
              <template v-if="column.key === 'subjectType'">
                <a-tag>{{ SUBJECT_TYPE_TEXT[record.subjectType] || record.subjectType }}</a-tag>
              </template>
              <template v-else-if="column.key === 'action'">
                <a-button type="link" size="small" danger @click="removeEntry(record as AclEntryView)">移除</a-button>
              </template>
            </template>
          </a-table>
          <div class="vm-acl-add">
            <a-select v-model:value="newType" style="width: 90px" @change="onNewTypeChange">
              <a-select-option value="ROLE">角色</a-select-option>
              <a-select-option value="USER">用户</a-select-option>
            </a-select>
            <a-select
              v-model:value="newSubjectId"
              :options="subjectOptions"
              placeholder="选择对象"
              show-search
              option-filter-prop="label"
              style="flex: 1"
            />
            <a-button type="primary" @click="addEntry">添加</a-button>
          </div>
        </template>
        <div v-else class="vm-acl-hint">公开状态对所有登录用户可见，无需配置授权</div>
      </div>
    </a-spin>
  </a-modal>
</template>

<style scoped>
.vm-radios {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.vm-radio {
  display: flex;
  align-items: flex-start;
  padding: 8px 10px;
  margin: 0;
  border: 1px solid var(--color-border-light);
  border-radius: var(--radius-md);
  transition: background 0.15s, border-color 0.15s;
}
.vm-radio:hover {
  background: var(--color-hover-bg);
}
.vm-radio.ant-radio-wrapper-checked,
.vm-radio:has(input:checked) {
  border-color: var(--color-primary);
  background: var(--color-hover-tint);
}
.vm-radio-name {
  font-size: 13px;
  color: var(--color-ink);
  line-height: 1.4;
}
.vm-radio-desc {
  font-size: 11.5px;
  color: var(--color-ink-tertiary);
  line-height: 1.5;
}
.vm-follow-hint {
  margin-top: 8px;
  font-size: 11.5px;
  color: var(--color-ink-tertiary);
  background: var(--color-surface-secondary);
  border-radius: var(--radius-sm);
  padding: 5px 10px;
}
.vm-acl {
  margin-top: 12px;
  border-top: 1px dashed var(--color-border-light);
  padding-top: 10px;
}
.vm-acl-title {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--color-ink-secondary);
  margin-bottom: 8px;
}
.vm-acl-add {
  display: flex;
  gap: 8px;
  margin-top: 8px;
}
.vm-acl-hint {
  font-size: 12px;
  color: var(--color-ink-tertiary);
  padding: 8px 10px;
  background: var(--color-surface-secondary);
  border-radius: var(--radius-sm);
}
</style>
