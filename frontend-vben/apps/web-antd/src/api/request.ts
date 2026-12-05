import type { RequestClientOptions } from '@vben/request';

import { useAppConfig } from '@vben/hooks';
import { preferences } from '@vben/preferences';
import {
  authenticateResponseInterceptor,
  errorMessageResponseInterceptor,
  RequestClient,
} from '@vben/request';
import { useAccessStore } from '@vben/stores';

import { message } from 'ant-design-vue';

import { useAuthStore } from '#/store';

interface ErrorResponseBody {
  code?: number;
  error?: string;
  message?: string;
}

interface HttpErrorLike {
  response?: {
    data?: ErrorResponseBody;
    status?: number;
  };
}

const { apiURL } = useAppConfig(import.meta.env, import.meta.env.PROD);

function formatToken(token: null | string): null | string {
  if (!token) {
    return null;
  }
  return `Bearer ${token}`;
}

function createRequestClient(baseURL: string, options?: RequestClientOptions) {
  const client = new RequestClient({
    ...options,
    baseURL,
  });

  async function doReAuthenticate() {
    const accessStore = useAccessStore();
    // 未持有令牌时（如登录接口本身返回 401），不触发登出流程
    if (!accessStore.accessToken) {
      return;
    }
    const authStore = useAuthStore();
    accessStore.setAccessToken(null);
    if (
      preferences.app.loginExpiredMode === 'modal' &&
      accessStore.isAccessChecked
    ) {
      accessStore.setLoginExpired(true);
    } else {
      await authStore.logout();
    }
  }

  async function doRefreshToken() {
    return '';
  }

  // 请求头注入 Bearer 令牌和语言标识
  client.addRequestInterceptor({
    fulfilled: async (config) => {
      const accessStore = useAccessStore();
      config.headers.Authorization = formatToken(accessStore.accessToken);
      config.headers['Accept-Language'] = preferences.app.locale;
      return config;
    },
  });

  // 后端直接返回业务数据（无 {code, data, message} 包装），2xx 时直接返回响应体
  client.addResponseInterceptor({
    fulfilled: (response) => {
      if (response.config.responseReturn === 'raw') {
        return response;
      }
      if (response.status >= 200 && response.status < 300) {
        return response.data;
      }
      throw Object.assign({}, response, { response });
    },
  });

  // 401 重新认证处理
  client.addResponseInterceptor(
    authenticateResponseInterceptor({
      client,
      doReAuthenticate,
      doRefreshToken,
      enableRefreshToken: false,
      formatToken,
    }),
  );

  // 非 2xx 通用错误提示
  client.addResponseInterceptor(
    errorMessageResponseInterceptor((msg: string, error: unknown) => {
      const httpError = error as HttpErrorLike | undefined;
      const status = httpError?.response?.status;
      if (status === 403) {
        message.error('没有权限执行该操作');
        return;
      }
      const responseData = httpError?.response?.data;
      if (responseData && typeof responseData.message === 'string' && responseData.message.length > 0) {
        message.error(responseData.message);
        return;
      }
      if (responseData && typeof responseData.error === 'string' && responseData.error.length > 0) {
        message.error(responseData.error);
        return;
      }
      message.error(msg);
    }),
  );

  return client;
}

export const requestClient = createRequestClient(apiURL, {
  responseReturn: 'body',
});

export const baseRequestClient = new RequestClient({ baseURL: apiURL });
