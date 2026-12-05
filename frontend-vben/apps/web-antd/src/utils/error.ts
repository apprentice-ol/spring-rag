interface ErrorShape {
  error?: string;
  message?: string;
  response?: {
    data?: {
      error?: string;
      message?: string;
    };
    status?: number;
  };
}

/**
 * 统一从异常对象中提取可读错误信息，兼容 requestClient 抛出的响应体与原生 Error。
 */
export function extractErrorMessage(err: unknown, fallback: string): string {
  if (typeof err === 'string' && err.trim().length > 0) {
    return err;
  }
  if (err && typeof err === 'object') {
    const shaped = err as ErrorShape;
    const nestedMsg = shaped.response?.data?.message;
    if (typeof nestedMsg === 'string' && nestedMsg.length > 0) {
      return nestedMsg;
    }
    const nestedErr = shaped.response?.data?.error;
    if (typeof nestedErr === 'string' && nestedErr.length > 0) {
      return nestedErr;
    }
    if (typeof shaped.message === 'string' && shaped.message.length > 0) {
      return shaped.message;
    }
    if (typeof shaped.error === 'string' && shaped.error.length > 0) {
      return shaped.error;
    }
  }
  return fallback;
}
