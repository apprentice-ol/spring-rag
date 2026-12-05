<script lang="ts" setup>
import type { TableColumnsType, TablePaginationConfig } from 'ant-design-vue';

import type { SystemApi } from '#/api';

import { computed, onMounted, reactive, ref } from 'vue';

import { Page } from '@vben/common-ui';
import { useUserStore } from '@vben/stores';

import {
  Alert,
  Button,
  Card,
  Form,
  FormItem,
  Input,
  Modal,
  Popconfirm,
  Select,
  SelectOption,
  Space,
  Table,
  Tag,
  Tooltip,
  message,
} from 'ant-design-vue';

import {
  assignUserRolesApi,
  createUserApi,
  disableUserApi,
  getRoleListApi,
  getUserListApi,
  resetUserPasswordApi,
  updateUserApi,
} from '#/api';

defineOptions({ name: 'SystemUser' });

const userStore = useUserStore();

// ---------- 列表与分页 ----------
const loading = ref(false);
const keyword = ref('');
const users = ref<SystemApi.UserView[]>([]);
const pagination = reactive({
  current: 1,
  pageSize: 20,
  total: 0,
});

const tablePagination = computed<TablePaginationConfig>(() => {
  return {
    current: pagination.current,
    pageSize: pagination.pageSize,
    showSizeChanger: true,
    showTotal: (total: number) => `共 ${total} 条`,
    total: pagination.total,
  };
});

async function loadUsers() {
  loading.value = true;
  try {
    const trimmed = keyword.value.trim();
    const params: SystemApi.UserListParams = {
      page: pagination.current,
      size: pagination.pageSize,
    };
    if (trimmed.length > 0) {
      params.keyword = trimmed;
    }
    const data = await getUserListApi(params);
    users.value = data.records || [];
    pagination.total = data.total;
  } finally {
    loading.value = false;
  }
}

function onSearch() {
  pagination.current = 1;
  loadUsers();
}

function onTableChange(pag: TablePaginationConfig) {
  pagination.current = pag.current ?? 1;
  pagination.pageSize = pag.pageSize ?? 20;
  loadUsers();
}

// ---------- 角色选项 ----------
const allRoles = ref<SystemApi.RoleView[]>([]);

const adminRoleId = computed<null | number>(() => {
  const adminRole = allRoles.value.find((role) => role.code === 'ADMIN');
  if (adminRole) {
    return adminRole.id;
  }
  return null;
});

async function loadRoles() {
  allRoles.value = await getRoleListApi();
}

function isCurrentUser(record: SystemApi.UserView): boolean {
  const current = userStore.userInfo;
  if (!current) {
    return false;
  }
  if (current.userId && String(record.id) === current.userId) {
    return true;
  }
  return current.username === record.username;
}

// ---------- 新建用户 ----------
const createOpen = ref(false);
const createSubmitting = ref(false);
const createForm = reactive({
  password: '',
  realName: '',
  roleIds: [] as number[],
  username: '',
});

function openCreate() {
  createForm.username = '';
  createForm.password = '';
  createForm.realName = '';
  createForm.roleIds = [];
  createOpen.value = true;
}

async function submitCreate() {
  const username = createForm.username.trim();
  const realName = createForm.realName.trim();
  if (!username || !createForm.password) {
    message.warning('用户名和密码不能为空');
    return;
  }
  if (!realName) {
    message.warning('真实姓名不能为空');
    return;
  }
  createSubmitting.value = true;
  try {
    await createUserApi({
      password: createForm.password,
      realName,
      roleIds: [...createForm.roleIds],
      username,
    });
    message.success('用户已创建');
    createOpen.value = false;
    await loadUsers();
  } finally {
    createSubmitting.value = false;
  }
}

// ---------- 编辑用户 ----------
const editOpen = ref(false);
const editSubmitting = ref(false);
const editTarget = ref<null | SystemApi.UserView>(null);
const editForm = reactive({
  realName: '',
  status: 1,
});

const editTargetIsSelf = computed(() => {
  if (!editTarget.value) {
    return false;
  }
  return isCurrentUser(editTarget.value);
});

function openEdit(record: SystemApi.UserView) {
  editTarget.value = record;
  editForm.realName = record.realName || '';
  editForm.status = record.status;
  editOpen.value = true;
}

async function submitEdit() {
  if (!editTarget.value) {
    return;
  }
  const realName = editForm.realName.trim();
  if (!realName) {
    message.warning('真实姓名不能为空');
    return;
  }
  editSubmitting.value = true;
  try {
    await updateUserApi(editTarget.value.id, {
      realName,
      status: editForm.status,
    });
    message.success('用户已更新');
    editOpen.value = false;
    await loadUsers();
  } finally {
    editSubmitting.value = false;
  }
}

// ---------- 分配角色 ----------
const assignOpen = ref(false);
const assignSubmitting = ref(false);
const assignTarget = ref<null | SystemApi.UserView>(null);
const assignRoleIds = ref<number[]>([]);

