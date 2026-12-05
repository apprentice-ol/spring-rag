package com.jjx.customer.platform.common.auth;

import java.util.Set;

/**
 * 认证主体：过滤器解析身份后写入 {@link CurrentUserHolder} 与 SecurityContext，
 * Controller 层经它拿到当前用户、角色与权限。
 *
 * <p>roles 用大写角色码集合（{@code "ADMIN"} / {@code "USER"}），{@link #isAdmin()} 按
 * {@code "ADMIN"} 判定；permissions 是权限码（init.sql 里 sa_permission 的 code）字符串集合，
 * 接口级授权由各控制器的 @PreAuthorize 按 code 判定。</p>
 *
 * <p>2026-12-03 RBAC 改造：鉴权开启时 token 只用来对出用户名，角色与权限以数据库当前值为准
 * （改权限 / 停用账号即时生效）；enabled=false 免登模式注入的 local-admin 持有全部权限码。</p>
 */
public record AuthPrincipal(String userId, String username, String displayName,
                            Set<String> roles, Set<String> permissions) {

    /** 兼容旧 4 参调用点：权限未知按空集处理（旧测试与历史调用无需改动） */
    public AuthPrincipal(String userId, String username, String displayName, Set<String> roles) {
        this(userId, username, displayName, roles, Set.of());
    }

    /** 是否持有指定角色（入参按原样精确匹配，调用方统一传大写角色码） */
    public boolean hasRole(String role) {
        if (role == null || roles == null) {
            return false;
        }
        return roles.contains(role);
    }

    /** 是否管理员（内置角色码 ADMIN） */
    public boolean isAdmin() {
        return hasRole("ADMIN");
    }

    /** 是否持有指定权限码（接口级授权与数据范围判断的判据） */
    public boolean hasPermission(String code) {
        if (code == null || permissions == null) {
            return false;
        }
        return permissions.contains(code);
    }
}
