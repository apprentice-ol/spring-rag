import { http } from './client'

/** 可见范围：PUBLIC=所有登录用户可检索查看；PRIVATE=仅上传者、被授权者与管理员 */
export type DocVisibility = 'PUBLIC' | 'PRIVATE'

export interface AclEntryView {
  subjectType: 'ROLE' | 'USER'
  subjectId: string
  subjectName: string
}

export interface VisibilityView {
  visibility: DocVisibility
  acl: AclEntryView[]
}

/** PUT 请求体：acl 整体替换，只需 type + id；仅 PRIVATE 时生效，PUBLIC 时后端忽略 */
export interface VisibilityUpdateReq {
  visibility: DocVisibility
  acl: Array<{ subjectType: 'ROLE' | 'USER'; subjectId: string }>
}

/** 授权对象候选（角色 / 用户下拉） */
export interface AclSubjects {
  roles: Array<{ id: string; code: string; name: string }>
  users: Array<{ id: string; username: string; displayName: string }>
}

export async function getCollectionVisibility(id: number | string): Promise<VisibilityView> {
  const { data } = await http.get<VisibilityView>(`/docs/collections/${id}/visibility`)
  return data
}

export async function updateCollectionVisibility(id: number | string, body: VisibilityUpdateReq): Promise<VisibilityView> {
  const { data } = await http.put<VisibilityView>(`/docs/collections/${id}/visibility`, body)
  return data
}

/** 文档在某个文件集里时后端返回 400（去文件集上设置），调用方按 response.data.message 提示 */
export async function getDocumentVisibility(docId: string): Promise<VisibilityView> {
  const { data } = await http.get<VisibilityView>(`/docs/${docId}/visibility`)
  return data
}

export async function updateDocumentVisibility(docId: string, body: VisibilityUpdateReq): Promise<VisibilityView> {
  const { data } = await http.put<VisibilityView>(`/docs/${docId}/visibility`, body)
  return data
}

export async function listAclSubjects(): Promise<AclSubjects> {
  const { data } = await http.get<AclSubjects>('/docs/acl-subjects')
  return data
}
