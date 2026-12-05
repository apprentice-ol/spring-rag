<script setup lang="ts">
import { ref, watch } from 'vue'
import { message } from 'ant-design-vue'
import { changePassword } from '../api/auth'

interface ErrResp { response?: { data?: { message?: string } } }

const props = defineProps<{ open: boolean }>()
const emit = defineEmits<{ (e: 'update:open', value: boolean): void }>()

const oldPassword = ref('')
const newPassword = ref('')
const confirmPassword = ref('')
const submitting = ref(false)

// 每次打开都清空输入，避免上一次提交过的密码残留
watch(
  () => props.open,
  (open) => {
    if (open) {
      oldPassword.value = ''
      newPassword.value = ''
      confirmPassword.value = ''
      submitting.value = false
    }
  },
)

function close() {
  emit('update:open', false)
}

async function onSubmit() {
  if (!oldPassword.value) {
    message.warning('请输入原密码')
    return
  }
  if (newPassword.value.length < 6 || newPassword.value.length > 72) {
    message.warning('新密码长度需在 6～72 个字符之间')
    return
  }
  if (newPassword.value !== confirmPassword.value) {
    message.warning('两次输入的新密码不一致')
    return
  }
  submitting.value = true
  try {
    await changePassword(oldPassword.value, newPassword.value)
    message.success('密码修改成功')
    close()
  } catch (e: unknown) {
    message.error((e as ErrResp)?.response?.data?.message || '修改密码失败')
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <a-modal
    :open="open"
    title="修改密码"
    :confirm-loading="submitting"
    ok-text="确认修改"
    cancel-text="取消"
    @ok="onSubmit"
    @cancel="close"
  >
    <a-form layout="vertical">
      <a-form-item label="原密码" name="oldPassword">
        <a-input-password v-model:value="oldPassword" placeholder="请输入原密码" autocomplete="current-password" />
      </a-form-item>
      <a-form-item label="新密码（6～72 个字符）" name="newPassword">
        <a-input-password v-model:value="newPassword" placeholder="请输入新密码" autocomplete="new-password" />
      </a-form-item>
      <a-form-item label="确认新密码" name="confirmPassword">
        <a-input-password v-model:value="confirmPassword" placeholder="再次输入新密码" autocomplete="new-password" />
      </a-form-item>
    </a-form>
  </a-modal>
</template>
