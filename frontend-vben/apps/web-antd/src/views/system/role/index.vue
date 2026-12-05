<script lang="ts" setup>
import type { TableColumnsType } from 'ant-design-vue';
import type { DataNode } from 'ant-design-vue/es/tree';

import type { SystemApi } from '#/api';

import { onMounted, reactive, ref } from 'vue';

import { Page } from '@vben/common-ui';

import {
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
  Tree,
  message,
} from 'ant-design-vue';

import {
  assignRolePermissionsApi,
  createRoleApi,
  disableRoleApi,
  getPermissionTreeApi,
  getRoleListApi,
  updateRoleApi,
} from '#/api';

defineOptions({ name: 'SystemRole' });

const ROLE_CODE_PATTERN = /^[A-Z][A-Z0-9_]{1,63}$/;

interface PermissionTreeNode extends DataNode {
  children?: PermissionTreeNode[];
  key: number;
  permCode: string;
  permName: string;
  permType: 'BUTTON' | 'DIR' | 'MENU';
  title: string;
}

// ---------- 角色列表 ----------
const loading = ref(false);
const roles = ref<SystemApi.RoleView[]>([]);

function isBuiltinRole(role: SystemApi.RoleView): boolean {
  return role.builtin === true || role.builtin === 1;
}

function isBuiltinAdmin(role: SystemApi.RoleView): boolean {
  return isBuiltinRole(role) && role.code === 'ADMIN';
}

async function loadRoles() {
  loading.value = true;
  try {
    roles.value = await getRoleListApi();
  } finally {
    loading.value = false;
  }
}

// ---------- 新建角色 ----------
const createOpen = ref(false);
const createSubmitting = ref(false);
const createForm = reactive({
  code: '',
  name: '',
});

function openCreate() {
  createForm.code = '';
  createForm.name = '';
  createOpen.value = true;
}

function onCreateCodeChange() {
  createForm.code = createForm.code.toUpperCase();
}

async function submitCreate() {
  const code = createForm.code.trim().toUpperCase();
  const name = createForm.name.trim();
  createForm.code = code;

  if (!ROLE_CODE_PATTERN.test(code)) {
    message.warning(
      '角色编码须以大写字母开头，仅含大写字母、数字和下划线，长度 2~64 位',
    );
    return;
  }
  if (!name) {
    message.warning('角色名称不能为空');
    return;
  }
  createSubmitting.value = true;
  try {
    await createRoleApi({ code, name });
    message.success('角色已创建');
    createOpen.value = false;
    await loadRoles();
  } finally {
    createSubmitting.value = false;
  }
}

// ---------- 修改角色 ----------
const editOpen = ref(false);
const editSubmitting = ref(false);
const editTarget = ref<null | SystemApi.RoleView>(null);
const editForm = reactive({
  name: '',
  status: 1,
});

function openEdit(record: SystemApi.RoleView) {
  editTarget.value = record;
  editForm.name = record.name;
  editForm.status = record.status;
  editOpen.value = true;
}

async function submitEdit() {
  if (!editTarget.value) {
    return;
  }
  const name = editForm.name.trim();
  if (!name) {
    message.warning('角色名称不能为空');
    return;
  }
  editSubmitting.value = true;
  try {
    await updateRoleApi(editTarget.value.id, {
      name,
      status: editForm.status,
    });
    message.success('角色已更新');
    editOpen.value = false;
    await loadRoles();
  } finally {
    editSubmitting.value = false;
  }
}

// ---------- 停用角色 ----------
async function onDisable(record: SystemApi.RoleView) {
  await disableRoleApi(record.id);
  message.success('角色已停用');
  await loadRoles();
}

// ---------- 权限授权 ----------
const permOpen = ref(false);
const permLoading = ref(false);
const permSubmitting = ref(false);
const permTarget = ref<null | SystemApi.RoleView>(null);
const treeData = ref<PermissionTreeNode[]>([]);
const checkedKeys = ref<number[]>([]);
const halfCheckedKeys = ref<number[]>([]);

// 叶子节点集合与祖先映射，用于父子联动树回显及保存时补齐半选父节点
const leafIdSet = new Set<number>();
const ancestorMap = new Map<number, number[]>();

