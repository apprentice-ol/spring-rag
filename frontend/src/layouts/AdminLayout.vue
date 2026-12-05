<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  ApiOutlined,
  ApartmentOutlined,
  BarChartOutlined,
  BugOutlined,
  DashboardOutlined,
  DeploymentUnitOutlined,
  DownOutlined,
  FileTextOutlined,
  FolderOpenOutlined,
  FundOutlined,
  KeyOutlined,
  LogoutOutlined,
  NodeIndexOutlined,
  RobotOutlined,
  SafetyOutlined,
  TeamOutlined,
  ThunderboltOutlined,
  UserOutlined,
} from '@ant-design/icons-vue'
import TopTabs, { type MainNavKey } from '../components/TopTabs.vue'
import ChangePasswordModal from '../components/ChangePasswordModal.vue'
import { useAuthStore } from '../stores/auth'

const route = useRoute()
const router = useRouter()
const authStore = useAuthStore()

const collapsed = ref(false)

const activeMenuKey = computed(() => {
  const path = route.path
  const prefix = '/admin/'
  if (!path.startsWith(prefix) || path.length <= prefix.length) {
    return 'console'
  }
  const rest = path.slice(prefix.length)
  // 系统管理是两级路径的菜单 key；其余页面取一级路径（如 /admin/eval/xxx → eval）
  if (rest.startsWith('system/users')) {
    return 'system/users'
  }
  if (rest.startsWith('system/roles')) {
    return 'system/roles'
  }
  const first = rest.split('/')[0]
  if (!first) {
    return 'console'
  }
  return first
})

const userDisplayName = computed(() => {
  if (!authStore.user) {
    return ''
  }
  if (authStore.user.displayName) {
    return authStore.user.displayName
  }
  return authStore.user.username
})

function onMainNav(key: MainNavKey) {
  if (key === 'chat' && authStore.hasModule('business')) {
    router.push('/')
    return
  }
  router.push('/admin/console')
}

function onMenuClick(info: { key: string | number }) {
  const key = String(info.key)
  router.push(`/admin/${key}`)
}

async function onLogout() {
  await authStore.logout()
  await router.replace('/login')
}

const pwdModalOpen = ref(false)

function onUserMenu(info: { key: string | number }) {
  const key = String(info.key)
  if (key === 'change-password') {
    pwdModalOpen.value = true
    return
  }
  if (key === 'logout') {
    void onLogout()
  }
}

onMounted(() => {
  import('../components/evalShared').then((m) => m.refreshParadigms())
})
</script>

