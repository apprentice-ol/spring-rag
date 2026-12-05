package com.jjx.customer.platform.ingestion.acl;

import java.util.List;

/**
 * 可见范围视图（GET /visibility 响应）：可见级别 + 授权明细（subjectName 已回显为展示名）。
 *
 * @param visibility PUBLIC / PRIVATE
 * @param acl        PRIVATE 时的授权列表；PUBLIC 恒为空表
 */
public record VisibilityView(String visibility, List<AclEntryView> acl) {
}
