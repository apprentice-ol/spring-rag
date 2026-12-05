<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { PlusOutlined, ReloadOutlined, SearchOutlined } from '@ant-design/icons-vue'
import { message } from 'ant-design-vue'
import {
  createUser,
  listRoles,
  pageUsers,
  resetUserPassword,
  setUserEnabled,
  updateUser,
  type RoleView,
  type UserView,
} from '../api/system'
import { useAuthStore } from '../stores/auth'
import { fmtTime } from '../utils/format'

/**
 * 用户管理（需要 system:user:manage）：账号列表、新建用户、分配角色、
 * 启用/停用、重置密码。自己的这一行不允许停用、不允许取消 ADMIN 角色（与后端保护一致）。
 */

interface ErrResp { response?: { data?: { message?: string } } }

const authStore = useAuthStore()

// ── 列表 ──
const rows = ref<UserView[]>([])
const loading = ref(false)
const total = ref(0)
const page = ref(1)
const pageSize = ref(20)
const keyword = ref('')

const pagination = computed(() => ({
  current: page.value,
  pageSize: pageSize.value,
  total: total.value,
  showSizeChanger: true,
  pageSizeOptions: ['10', '20', '50'],
  showTotal: (t: number) => `共 ${t} 条`,
}))

const columns = [
  { title: '用户名', dataIndex: 'username', key: 'username', width: 200 },
  { title: '显示名', dataIndex: 'displayName', key: 'displayName', width: 160, ellipsis: true },
  { title: '角色', key: 'roles' },
  { title: '状态', key: 'enabled', width: 150 },
  { title: '创建时间', dataIndex: 'createdAt', key: 'createdAt', width: 160 },
  { title: '操作', key: 'action', width: 170, fixed: 'right' as const },
]

function isSelf(record: UserView): boolean {
  return authStore.user?.username === record.username
}

async function load() {
  loading.value = true
  try {
    const res = await pageUsers({
      page: page.value,
      size: pageSize.value,
      keyword: keyword.value.trim() || undefined,
    })
    rows.value = res.records
    total.value = res.total
  } catch (e: unknown) {
    rows.value = []
    total.value = 0
    message.error((e as ErrResp)?.response?.data?.message || '加载用户列表失败')
  } finally {
    loading.value = false
  }
}

function onFilter() {
  page.value = 1
  load()
}

function onTableChange(pag: { current?: number; pageSize?: number }) {
  page.value = pag.current ?? 1
  pageSize.value = pag.pageSize ?? 20
  load()
}

// ── 启用 / 停用：失败（如「不能停用自己」）时本地未动过，无需回滚 ──
const togglingId = ref<number | null>(null)

async function onToggleEnabled(record: UserView, checked: string | number | boolean) {
  const enabled = checked === true
  togglingId.value = record.id
  try {
    const updated = await setUserEnabled(record.id, enabled)
    const idx = rows.value.findIndex((r) => r.id === record.id)
    if (idx >= 0) {
      rows.value[idx] = updated
    }
    if (enabled) {
      message.success('已启用')
    } else {
      message.success('已停用')
    }
  } catch (e: unknown) {
    message.error((e as ErrResp)?.response?.data?.message || '操作失败')
  } finally {
    togglingId.value = null
  }
}

// ── 角色下拉数据 ──
const roles = ref<RoleView[]>([])

const roleOptions = computed(() =>
  roles.value.map((r) => ({ value: r.code, label: `${r.name}（${r.code}）` })))

// ── 新建用户 ──
const createOpen = ref(false)
const creating = ref(false)
const formUsername = ref('')
const formDisplayName = ref('')
const formPassword = ref('')
const formRoleCodes = ref<string[]>([])

function openCreate() {
  formUsername.value = ''
  formDisplayName.value = ''
  formPassword.value = ''
  formRoleCodes.value = []
  createOpen.value = true
}

async function submitCreate() {
  const username = formUsername.value.trim()
  const displayName = formDisplayName.value.trim()
  if (!username) {
    message.warning('请输入用户名')
    return
  }
  if (!displayName) {
    message.warning('请输入显示名')
    return
  }
  if (formPassword.value.length < 6 || formPassword.value.length > 72) {
    message.warning('初始密码长度需在 6～72 个字符之间')
    return
  }
  if (!formRoleCodes.value.length) {
    message.warning('请至少选择一个角色')
    return
  }
  creating.value = true
  try {
    await createUser({
      username,
      displayName,
      password: formPassword.value,
      roleCodes: formRoleCodes.value,
    })
    createOpen.value = false
    message.success('用户已创建')
    load()
  } catch (e: unknown) {
    message.error((e as ErrResp)?.response?.data?.message || '创建用户失败')
  } finally {
    creating.value = false
  }
}