function buildTreeNodes(
  nodes: SystemApi.PermissionNode[],
  ancestors: number[],
): PermissionTreeNode[] {
  const result: PermissionTreeNode[] = [];
  for (const node of nodes) {
    ancestorMap.set(node.id, [...ancestors]);
    let childrenNodes: SystemApi.PermissionNode[] = [];
    if (Array.isArray(node.children)) {
      childrenNodes = node.children;
    }
    const mappedChildren = buildTreeNodes(childrenNodes, [
      ...ancestors,
      node.id,
    ]);
    if (mappedChildren.length === 0) {
      leafIdSet.add(node.id);
    }
    const treeNode: PermissionTreeNode = {
      key: node.id,
      permCode: node.code,
      permName: node.name,
      permType: node.type,
      title: `${node.name}（${node.code}）`,
    };
    if (mappedChildren.length > 0) {
      treeNode.children = mappedChildren;
    }
    result.push(treeNode);
  }
  return result;
}

async function ensurePermissionTreeLoaded() {
  if (treeData.value.length > 0) {
    return;
  }
  permLoading.value = true;
  try {
    const rawTree = await getPermissionTreeApi();
    leafIdSet.clear();
    ancestorMap.clear();
    treeData.value = buildTreeNodes(rawTree, []);
  } finally {
    permLoading.value = false;
  }
}

async function openPermissions(record: SystemApi.RoleView) {
  if (isBuiltinAdmin(record)) {
    return;
  }
  permTarget.value = record;
  permOpen.value = true;
  await ensurePermissionTreeLoaded();

  // 回显仅传叶子节点，避免父节点进入 checkedKeys 后导致其未授权子节点被联动全选
  const existingIds = record.permissionIds || [];
  const leafSelected: number[] = [];
  for (const id of existingIds) {
    if (leafIdSet.has(id)) {
      leafSelected.push(id);
    }
  }
  checkedKeys.value = leafSelected;
  halfCheckedKeys.value = [];
}

function onTreeCheck(
  checked:
    | Array<number | string>
    | { checked: Array<number | string>; halfChecked: Array<number | string> },
  info: { halfCheckedKeys?: Array<number | string> },
) {
  const nextChecked: number[] = [];
  if (Array.isArray(checked)) {
    for (const key of checked) {
      nextChecked.push(Number(key));
    }
  } else if (Array.isArray(checked.checked)) {
    for (const key of checked.checked) {
      nextChecked.push(Number(key));
    }
  }
  checkedKeys.value = nextChecked;

  const nextHalf: number[] = [];
  if (Array.isArray(info.halfCheckedKeys)) {
    for (const key of info.halfCheckedKeys) {
      nextHalf.push(Number(key));
    }
  }
  halfCheckedKeys.value = nextHalf;
}

async function submitPermissions() {
  if (!permTarget.value) {
    return;
  }
  const merged = new Set<number>();
  for (const id of checkedKeys.value) {
    merged.add(id);
    const ancestors = ancestorMap.get(id);
    if (ancestors) {
      for (const parentId of ancestors) {
        merged.add(parentId);
      }
    }
  }
  for (const id of halfCheckedKeys.value) {
    merged.add(id);
  }

  permSubmitting.value = true;
  try {
    await assignRolePermissionsApi(permTarget.value.id, Array.from(merged));
    message.success('权限已保存');
    permOpen.value = false;
    await loadRoles();
  } finally {
    permSubmitting.value = false;
  }
}

function permTypeLabel(type: 'BUTTON' | 'DIR' | 'MENU'): string {
  if (type === 'DIR') {
    return '目录';
  }
  if (type === 'MENU') {
    return '菜单';
  }
  return '按钮';
}

function permTypeColor(type: 'BUTTON' | 'DIR' | 'MENU'): string {
  if (type === 'DIR') {
    return 'purple';
  }
  if (type === 'MENU') {
    return 'blue';
  }
  return 'orange';
}

const columns: TableColumnsType<SystemApi.RoleView> = [
  { dataIndex: 'code', key: 'code', title: '编码', width: 180 },
  { dataIndex: 'name', key: 'name', title: '名称', width: 180 },
  { dataIndex: 'builtin', key: 'builtin', title: '类型', width: 110 },
  { dataIndex: 'userCount', key: 'userCount', title: '用户数', width: 100 },
  { dataIndex: 'status', key: 'status', title: '状态', width: 100 },
  { fixed: 'right', key: 'action', title: '操作', width: 220 },
];

onMounted(() => {
  loadRoles();
});
</script>

