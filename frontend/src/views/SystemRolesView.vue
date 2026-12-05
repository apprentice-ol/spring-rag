<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { PlusOutlined, ReloadOutlined } from '@ant-design/icons-vue'
import { message, Modal } from 'ant-design-vue'
import {
  createRole,
  deleteRole,
  listPermissions,
  listRoles,
  updateRole,
  type PermissionView,
  type RoleView,
} from '../api/system'

/**
 * 角色管理（需要 system:role:manage；列表接口有 system:user:manage 也能读）：
 * 角色 CRUD + 权限矩阵（按权限分组分块勾选）。
 * 内置 ADMIN 不可改（名称、描述、权限全部只读）；其他内置角色不显示删除。
 */

interface ErrResp { response?: { data?: { message?: string } } }

/** 契约要求的角色码格式：大写字母开头，只能含大写字母 / 数字 / 下划线，共 2～64 位 */
const ROLE_CODE_PATTERN = /^[A-Z][A-Z0-9_]{1,63}$/

// ── 列表 ──
const rows = ref<RoleView[]>([])
const loading = ref(false)

const columns = [
  { title: '角色码', dataIndex: 'code', key: 'code', width: 160 },
  { title: '名称', dataIndex: 'name', key: 'name', width: 160, ellipsis: true },
  { title: '描述', dataIndex: 'description', key: 'description', ellipsis: true },
  { title: '用户数', dataIndex: 'userCount', key: 'userCount', width: 90 },
  { title: '类型', key: 'builtIn', width: 100 },
  { title: '操作', key: 'action', width: 170, fixed: 'right' as const },
]

async function load() {
  loading.value = true
  try {
    rows.value = await listRoles()
  } catch (e: unknown) {
    rows.value = []
    message.error((e as ErrResp)?.response?.data?.message || '加载角色列表失败')
  } finally {
    loading.value = false
  }
}

// ── 权限全集（按分组分块；后端按分组顺序返回） ──
const permissions = ref<PermissionView[]>([])

const permissionGroups = computed(() => {
  const groups: Array<{ group: string; items: PermissionView[] }> = []
  const byGroup = new Map<string, { group: string; items: PermissionView[] }>()
  for (const p of permissions.value) {
    let bucket = byGroup.get(p.group)
    if (!bucket) {
      bucket = { group: p.group, items: [] }
      byGroup.set(p.group, bucket)
      groups.push(bucket)
    }
    bucket.items.push(p)
  }
  return groups
})

// ── 新建角色 ──
const createOpen = ref(false)
const creating = ref(false)
const createCode = ref('')
const createName = ref('')
const createDescription = ref('')

// 角色码输入即转大写（契约只允许大写形式）
watch(createCode, (value) => {
  const upper = value.toUpperCase()
  if (upper !== value) {
    createCode.value = upper
  }
})

function openCreate() {
  createCode.value = ''
  createName.value = ''
  createDescription.value = ''
  createOpen.value = true
}

async function submitCreate() {
  const code = createCode.value.trim()
  const name = createName.value.trim()
  if (!code) {
    message.warning('请输入角色码')
    return
  }
  if (!ROLE_CODE_PATTERN.test(code)) {
    message.warning('角色码格式不正确：以大写字母开头，2～64 个字符，只能包含大写字母、数字和下划线')
    return
  }
  if (!name) {
    message.warning('请输入角色名称')
    return
  }
  creating.value = true
  try {
    // 新建时权限为空，创建后在「编辑权限」里勾选
    await createRole({ code, name, description: createDescription.value.trim(), permissions: [] })
    createOpen.value = false
    message.success('角色已创建')
    load()
  } catch (e: unknown) {
    message.error((e as ErrResp)?.response?.data?.message || '创建角色失败')
  } finally {
    creating.value = false
  }
}

// ── 编辑权限（名称 + 描述 + 权限矩阵） ──
const editOpen = ref(false)
const editing = ref<RoleView | null>(null)
const editingSaving = ref(false)
const editName = ref('')
const editDescription = ref('')
const editPerms = ref<string[]>([])

const isAdminRole = computed(() => editing.value?.builtIn === true && editing.value?.code === 'ADMIN')

function hasPerm(code: string): boolean {
  return editPerms.value.includes(code)
}

function togglePerm(code: string) {
  if (isAdminRole.value) {
    return
  }
  const idx = editPerms.value.indexOf(code)
  if (idx >= 0) {
    editPerms.value.splice(idx, 1)
  } else {
    editPerms.value.push(code)
  }
}

function openEdit(record: RoleView) {
  editing.value = record
  editName.value = record.name
  editDescription.value = record.description || ''
  editPerms.value = [...record.permissions]
  editOpen.value = true
}

async function submitEdit() {
  if (!editing.value) {
    return
  }
  const name = editName.value.trim()
  if (!name) {
    message.warning('请输入角色名称')
    return
  }
  // 提交时保持 listPermissions 返回的顺序
  const selected = permissions.value
    .filter((p) => editPerms.value.includes(p.code))
    .map((p) => p.code)
  editingSaving.value = true
  try {
    await updateRole(editing.value.id, {
      name,
      description: editDescription.value.trim(),
      permissions: selected,
    })
    editOpen.value = false
    message.success('角色已更新')
    load()
  } catch (e: unknown) {
    message.error((e as ErrResp)?.response?.data?.message || '更新角色失败')
  } finally {
    editingSaving.value = false
  }
}

// ── 删除 ──
function onDelete(record: RoleView) {
  Modal.confirm({
    title: `删除角色「${record.name}」？`,
    content: '删除后不可恢复；角色下还有用户时无法删除。',
    okText: '删除',
    okType: 'danger',
    cancelText: '取消',
    async onOk() {
      try {
        await deleteRole(record.id)
        message.success('角色已删除')
        load()
      } catch (e: unknown) {
        message.error((e as ErrResp)?.response?.data?.message || '删除失败')
      }
    },
  })
}

