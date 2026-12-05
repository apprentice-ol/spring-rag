import { requestClient } from '#/api/request';

export interface IngestionResult {
  docId: string;
  name: string;
  chunkCount: number;
  status: string;
}

export interface DocumentInfo {
  id: number;
  docId: string;
  name: string;
  mimeType: string;
  sourceType: string;
  sourceLocation: null | string;
  chunkCount: number;
  status: string;
  errorMsg: string;
  collectionId: null | number;
  /** 可见范围：PUBLIC=所有登录用户可检索查看；PRIVATE=仅上传者与被授权者（文件集内文档跟随文件集） */
  visibility: 'PRIVATE' | 'PUBLIC';
  createdAt: string;
  updatedAt: string;
}

export async function uploadDocument(
  file: File,
  collectionId?: number,
  plainText?: boolean,
  visibility: 'PRIVATE' | 'PUBLIC' = 'PUBLIC',
): Promise<IngestionResult> {
  const form = new FormData();
  form.append('file', file);
  if (collectionId != null) {
    form.append('collectionId', String(collectionId));
  }
  if (plainText) {
    form.append('plainText', 'true');
  }
  form.append('visibility', visibility);
  return requestClient.post<IngestionResult>('/docs/upload', form, {
    headers: { 'Content-Type': 'multipart/form-data' },
  });
}

export async function listDocuments(): Promise<DocumentInfo[]> {
  return requestClient.get<DocumentInfo[]>('/docs');
}

export interface DocumentPage {
  total: number;
  records: DocumentInfo[];
}

export async function pageDocuments(opts: {
  collectionId?: number;
  keyword?: string;
  page: number;
  size: number;
  sourceType?: string;
  status?: string;
  unassigned?: boolean;
}): Promise<DocumentPage> {
  return requestClient.get<DocumentPage>('/docs/page', { params: opts });
}

export async function deleteDocument(
  docId: string,
): Promise<{ status: string }> {
  return requestClient.delete<{ status: string }>(`/docs/${docId}`);
}

export interface ChunkItem {
  content: string;
  chunkIndex: number;
  blockType: string;
}

export interface DocContent {
  docId: string;
  docName: string;
  chunks: ChunkItem[];
}

export async function getDocumentContent(docId: string): Promise<DocContent> {
  return requestClient.get<DocContent>(`/docs/${docId}/content`);
}
