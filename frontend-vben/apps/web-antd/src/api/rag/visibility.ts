import { requestClient } from '#/api/request';

/** 可见范围：PUBLIC=所有登录用户可检索查看；PRIVATE=仅上传者、被授权者与管理员 */
export type DocVisibility = 'PRIVATE' | 'PUBLIC';

export interface AclEntryView {
  subjectType: 'ROLE' | 'USER';
  subjectId: string;
  subjectName: string;
}

export interface VisibilityView {
  visibility: DocVisibility;
  acl: AclEntryView[];
}

export interface VisibilityUpdateReq {
  visibility: DocVisibility;
  acl: Array<{ subjectId: string; subjectType: 'ROLE' | 'USER' }>;
}

/** 授权对象候选（角色 / 用户下拉），兼容后端 realName 与 displayName */
export interface AclSubjectUser {
  id: string;
  username: string;
  realName?: string;
  displayName?: string;
}

export interface AclSubjects {
  roles: Array<{ code: string; id: string; name: string }>;
  users: AclSubjectUser[];
}

export async function getCollectionVisibility(
  id: number | string,
): Promise<VisibilityView> {
  return requestClient.get<VisibilityView>(
    `/docs/collections/${id}/visibility`,
  );
}

export async function updateCollectionVisibility(
  id: number | string,
  body: VisibilityUpdateReq,
): Promise<VisibilityView> {
  return requestClient.put<VisibilityView>(
    `/docs/collections/${id}/visibility`,
    body,
  );
}

export async function getDocumentVisibility(
  docId: string,
): Promise<VisibilityView> {
  return requestClient.get<VisibilityView>(`/docs/${docId}/visibility`);
}

export async function updateDocumentVisibility(
  docId: string,
  body: VisibilityUpdateReq,
): Promise<VisibilityView> {
  return requestClient.put<VisibilityView>(`/docs/${docId}/visibility`, body);
}

export async function listAclSubjects(): Promise<AclSubjects> {
  return requestClient.get<AclSubjects>('/docs/acl-subjects');
}