onMounted(async () => {
  permissions.value = await listPermissions().catch(() => [])
  await load()
})
</script>

<template>
  <div class="system-roles page-scroll">
    <div class="page-header">
      <div>
        <div class="page-title">角色管理</div>
        <div class="page-desc">角色与权限矩阵：新建自定义角色、勾选各分组的权限码</div>
      </div>
      <div class="page-actions">
        <a-button type="primary" @click="openCreate"><template #icon><PlusOutlined /></template>新建角色</a-button>
        <a-button @click="load"><template #icon><ReloadOutlined /></template>刷新</a-button>
      </div>
    </div>

    <div class="table-card">
      <a-table
        :data-source="rows"
        :columns="columns"
        :loading="loading"
        :pagination="false"
        size="middle"
        row-key="id"
        :scroll="{ x: 960 }"
      >
        <template #bodyCell="{ column, record }">
          <template v-if="column.key === 'code'">
            <span class="mono">{{ record.code }}</span>
          </template>
          <template v-else-if="column.key === 'userCount'">
            <span class="num">{{ record.userCount }}</span>
          </template>
          <template v-else-if="column.key === 'builtIn'">
            <a-tag v-if="record.builtIn" color="purple">内置</a-tag>
            <a-tag v-else color="default">自定义</a-tag>
          </template>
          <template v-else-if="column.key === 'action'">
            <a-button type="link" size="small" @click="openEdit(record)">编辑权限</a-button>
            <a-button v-if="!record.builtIn" type="link" size="small" danger @click="onDelete(record)">删除</a-button>
          </template>
        </template>
      </a-table>
    </div>

    <!-- 新建角色 -->
    <a-modal
      v-model:open="createOpen"
      title="新建角色"
      :confirm-loading="creating"
      ok-text="创建"
      cancel-text="取消"
      @ok="submitCreate"
    >
      <a-form layout="vertical">
        <a-form-item label="角色码（必填，自动转大写）" name="code">
          <a-input v-model:value="createCode" placeholder="如 OPS_LEAD" />
          <div class="field-hint">以大写字母开头，2～64 个字符，只能包含大写字母、数字和下划线</div>
        </a-form-item>
        <a-form-item label="角色名称（必填）" name="name">
          <a-input v-model:value="createName" placeholder="界面上展示的角色名" />
        </a-form-item>
        <a-form-item label="描述" name="description">
          <a-textarea v-model:value="createDescription" :rows="2" placeholder="这个角色能做什么（可选）" />
        </a-form-item>
        <div class="field-hint">创建后通过「编辑权限」勾选该角色的权限</div>
      </a-form>
    </a-modal>

    <!-- 编辑权限：名称 + 描述 + 权限矩阵 -->
    <a-modal
      v-model:open="editOpen"
      title="编辑权限"
      width="720px"
      :confirm-loading="editingSaving"
      :ok-button-props="{ disabled: isAdminRole }"
      ok-text="保存"
      cancel-text="取消"
      @ok="submitEdit"
    >
      <a-alert
        v-if="isAdminRole"
        type="warning"
        show-icon
        message="内置管理员角色拥有全部权限，不可修改"
        class="role-alert"
      />
      <a-form layout="vertical">
        <a-form-item label="角色名称（必填）" name="name">
          <a-input v-model:value="editName" placeholder="界面上展示的角色名" :disabled="isAdminRole" />
        </a-form-item>
        <a-form-item label="描述" name="description">
          <a-textarea v-model:value="editDescription" :rows="2" placeholder="这个角色能做什么（可选）" :disabled="isAdminRole" />
        </a-form-item>
      </a-form>
      <div class="perm-matrix">
        <div v-for="g in permissionGroups" :key="g.group" class="perm-group">
          <div class="perm-group-title">{{ g.group }}</div>
          <div class="perm-list">
            <label v-for="p in g.items" :key="p.code" class="perm-item">
              <a-checkbox :checked="hasPerm(p.code)" :disabled="isAdminRole" @change="togglePerm(p.code)" />
              <span class="perm-desc">{{ p.description }}</span>
              <span class="perm-code mono">{{ p.code }}</span>
            </label>
          </div>
        </div>
        <div v-if="!permissionGroups.length" class="perm-empty">权限清单加载失败，刷新页面后重试</div>
      </div>
    </a-modal>
  </div>
</template>

<style scoped>
.mono {
  font-family: var(--font-display, monospace);
}

.field-hint {
  margin-top: 4px;
  font-size: 11.5px;
  color: var(--color-ink-tertiary);
}

.role-alert {
  margin-bottom: 12px;
}

/* 权限矩阵：按分组分块，块内多列勾选 */
.perm-matrix {
  border-top: 1px dashed var(--color-border-light);
  padding-top: 10px;
  max-height: 380px;
  overflow-y: auto;
}

.perm-group {
  margin-bottom: 12px;
}

.perm-group-title {
  font-size: 11px;
  font-weight: 600;
  letter-spacing: 0.04em;
  color: var(--color-ink-tertiary);
  margin-bottom: 6px;
}

.perm-list {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 6px 16px;
}

.perm-item {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
  cursor: pointer;
}

.perm-desc {
  font-size: 12.5px;
  color: var(--color-ink);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.perm-code {
  margin-left: auto;
  font-size: 10.5px;
  color: var(--color-ink-tertiary);
  flex-shrink: 0;
}

.perm-empty {
  font-size: 12px;
  color: var(--color-ink-tertiary);
  padding: 10px;
  background: var(--color-surface-secondary);
  border-radius: var(--radius-sm);
}
</style>
