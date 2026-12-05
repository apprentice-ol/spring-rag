<script lang="ts" setup>
import type { VbenFormSchema } from '@vben/common-ui';

import { computed, nextTick, ref, watch } from 'vue';

import { AuthenticationLogin, z } from '@vben/common-ui';
import { $t } from '@vben/locales';

import { useAuthStore } from '#/store';

defineOptions({ name: 'Login' });

const authStore = useAuthStore();
const loginRef = ref<InstanceType<typeof AuthenticationLogin>>();

const formSchema = computed((): VbenFormSchema[] => {
  return [
    {
      component: 'VbenInput',
      componentProps: {
        placeholder: $t('authentication.usernameTip'),
      },
      fieldName: 'username',
      label: $t('authentication.username'),
      rules: z.string().min(1, { message: $t('authentication.usernameTip') }),
    },
    {
      component: 'VbenInputPassword',
      componentProps: {
        placeholder: $t('authentication.password'),
      },
      fieldName: 'password',
      label: $t('authentication.password'),
      rules: z.string().min(1, { message: $t('authentication.passwordTip') }),
    },
  ];
});

async function handleSubmit(values: Record<string, unknown>) {
  const username = String(values.username ?? '');
  const password = String(values.password ?? '');
  await authStore.authLogin({ password, username });
}

// 后端开启登录预填时（RAG_AUTH_LOGIN_PREFILL=true），默认填上普通用户的账号密码；
// 路由守卫进本页前已经探测完，这里等组件挂载好再写进表单
watch(
  () => authStore.loginPrefill,
  async (prefill) => {
    if (!prefill) {
      return;
    }
    await nextTick();
    const formApi = loginRef.value?.getFormApi();
    if (!formApi) {
      return;
    }
    // 登录组件挂载时已经把「记住我」的账号填进去了：别的账号不动，密码是普通用户的，配不上它
    const values = await formApi.getValues();
    const remembered = String(values?.username ?? '');
    if (remembered.length === 0) {
      formApi.setFieldValue('username', prefill.username);
      formApi.setFieldValue('password', prefill.password);
    } else if (remembered === prefill.username) {
      formApi.setFieldValue('password', prefill.password);
    }
  },
  { immediate: true },
);
</script>

<template>
  <AuthenticationLogin
    ref="loginRef"
    :form-schema="formSchema"
    :loading="authStore.loginLoading"
    :show-code-login="false"
    :show-forget-password="false"
    :show-qrcode-login="false"
    :show-register="false"
    :show-remember-me="true"
    :show-third-party-login="false"
    @submit="handleSubmit"
  />
</template>