<template>
  <a-layout class="admin-page">
    <a-layout-header class="admin-header">
      <TopTabs
        active="admin"
        :show-chat="authStore.hasModule('business')"
        :show-admin="true"
        :app-name="authStore.appName"
        @select="onMainNav"
      >
        <template #right>
          <span class="admin-sub">平台管理</span>
          <template v-if="authStore.authEnabled && authStore.user">
            <a-dropdown trigger="click">
              <div class="user-badge user-trigger">
                <UserOutlined />
                <span class="user-name">{{ userDisplayName }}</span>
                <a-tag v-for="role in authStore.user.roles" :key="role" color="blue" class="role-tag">{{ role }}</a-tag>
                <DownOutlined class="user-caret" />
              </div>
              <template #overlay>
                <a-menu @click="onUserMenu">
                  <a-menu-item key="change-password">
                    <template #icon><KeyOutlined /></template>
                    修改密码
                  </a-menu-item>
                  <a-menu-item key="logout">
                    <template #icon><LogoutOutlined /></template>
                    退出
                  </a-menu-item>
                </a-menu>
              </template>
            </a-dropdown>
          </template>
          <a-tag v-else-if="!authStore.authEnabled" color="default" class="mode-tag">免登模式</a-tag>
        </template>
      </TopTabs>
    </a-layout-header>

    <a-layout class="admin-body">
      <a-layout-sider
        v-model:collapsed="collapsed"
        collapsible
        :width="204"
        :collapsed-width="56"
        class="admin-sider"
        theme="light"
      >
        <!-- 菜单可见条件（模块 + 权限码）必须与 src/router/adminRoutes.ts 的 ADMIN_ROUTES 保持一致 -->
        <a-menu
          mode="inline"
          :selected-keys="[activeMenuKey]"
          class="admin-menu"
          @click="onMenuClick"
        >
          <a-menu-item-group title="脚手架控制台">
            <a-menu-item v-if="authStore.hasPermission('console:read')" key="console">
              <template #icon><DashboardOutlined /></template>
              <span>概览</span>
            </a-menu-item>
            <a-menu-item v-if="authStore.hasPermission('document:manage')" key="docs">
              <template #icon><FolderOpenOutlined /></template>
              <span>文档管理</span>
            </a-menu-item>
            <a-menu-item v-if="authStore.hasPermission('prompt:read')" key="prompt">
              <template #icon><FileTextOutlined /></template>
              <span>Prompt 资产</span>
            </a-menu-item>
            <a-menu-item v-if="authStore.hasPermission('eval:read')" key="eval">
              <template #icon><BarChartOutlined /></template>
              <span>评测看板</span>
            </a-menu-item>
            <a-menu-item v-if="authStore.hasPermission('eval:read')" key="badcase">
              <template #icon><BugOutlined /></template>
              <span>Bad Case 归集</span>
            </a-menu-item>
            <a-menu-item v-if="authStore.hasModule('observability') && authStore.hasPermission('observe:read')" key="observe">
              <template #icon><FundOutlined /></template>
              <span>可观测看板</span>
            </a-menu-item>
            <a-menu-item v-if="authStore.hasModule('mcp') && authStore.hasPermission('mcp:admin')" key="mcp">
              <template #icon><ApiOutlined /></template>
              <span>MCP 调试</span>
            </a-menu-item>
            <a-menu-item v-if="authStore.hasPermission('cache:manage')" key="cache">
              <template #icon><ThunderboltOutlined /></template>
              <span>缓存统计</span>
            </a-menu-item>
            <a-menu-item v-if="authStore.hasModule('observability') && authStore.hasPermission('observe:links')" key="trace">
              <template #icon><DeploymentUnitOutlined /></template>
              <span>链路外链</span>
            </a-menu-item>
          </a-menu-item-group>

          <a-menu-item-group
            v-if="authStore.hasModule('business') && (authStore.hasPermission('agent:compare:run') || authStore.hasPermission('agent:trace:read_all') || authStore.hasPermission('agent:registry:read'))"
            title="参考业务"
          >
            <a-menu-item v-if="authStore.hasPermission('agent:compare:run')" key="compare">
              <template #icon><RobotOutlined /></template>
              <span>Agent 对照</span>
            </a-menu-item>
            <a-menu-item v-if="authStore.hasPermission('agent:trace:read_all')" key="agent-traces">
              <template #icon><NodeIndexOutlined /></template>
              <span>Agent 轨迹</span>
            </a-menu-item>
            <a-menu-item v-if="authStore.hasPermission('agent:registry:read')" key="agents">
              <template #icon><ApartmentOutlined /></template>
              <span>Agent 清单</span>
            </a-menu-item>
          </a-menu-item-group>

          <a-menu-item-group
            v-if="authStore.hasPermission('system:user:manage') || authStore.hasPermission('system:role:manage')"
            title="系统管理"
          >
            <a-menu-item v-if="authStore.hasPermission('system:user:manage')" key="system/users">
              <template #icon><TeamOutlined /></template>
              <span>用户管理</span>
            </a-menu-item>
            <a-menu-item v-if="authStore.hasPermission('system:role:manage')" key="system/roles">
              <template #icon><SafetyOutlined /></template>
              <span>角色管理</span>
            </a-menu-item>
          </a-menu-item-group>
        </a-menu>
      </a-layout-sider>

      <a-layout-content class="admin-content">
        <router-view />
      </a-layout-content>
    </a-layout>

    <ChangePasswordModal v-model:open="pwdModalOpen" />
  </a-layout>
</template>

<style scoped>
.admin-page {
  height: 100vh;
  overflow: hidden;
  background: var(--color-bg);
}

.admin-header {
  display: flex;
  align-items: center;
  padding: 0;
  height: 48px;
  line-height: 48px;
  background: var(--color-surface);
  border-bottom: 1px solid var(--color-border);
  flex-shrink: 0;
}

.admin-body {
  min-height: 0;
  flex: 1;
}

.admin-sub {
  font-size: 12px;
  color: var(--color-ink-tertiary);
}

.user-badge {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12.5px;
  color: var(--color-ink);
  line-height: 1;
}

.user-name {
  font-weight: 500;
}

.role-tag,
.mode-tag {
  margin-inline-end: 0;
  line-height: 18px;
  font-size: 11px;
}

/* 用户徽标作为下拉触发器：可点、悬停有反馈 */
.user-trigger {
  cursor: pointer;
  padding: 4px 8px;
  border-radius: var(--radius-md);
}

.user-trigger:hover {
  background: var(--color-hover-bg);
}

.user-caret {
  font-size: 10px;
  color: var(--color-ink-tertiary);
}

.admin-sider {
  border-right: 1px solid var(--color-border);
  background: var(--color-surface);
  flex-shrink: 0;
  overflow-y: auto;
}

.admin-menu {
  border-inline-end: none !important;
  padding-top: 6px;
}

.admin-menu :deep(.ant-menu-item-group-title) {
  font-size: 11px;
  font-weight: 600;
  letter-spacing: 0.04em;
  color: var(--color-ink-tertiary);
  padding: 10px 16px 4px;
}

.admin-content {
  min-width: 0;
  overflow: hidden;
  background: var(--color-bg);
}

@media (max-width: 768px) {
  .admin-sub,
  .user-name {
    display: none;
  }
}
</style>
