package com.jjx.customer.platform.ingestion.acl;

import java.util.List;

/**
 * 可见范围更新请求（PUT /visibility 请求体）。
 *
 * @param visibility PUBLIC / PRIVATE（大小写不敏感，空默认 PUBLIC）
 * @param acl        PRIVATE 时的授权列表；PUBLIC 忽略（服务端清空授权）
 */
public record VisibilityUpdateRequest(String visibility, List<AclEntryInput> acl) {
}
