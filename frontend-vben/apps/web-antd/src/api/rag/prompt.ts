import { requestClient } from '#/api/request';

export interface PromptKeyView {
  promptKey: string;
  currentVersion: null | number;
  driftedFromCode: boolean;
  codeOnly?: boolean;
  codeMissing?: boolean;
  chain?: string;
  chainLabel?: string;
  segment?: string;
  segmentLabel?: string;
  updateTime: null | string;
}

export interface PromptVersion {
  id: number;
  promptId: number;
  versionNo: number;
  content: string;
  changeNote: null | string;
  createTime: string;
}

export async function listPromptKeys(): Promise<PromptKeyView[]> {
  return requestClient.get<PromptKeyView[]>('/prompt/keys');
}

export async function listPromptVersions(
  key: string,
): Promise<PromptVersion[]> {
  return requestClient.get<PromptVersion[]>('/prompt/versions', {
    params: { key },
  });
}

export async function getPromptVersion(
  key: string,
  no?: number,
): Promise<PromptVersion> {
  return requestClient.get<PromptVersion>('/prompt/version', {
    params: { key, no },
  });
}

export async function diffPrompt(
  key: string,
  from: number,
  to: number,
): Promise<{ from: PromptVersion; to: PromptVersion }> {
  return requestClient.get<{ from: PromptVersion; to: PromptVersion }>(
    '/prompt/diff',
    { params: { from, key, to } },
  );
}

export async function createPromptVersion(
  key: string,
  content: string,
  changeNote: string,
): Promise<{ versionNo: number }> {
  return requestClient.post<{ versionNo: number }>(
    '/prompt/versions',
    { changeNote, content },
    { params: { key } },
  );
}

export async function rollbackPrompt(
  key: string,
  to: number,
): Promise<{ versionNo: number }> {
  return requestClient.post<{ versionNo: number }>('/prompt/rollback', null, {
    params: { key, to },
  });
}

export async function syncPromptFromCode(
  key: string,
): Promise<{ versionNo: number }> {
  return requestClient.post<{ versionNo: number }>(
    '/prompt/sync-from-code',
    null,
    { params: { key } },
  );
}