const mustKeepAdminRole = computed(() => {
  if (!assignTarget.value || !isCurrentUser(assignTarget.value)) {
    return false;
  }
  return assignTarget.value.roles.some((role) => role.code === 'ADMIN');
});

const assignRoleOptions = computed(() => {
  return allRoles.value.map((role) => {
    const locked = mustKeepAdminRole.value && role.code === 'ADMIN';
    return {
      disabled: locked,
      label: `${role.name}（${role.code}）`,
      value: role.id,
    };
  });
});

function openAssignRoles(record: SystemApi.UserView) {
  assignTarget.value = record;
  assignRoleIds.value = record.roles.map((role) => role.id);
  assignOpen.value = true;
}

async function submitAssignRoles() {
  if (!assignTarget.value) {
    return;
  }
  if (
    mustKeepAdminRole.value &&
    adminRoleId.value !== null &&
    !assignRoleIds.value.includes(adminRoleId.value)
  ) {
    message.warning('当前登录账号不能移除 ADMIN 角色');
    return;
  }
  assignSubmitting.value = true;
  try {
    await assignUserRolesApi(assignTarget.value.id, [...assignRoleIds.value]);
    message.success('角色已保存');
    assignOpen.value = false;
    await loadUsers();
  } finally {
    assignSubmitting.value = false;
  }
}

// ---------- 重置密码 ----------
const resetOpen = ref(false);
const resetSubmitting = ref(false);
const resetTarget = ref<null | SystemApi.UserView>(null);
const resetForm = reactive({
  confirmPassword: '',
  password: '',
});

function openResetPassword(record: SystemApi.UserView) {
  resetTarget.value = record;
  resetForm.password = '';
  resetForm.confirmPassword = '';
  resetOpen.value = true;
}

async function submitResetPassword() {
  if (!resetTarget.value) {
    return;
  }
  if (!resetForm.password) {
    message.warning('请输入新密码');
    return;
  }
  if (resetForm.password !== resetForm.confirmPassword) {
    message.warning('两次输入的密码不一致');
    return;
  }
  resetSubmitting.value = true;
  try {
    await resetUserPasswordApi(resetTarget.value.id, resetForm.password);
    message.success('密码已重置');
    resetOpen.value = false;
  } finally {
    resetSubmitting.value = false;
  }
}

// ---------- 停用用户 ----------
async function onDisable(record: SystemApi.UserView) {
  if (isCurrentUser(record)) {
    message.warning('不能停用当前登录用户');
    return;
  }
  await disableUserApi(record.id);
  message.success('用户已停用');
  await loadUsers();
}

const columns: TableColumnsType<SystemApi.UserView> = [
  { dataIndex: 'username', key: 'username', title: '用户名', width: 170 },
  { dataIndex: 'realName', key: 'realName', title: '真实姓名', width: 130 },
  { dataIndex: 'roles', key: 'roles', title: '角色', width: 220 },
  { dataIndex: 'status', key: 'status', title: '状态', width: 90 },
  {
    dataIndex: 'lastLoginAt',
    key: 'lastLoginAt',
    title: '最近登录',
    width: 180,
  },
  { dataIndex: 'createdAt', key: 'createdAt', title: '创建时间', width: 180 },
  { fixed: 'right', key: 'action', title: '操作', width: 280 },
];

onMounted(() => {
  loadRoles();
  loadUsers();
});
</script>

