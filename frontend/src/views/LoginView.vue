<script setup lang="ts">
import { reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import axios from 'axios'
import { UserOutlined, LockOutlined } from '@ant-design/icons-vue'
import { useAuthStore } from '../stores/auth'

const route = useRoute()
const router = useRouter()
const authStore = useAuthStore()

const form = reactive({
  username: '',
  password: '',
})

const submitting = ref(false)
const errorMessage = ref('')

async function onSubmit() {
  errorMessage.value = ''
  const username = form.username.trim()
  if (!username) {
    errorMessage.value = '请输入用户名'
    return
  }
  if (!form.password) {
    errorMessage.value = '请输入密码'
    return
  }

  submitting.value = true
  try {
    await authStore.login(username, form.password)
    const redirectParam = route.query.redirect
    if (typeof redirectParam === 'string' && redirectParam.startsWith('/') && redirectParam !== '/login') {
      await router.replace(redirectParam)
      return
    }
    if (authStore.hasModule('business')) {
      await router.replace('/')
      return
    }
    await router.replace('/admin/console')
  } catch (err: unknown) {
    if (axios.isAxiosError(err)) {
      const serverData = err.response?.data as { message?: string; error?: string } | undefined
      if (serverData && typeof serverData.message === 'string' && serverData.message) {
        errorMessage.value = serverData.message
      } else if (serverData && typeof serverData.error === 'string' && serverData.error) {
        errorMessage.value = serverData.error
      } else if (err.response?.status === 401 || err.response?.status === 403) {
        errorMessage.value = '用户名或密码错误'
      } else {
        errorMessage.value = '登录请求失败，请检查后端服务状态'
      }
    } else {
      errorMessage.value = '登录失败，请稍后重试'
    }
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <div class="login-page dot-grid">
    <div class="login-card">
      <div class="login-brand">
        <span class="brand-icon" aria-hidden="true">
          <svg viewBox="0 0 24 24" fill="none" xmlns="http://www.w3.org/2000/svg">
            <path d="M4.5 9.5V6.3c0-1 .8-1.8 1.8-1.8h3.2" stroke="currentColor" stroke-width="2.4" stroke-linecap="round" />
            <path d="M19.5 14.5v3.2c0 1-.8 1.8-1.8 1.8h-3.2" stroke="currentColor" stroke-width="2.4" stroke-linecap="round" />
            <circle cx="12" cy="12" r="2.5" fill="currentColor" />
          </svg>
        </span>
        <div>
          <span class="eyebrow">Sign In</span>
          <h1 class="login-title">{{ authStore.appName }}</h1>
        </div>
      </div>

      <p class="login-desc">使用平台账号登录工作台与管理控制台</p>

      <a-alert
        v-if="errorMessage"
        type="error"
        show-icon
        :message="errorMessage"
        class="login-alert"
      />

      <a-form layout="vertical" :model="form" @finish="onSubmit">
        <a-form-item label="用户名" name="username">
          <a-input
            v-model:value="form.username"
            size="large"
            placeholder="请输入用户名"
            autocomplete="username"
            allow-clear
          >
            <template #prefix>
              <UserOutlined class="field-icon" />
            </template>
          </a-input>
        </a-form-item>

        <a-form-item label="密码" name="password">
          <a-input-password
            v-model:value="form.password"
            size="large"
            placeholder="请输入密码"
            autocomplete="current-password"
          >
            <template #prefix>
              <LockOutlined class="field-icon" />
            </template>
          </a-input-password>
        </a-form-item>

        <a-form-item class="submit-row">
          <a-button
            type="primary"
            html-type="submit"
            size="large"
            block
            :loading="submitting"
          >
            登录
          </a-button>
        </a-form-item>
      </a-form>
    </div>
  </div>
</template>

<style scoped>
.login-page {
  min-height: 100vh;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 24px;
  background-color: var(--color-bg);
}

.login-card {
  width: 100%;
  max-width: 400px;
  background: var(--color-surface);
  border: 1px solid var(--color-border);
  border-radius: var(--radius-xl);
  padding: 32px 28px 24px;
  box-shadow: 0 12px 32px var(--color-shadow-md);
}

.login-brand {
  display: flex;
  align-items: center;
  gap: 14px;
  margin-bottom: 12px;
}

.brand-icon {
  width: 42px;
  height: 42px;
  border-radius: 10px;
  background: var(--color-primary);
  color: #fff;
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

.brand-icon svg {
  width: 24px;
  height: 24px;
}

.login-title {
  margin: 0;
  font-family: var(--font-display);
  font-size: 20px;
  font-weight: 700;
  color: var(--color-ink);
  line-height: 1.25;
}

.login-desc {
  margin: 0 0 20px;
  font-size: 13px;
  color: var(--color-ink-secondary);
}

.login-alert {
  margin-bottom: 16px;
}

.field-icon {
  color: var(--color-ink-tertiary);
}

.submit-row {
  margin-top: 8px;
  margin-bottom: 0;
}
</style>