// ── 编辑（显示名 + 角色）；自己这一行不能取消 ADMIN ──
const editOpen = ref(false)
const editing = ref<UserView | null>(null)
const editingSaving = ref(false)
const editDisplayName = ref('')
const editRoleCodes = ref<string[]>([])

const editTitle = computed(() => {
  if (editing.value) {
    return `编辑用户：${editing.value.username}`
  }
  return '编辑用户'
})

const editRoleOptions = computed(() =>
  roleOptions.value.map((o) => {
    if (editing.value && isSelf(editing.value) && o.value === 'ADMIN') {
      return { ...o, disabled: true }
    }
    return o
  }))

function openEdit(record: UserView) {
  editing.value = record
  editDisplayName.value = record.displayName
  editRoleCodes.value = record.roles.map((r) => r.code)
  editOpen.value = true
}

async function submitEdit() {
  if (!editing.value) {
    return
  }
  const displayName = editDisplayName.value.trim()
  if (!displayName) {
    message.warning('请输入显示名')
    return
  }
  if (!editRoleCodes.value.length) {
    message.warning('请至少选择一个角色')
    return
  }
  editingSaving.value = true
  try {
    await updateUser(editing.value.id, { displayName, roleCodes: editRoleCodes.value })
    editOpen.value = false
    message.success('用户已更新')
    load()
  } catch (e: unknown) {
    message.error((e as ErrResp)?.response?.data?.message || '更新用户失败')
  } finally {
    editingSaving.value = false
  }
}

// ── 重置密码 ──
const resetOpen = ref(false)
const resetting = ref(false)
const resetTarget = ref<UserView | null>(null)
const resetPassword = ref('')

const resetTitle = computed(() => {
  if (resetTarget.value) {
    return `重置密码：${resetTarget.value.username}`
  }
  return '重置密码'
})

function openReset(record: UserView) {
  resetTarget.value = record
  resetPassword.value = ''
  resetOpen.value = true
}

async function submitReset() {
  if (!resetTarget.value) {
    return
  }
  if (resetPassword.value.length < 6 || resetPassword.value.length > 72) {
    message.warning('新密码长度需在 6～72 个字符之间')
    return
  }
  resetting.value = true
  try {
    await resetUserPassword(resetTarget.value.id, resetPassword.value)
    resetOpen.value = false
    message.success('密码已重置')
  } catch (e: unknown) {
    message.error((e as ErrResp)?.response?.data?.message || '重置密码失败')
  } finally {
    resetting.value = false
  }
}

onMounted(async () => {
  roles.value = await listRoles().catch(() => [])
  await load()
})
</script>