<template>
  <Page
    description="管理平台账号、分配角色与重置密码"
    title="用户管理"
  >
    <Card>
      <div class="mb-4 flex flex-wrap items-center justify-between gap-3">
        <div class="flex items-center gap-3">
          <Input
            v-model:value="keyword"
            allow-clear
            placeholder="搜索用户名 / 真实姓名"
            style="width: 260px"
            @press-enter="onSearch"
          />
          <Button type="primary" @click="onSearch">查询</Button>
        </div>
        <Button type="primary" @click="openCreate">新建用户</Button>
      </div>

      <Table
        :columns="columns"
        :data-source="users"
        :loading="loading"
        :pagination="tablePagination"
        :scroll="{ x: 1180 }"
        row-key="id"
        size="middle"
        @change="onTableChange"
      >
        <template #bodyCell="{ column, record }">
          <template v-if="column.key === 'username'">
            <Space :size="6">
              <span>{{ (record as SystemApi.UserView).username }}</span>
              <Tag
                v-if="isCurrentUser(record as SystemApi.UserView)"
                color="blue"
              >
                我
              </Tag>
            </Space>
          </template>

          <template v-else-if="column.key === 'roles'">
            <Space wrap>
              <Tag
                v-for="role in (record as SystemApi.UserView).roles"
                :key="role.id"
                color="geekblue"
              >
                {{ role.name || role.code }}
              </Tag>
              <span v-if="(record as SystemApi.UserView).roles.length === 0">
                -
              </span>
            </Space>
          </template>

          <template v-else-if="column.key === 'status'">
            <Tag
              v-if="(record as SystemApi.UserView).status === 1"
              color="green"
            >
              启用
            </Tag>
            <Tag v-else color="default">停用</Tag>
          </template>

          <template v-else-if="column.key === 'lastLoginAt'">
            {{ (record as SystemApi.UserView).lastLoginAt || '-' }}
          </template>

          <template v-else-if="column.key === 'createdAt'">
            {{ (record as SystemApi.UserView).createdAt || '-' }}
          </template>

          <template v-else-if="column.key === 'action'">
            <Space :size="4">
              <Button
                size="small"
                type="link"
                @click="openEdit(record as SystemApi.UserView)"
              >
                编辑
              </Button>
              <Button
                size="small"
                type="link"
                @click="openAssignRoles(record as SystemApi.UserView)"
              >
                分配角色
              </Button>
              <Button
                size="small"
                type="link"
                @click="openResetPassword(record as SystemApi.UserView)"
              >
                重置密码
              </Button>
              <Tooltip
                v-if="isCurrentUser(record as SystemApi.UserView)"
                title="不能停用当前登录账号"
              >
                <Button danger disabled size="small" type="link">停用</Button>
              </Tooltip>
              <Popconfirm
                v-else
                :disabled="(record as SystemApi.UserView).status === 0"
                title="确认停用该用户？"
                @confirm="onDisable(record as SystemApi.UserView)"
              >
                <Button
                  :disabled="(record as SystemApi.UserView).status === 0"
                  danger
                  size="small"
                  type="link"
                >
                  停用
                </Button>
              </Popconfirm>
            </Space>
          </template>
        </template>
      </Table>
    </Card>

    <!-- 新建用户 -->
    <Modal
      v-model:open="createOpen"
      :confirm-loading="createSubmitting"
      title="新建用户"
      @ok="submitCreate"
    >
      <Form layout="vertical">
        <FormItem label="用户名" required>
          <Input
            v-model:value="createForm.username"
            placeholder="请输入用户名"
          />
        </FormItem>
        <FormItem label="初始密码" required>
          <Input.Password
            v-model:value="createForm.password"
            placeholder="请输入初始密码"
          />
        </FormItem>
        <FormItem label="真实姓名" required>
          <Input
            v-model:value="createForm.realName"
            placeholder="请输入真实姓名"
          />
        </FormItem>
        <FormItem label="角色">
          <Select
            v-model:value="createForm.roleIds"
            allow-clear
            class="w-full"
            mode="multiple"
            placeholder="请选择角色"
          >
            <SelectOption
              v-for="role in allRoles"
              :key="role.id"
              :value="role.id"
            >
              {{ role.name }}（{{ role.code }}）
            </SelectOption>
          </Select>
        </FormItem>
      </Form>
    </Modal>

    <!-- 编辑用户 -->
    <Modal
      v-model:open="editOpen"
      :confirm-loading="editSubmitting"
      title="编辑用户"
      @ok="submitEdit"
    >
      <Form layout="vertical">
        <FormItem label="用户名">
          <Input :value="editTarget?.username || ''" disabled />
        </FormItem>
        <FormItem label="真实姓名" required>
          <Input
            v-model:value="editForm.realName"
            placeholder="请输入真实姓名"
          />
        </FormItem>
        <FormItem label="状态">
          <Select v-model:value="editForm.status" class="w-full">
            <SelectOption :value="1">启用</SelectOption>
            <SelectOption :disabled="editTargetIsSelf" :value="0">
              停用
            </SelectOption>
          </Select>
        </FormItem>
      </Form>
    </Modal>

    <!-- 分配角色 -->
    <Modal
      v-model:open="assignOpen"
      :confirm-loading="assignSubmitting"
      title="分配角色"
      @ok="submitAssignRoles"
    >
      <Alert
        v-if="mustKeepAdminRole"
        class="mb-4"
        message="当前登录账号不可移除 ADMIN 角色"
        show-icon
        type="info"
      />
      <Form layout="vertical">
        <FormItem label="目标用户">
          <Input
            :value="`${assignTarget?.realName || ''}（${assignTarget?.username || ''}）`"
            disabled
          />
        </FormItem>
        <FormItem label="已选角色">
          <Select
            v-model:value="assignRoleIds"
            :options="assignRoleOptions"
            class="w-full"
            mode="multiple"
            placeholder="请选择角色"
          />
        </FormItem>
      </Form>
    </Modal>

    <!-- 重置密码 -->
    <Modal
      v-model:open="resetOpen"
      :confirm-loading="resetSubmitting"
      title="重置密码"
      @ok="submitResetPassword"
    >
      <Form layout="vertical">
        <FormItem label="目标用户">
          <Input
            :value="`${resetTarget?.realName || ''}（${resetTarget?.username || ''}）`"
            disabled
          />
        </FormItem>
        <FormItem label="新密码" required>
          <Input.Password
            v-model:value="resetForm.password"
            placeholder="请输入新密码"
          />
        </FormItem>
        <FormItem label="确认新密码" required>
          <Input.Password
            v-model:value="resetForm.confirmPassword"
            placeholder="请再次输入新密码"
          />
        </FormItem>
      </Form>
    </Modal>
  </Page>
</template>
