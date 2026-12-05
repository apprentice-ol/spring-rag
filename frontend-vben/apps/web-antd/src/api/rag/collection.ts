import { requestClient } from '#/api/request';

export interface DocCollection {
  id: number;
  name: string;
  description: null | string;
  docCount: number;
  /** 可见范围：PUBLIC=所有登录用户可检索查看；PRIVATE=仅上传者与被授权者（集合内文档跟随此设置） */
  visibility: 'PRIVATE' | 'PUBLIC';
  createTime: string;
  updateTime: string;
}

export async function listCollections(): Promise<DocCollection[]> {
  return requestClient.get<DocCollection[]>('/docs/collections');
}

export async function createCollection(
  name: string,
  description: string,
): Promise<{ id: number }> {
  return requestClient.post<{ id: number }>('/docs/collections', {
    description,
    name,
  });
}

export async function renameCollection(
  id: number,
  name: string,
  description: string,
): Promise<unknown> {
  return requestClient.put(`/docs/collections/${id}`, { description, name });
}

export async function deleteCollection(
  id: number,
): Promise<{ unlinked: number }> {
  return requestClient.delete<{ unlinked: number }>(`/docs/collections/${id}`);
}

/**
 * 批量归集/移动/移出；collectionId 为 null 表示移出集合成为独立文件。
 */
export async function assignDocs(
  collectionId: null | number,
  docIds: string[],
): Promise<{ updated: number }> {
  return requestClient.post<{ updated: number }>('/docs/collections/assign', {
    collectionId,
    docIds,
  });
}
