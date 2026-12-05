<script setup lang="ts">
import type { VbenFormSchema } from '#/adapter/form';

import { computed, ref } from 'vue';

import { ProfilePasswordSetting, z } from '@vben/common-ui';

import { message } from 'ant-design-vue';

import { changePasswordApi } from '#/api';

defineOptions({ name: 'ProfilePasswordSettingView' });

interface PasswordSettingExposed {
  getFormApi: () => {
    resetForm: () => Promise<void>;
  };
}

const passwordSettingRef = ref<null | PasswordSettingExposed>(null);

const formSchema = computed((): VbenFormSchema[] => {
  return [
    {
      fieldName: 'oldPassword',
      label: '旧密码',
      component: 'VbenInputPassword',
      componentProps: {
        placeholder: '请输入旧密码',
      },
      rules: z.string().min(1, { message: '请输入旧密码' }),
    },
    {
      fieldName: 'newPassword',
      label: '新密码',
      component: 'VbenInputPassword',
      componentProps: {
        passwordStrength: true,
        placeholder: '请输入新密码',
      },
      rules: z.string().min(1, { message: '请输入新密码' }),
    },
    {
      fieldName: 'confirmPassword',
      label: '确认密码',
      component: 'VbenInputPassword',
      componentProps: {
        passwordStrength: true,
        placeholder: '请再次输入新密码',
      },
      dependencies: {
        rules(values) {
          const { newPassword } = values;
          return z
            .string({ required_error: '请再次输入新密码' })
            .min(1, { message: '请再次输入新密码' })
            .refine((value) => value === newPassword, {
              message: '两次输入的密码不一致',
            });
        },
        triggerFields: ['newPassword'],
      },
    },
  ];
});

async function handleSubmit(values: Record<string, unknown>) {
  const oldPassword = String(values.oldPassword ?? '');
  const newPassword = String(values.newPassword ?? '');
  await changePasswordApi({ newPassword, oldPassword });
  message.success('密码修改成功');
  if (passwordSettingRef.value) {
    await passwordSettingRef.value.getFormApi().resetForm();
  }
}
</script>

<template>
  <ProfilePasswordSetting
    ref="passwordSettingRef"
    :form-schema="formSchema"
    class="max-w-lg"
    @submit="handleSubmit"
  />
</template>
