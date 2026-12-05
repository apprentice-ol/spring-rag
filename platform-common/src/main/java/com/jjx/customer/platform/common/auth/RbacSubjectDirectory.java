package com.jjx.customer.platform.common.auth;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * RBAC 主体目录（SPI）：角色 / 用户的只读查询，供文档授权等能力域解析"角色码 → 角色 id"、
 * "id → 展示名"。
 *
 * <p>方向：platform-auth 提供实现（sys_role / sys_user）；能力域（如 platform-ingestion 的
 * 文档 ACL）只依赖本接口，经 {@code ObjectProvider} 弱注入——纯脚手架模式（-DscaffoldOnly）
 * 下没有 auth 模块，Provider 无 Bean 时调用方按空目录处理。id 一律是实体主键的字符串形式，
 * 与文档授权表 sa_doc_acl 的 subject_id 同口径。</p>
 */
public interface RbacSubjectDirectory {

    /** 角色（仅启用状态）：id = sys_role.id 字符串 */
    record RoleSubject(String id, String code, String name) {
    }

    /** 用户（仅启用状态）：id = sys_user.id 字符串 */
    record UserSubject(String id, String username, String realName) {
    }

    /** 全部启用角色，按 id 升序 */
    List<RoleSubject> listEnabledRoles();

    /** 全部启用用户，按 id 升序 */
    List<UserSubject> listEnabledUsers();

    /** 角色码 → 角色 id 集合（停用 / 不存在的码不出现在结果里；入参空返回空集） */
    Set<String> roleIdsByCodes(Collection<String> roleCodes);

    /** 角色 id → 展示名（名称为空兜底角色码；查不到的 id 不出现在结果里） */
    Map<String, String> roleNamesByIds(Collection<String> roleIds);

    /** 用户 id → 展示名（realName 为空兜底 username；查不到的 id 不出现在结果里） */
    Map<String, String> userDisplayNamesByIds(Collection<String> userIds);
}
