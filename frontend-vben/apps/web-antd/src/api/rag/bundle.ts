import { requestClient } from '#/api/request';

export interface BundleView {
  id: number;
  name: string;
  description: null | string;
  agentType: null | string;
  latestRelease: null | number;
  updateTime: null | string;
}

export interface BundleRelease {
  id: number;
  bundleId: number;
  releaseNo: number;
  items: Record<string, number>;
  changeNote: null | string;
  createTime: null | string;
}

export interface PromptBinding {
  id: number;
  agentType: string;
  baseBundleId: null | number;
  overlayBundleId: null | number;
  updateTime: null | string;
}

export async function listBundles(): Promise<BundleView[]> {
  return requestClient.get<BundleView[]>('/prompt-bundle/list');
}

export async function createBundle(
  name: string,
  description: string,
  agentType?: string,
): Promise<unknown> {
  return requestClient.post('/prompt-bundle/create', {
    agentType: agentType || null,
    description,
    name,
  });
}

export async function forkBundle(
  bundleId: number,
  name: string,
): Promise<unknown> {
  return requestClient.post(`/prompt-bundle/${bundleId}/fork`, { name });
}

export async function listReleases(bundleId: number): Promise<BundleRelease[]> {
  return requestClient.get<BundleRelease[]>(
    `/prompt-bundle/${bundleId}/releases`,
  );
}

export async function deleteBundle(bundleId: number): Promise<unknown> {
  return requestClient.delete(`/prompt-bundle/${bundleId}`);
}

export async function publishRelease(
  bundleId: number,
  items: Record<string, number>,
  changeNote: string,
): Promise<{ releaseNo: number }> {
  return requestClient.post<{ releaseNo: number }>(
    `/prompt-bundle/${bundleId}/releases`,
    { changeNote, items },
  );
}

export async function bindAgentType(
  agentType: string,
  baseBundleId: null | number,
  overlayBundleId: null | number,
): Promise<unknown> {
  return requestClient.post('/prompt-bundle/bind', {
    agentType,
    baseBundleId,
    overlayBundleId,
  });
}

export async function unbindAgentType(agentType: string): Promise<unknown> {
  return requestClient.post('/prompt-bundle/unbind', { agentType });
}

export async function listBindings(): Promise<PromptBinding[]> {
  return requestClient.get<PromptBinding[]>('/prompt-bundle/bindings');
}