<template>
  <Page
    description="管理角色定义与功能权限树授权"
    title="角色管理"
  >
    <Card>
      <div class="mb-4 flex justify-end">
        <Button type="primary" @click="openCreate">新建角色</Button>
      </div>

      <Table
        :columns="columns"
        :data-source="roles"
        :loading="loading"
        :pagination="false"
        :scroll="{ x: 890 }"
        row-key="id"
        size="middle"
      >
        <template #bodyCell="{ column, record }">
          <template v-if="column.key === 'builtin'">
            <Tag
              v-if="isBuiltinRole(record as SystemApi.RoleView)"
              color="purple"
            >
              内置
            </Tag>
            <Tag v-else color="default">自定义</Tag>
          </template>

          <template v-else-if="column.key === 'status'">
            <Tag
              v-if="(record as SystemApi.RoleView).status === 1"
              color="green"
            >
              启用
            </Tag>
            <Tag v-else color="default">停用</Tag>
          </template>

          <template v-else-if="column.key === 'action'">
            <Space :size="4">
              <Button
                size="small"
                type="link"
                @click="openEdit(record as SystemApi.RoleView)"
              >
                修改
              </Button>
              <Tooltip
                v-if="isBuiltinAdmin(record as SystemApi.RoleView)"
                title="内置管理员拥有全部权限，不可修改"
              >
                <Button disabled size="small" type="link">授权</Button>
              </Tooltip>
              <Button
                v-else
                size="small"
                type="link"
                @click="openPermissions(record as SystemApi.RoleView)"
              >
                授权
              </Button>
              <Popconfirm
                v-if="!isBuiltinRole(record as SystemApi.RoleView)"
                :disabled="(record as SystemApi.RoleView).status === 0"
                title="确认停用该角色？"
                @confirm="onDisable(record as SystemApi.RoleView)"
              >
                <Button
                  :disabled="(record as SystemApi.RoleView).status === 0"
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

    <!-- 新建角色 -->
    <Modal
      v-model:open="createOpen"
      :confirm-loading="createSubmitting"
      title="新建角色"
      @ok="submitCreate"
    >
      <Form layout="vertical">
        <FormItem
          extra="大写字母开头，仅允许大写字母、数字与下划线（2~64 位），输入将自动转大写"
          label="角色编码"
          required
        >
          <Input
            v-model:value="createForm.code"
            placeholder="例如 KNOWLEDGE_EDITOR"
            @change="onCreateCodeChange"
          />
        </FormItem>
        <FormItem label="角色名称" required>
          <Input
            v-model:value="createForm.name"
            placeholder="例如 知识库编辑员"
          />
        </FormItem>
      </Form>
    </Modal>

    <!-- 修改角色 -->
    <Modal
      v-model:open="editOpen"
      :confirm-loading="editSubmitting"
      title="修改角色"
      @ok="submitEdit"
    >
      <Form layout="vertical">
        <FormItem label="角色编码">
          <Input :value="editTarget?.code || ''" disabled />
        </FormItem>
        <FormItem label="角色名称" required>
          <Input v-model:value="editForm.name" placeholder="请输入角色名称" />
        </FormItem>
        <FormItem label="状态">
          <Select v-model:value="editForm.status" class="w-full">
            <SelectOption :value="1">启用</SelectOption>
            <SelectOption :value="0">停用</SelectOption>
          </Select>
        </FormItem>
      </Form>
    </Modal>

    <!-- 角色授权 -->
    <Modal
      v-model:open="permOpen"
      :confirm-loading="permSubmitting"
      :title="`角色授权：${permTarget?.name || ''}（${permTarget?.code || ''}）`"
      :width="600"
      @ok="submitPermissions"
    >
      <div class="max-h-[60vh] overflow-y-auto py-2">
        <div v-if="permLoading" class="py-8 text-center text-muted-foreground">
          正在加载权限树...
        </div>
        <Tree
          v-else
          :checked-keys="checkedKeys"
          :tree-data="treeData"
          checkable
          default-expand-all
          @check="onTreeCheck"
        >
          <template #title="nodeData">
            <Space :size="6">
              <Tag :color="permTypeColor(nodeData.permType)">
                {{ permTypeLabel(nodeData.permType) }}
              </Tag>
              <span>{{ nodeData.permName }}</span>
              <span class="text-xs text-muted-foreground">
                {{ nodeData.permCode }}
              </span>
            </Space>
          </template>
        </Tree>
      </div>
    </Modal>
  </Page>
</template>