<template>
  <div class="system-users page-scroll">
    <div class="page-header">
      <div>
        <div class="page-title">用户管理</div>
        <div class="page-desc">平台账号管理：创建账号、分配角色、启用 / 停用、重置密码</div>
      </div>
      <div class="page-actions">
        <a-button type="primary" @click="openCreate"><template #icon><PlusOutlined /></template>新建用户</a-button>
        <a-button @click="load"><template #icon><ReloadOutlined /></template>刷新</a-button>
      </div>
    </div>

    <div class="filter-card">
      <div class="filter-row">
        <div class="filter-item">
          <span class="filter-label">关键词</span>
          <a-input
            v-model:value="keyword"
            placeholder="用户名 / 显示名"
            allow-clear
            class="w-lg"
            @press-enter="onFilter"
          />
        </div>
        <div class="filter-actions">
          <a-button type="primary" @click="onFilter">
            <template #icon><SearchOutlined /></template>查询
          </a-button>
        </div>
      </div>
    </div>

    <div class="table-card">
      <a-table
        :data-source="rows"
        :columns="columns"
        :loading="loading"
        :pagination="pagination"
        @change="onTableChange"
        size="middle"
        row-key="id"
        :scroll="{ x: 960 }"
      >
        <template #bodyCell="{ column, record }">
          <template v-if="column.key === 'username'">
            <span class="mono">{{ record.username }}</span>
            <a-tag v-if="isSelf(record)" color="blue" class="self-tag">我</a-tag>
          </template>
          <template v-else-if="column.key === 'roles'">
            <template v-if="record.roles && record.roles.length">
              <a-tag v-for="r in record.roles" :key="r.id" color="blue">{{ r.name }}</a-tag>
            </template>
            <span v-else class="muted">未分配角色</span>
          </template>
          <template v-else-if="column.key === 'enabled'">
            <a-switch
              :checked="record.enabled"
              :loading="togglingId === record.id"
              :disabled="isSelf(record)"
              checked-children="启用"
              un-checked-children="停用"
              @change="(checked: string | number | boolean) => onToggleEnabled(record, checked)"
            />
            <span v-if="isSelf(record)" class="self-hint">不能停用自己</span>
          </template>
          <template v-else-if="column.key === 'createdAt'">
            <span class="num">{{ fmtTime(record.createdAt) }}</span>
          </template>
          <template v-else-if="column.key === 'action'">
            <a-button type="link" size="small" @click="openEdit(record)">编辑</a-button>
            <a-button type="link" size="small" @click="openReset(record)">重置密码</a-button>
          </template>
        </template>
      </a-table>
    </div>

    <!-- 新建用户 -->
    <a-modal
      v-model:open="createOpen"
      title="新建用户"
      :confirm-loading="creating"
      ok-text="创建"
      cancel-text="取消"
      @ok="submitCreate"
    >
      <a-form layout="vertical">
        <a-form-item label="用户名（必填）" name="username">
          <a-input v-model:value="formUsername" placeholder="登录用户名" />
        </a-form-item>
        <a-form-item label="显示名（必填）" name="displayName">
          <a-input v-model:value="formDisplayName" placeholder="界面上展示的名字" />
        </a-form-item>
        <a-form-item label="初始密码（必填，6～72 个字符）" name="password">
          <a-input-password v-model:value="formPassword" placeholder="初始密码" autocomplete="new-password" />
        </a-form-item>
        <a-form-item label="角色（至少选一个）" name="roleCodes">
          <a-select
            v-model:value="formRoleCodes"
            mode="multiple"
            placeholder="选择角色"
            :options="roleOptions"
          />
        </a-form-item>
      </a-form>
    </a-modal>

    <!-- 编辑用户 -->
    <a-modal
      v-model:open="editOpen"
      :title="editTitle"
      :confirm-loading="editingSaving"
      ok-text="保存"
      cancel-text="取消"
      @ok="submitEdit"
    >
      <a-form layout="vertical">
        <a-form-item label="显示名（必填）" name="displayName">
          <a-input v-model:value="editDisplayName" placeholder="界面上展示的名字" />
        </a-form-item>
        <a-form-item label="角色（至少选一个）" name="roleCodes">
          <a-select
            v-model:value="editRoleCodes"
            mode="multiple"
            placeholder="选择角色"
            :options="editRoleOptions"
          />
        </a-form-item>
        <div v-if="editing && isSelf(editing)" class="self-note">不能移除自己的 ADMIN 角色</div>
      </a-form>
    </a-modal>

    <!-- 重置密码 -->
    <a-modal
      v-model:open="resetOpen"
      :title="resetTitle"
      :confirm-loading="resetting"
      ok-text="重置"
      cancel-text="取消"
      @ok="submitReset"
    >
      <a-form layout="vertical">
        <a-form-item label="新密码（6～72 个字符）" name="newPassword">
          <a-input-password v-model:value="resetPassword" placeholder="请输入新密码" autocomplete="new-password" />
        </a-form-item>
      </a-form>
    </a-modal>
  </div>
</template>

<style scoped>
.mono {
  font-family: var(--font-display, monospace);
}

.muted {
  color: var(--color-ink-tertiary);
}

.self-tag {
  margin-left: 6px;
  margin-inline-end: 0;
}

.self-hint {
  margin-left: 8px;
  font-size: 11.5px;
  color: var(--color-ink-tertiary);
}

.self-note {
  font-size: 12px;
  color: var(--color-ink-tertiary);
  background: var(--color-surface-secondary);
  border-radius: var(--radius-sm);
  padding: 6px 10px;
}
</style>
