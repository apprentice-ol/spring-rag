package com.jjx.customer.platform.auth.service;

import com.jjx.customer.platform.auth.enums.PermissionTypeEnum;
import com.jjx.customer.platform.auth.mapper.SysPermissionMapper;
import com.jjx.customer.platform.auth.mapper.SysRoleMapper;
import com.jjx.customer.platform.auth.mapper.SysUserMapper;
import com.jjx.customer.platform.auth.model.dto.PermissionNode;
import com.jjx.customer.platform.auth.model.entity.SysPermission;
import com.jjx.customer.platform.auth.model.entity.SysRole;
import com.jjx.customer.platform.auth.model.entity.SysUser;
import com.jjx.customer.platform.common.auth.AuthPrincipal;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.stereotype.Service;

/**
 * 权限加载服务（结构照参考项目 finance-auth 的 PermissionService）。
 *
 * <p>把用户的角色与权限点装配为 Spring Security authorities：{@code ROLE_<角色码>} 用于角色
 * 判断，权限编码（如 {@code knowledge:document:create}）用于
 * {@code @PreAuthorize("hasAuthority(...)")}；菜单只保留 DIR / MENU 类型（按钮权限只进
 * authorities）。本项目不加缓存，每次请求查库（改权限、停用账号立即生效）。</p>
 */
@Service
public class PermissionService {

    private final SysUserMapper userMapper;
    private final SysRoleMapper roleMapper;
    private final SysPermissionMapper permissionMapper;

    public PermissionService(SysUserMapper userMapper, SysRoleMapper roleMapper,
                             SysPermissionMapper permissionMapper) {
        this.userMapper = userMapper;
        this.roleMapper = roleMapper;
        this.permissionMapper = permissionMapper;
    }

    /**
     * 一次查询装配的用户授权快照。
     *
     * @param user        安全上下文中的用户信息
     * @param authorities Spring Security 权限（角色 + 权限码）
     * @param menus       可访问的目录/菜单（不含按钮）
     */
    public record UserGrant(AuthPrincipal user, List<SimpleGrantedAuthority> authorities,
                            List<SysPermission> menus) {
    }

    /**
     * 获取用户授权快照。
     *
     * @param userId 用户 ID
     * @return 授权快照；用户不存在或已停用时返回 null
     */
    public UserGrant getGrant(Long userId) {
        if (userId == null) {
            return null;
        }
        SysUser user = userMapper.selectById(userId);
        if (user == null || user.getStatus() == null || user.getStatus() != 1) {
            return null;
        }
        List<SysRole> roles = roleMapper.selectByUserId(userId);
        Set<String> roleCodes = new LinkedHashSet<>();
        for (SysRole role : roles) {
            roleCodes.add(role.getCode());
        }
        List<SysPermission> permissions = permissionMapper.selectByUserId(userId);
        Set<String> codes = new LinkedHashSet<>();
        for (SysPermission permission : permissions) {
            codes.add(permission.getCode());
        }

        List<SimpleGrantedAuthority> authorities = new ArrayList<>();
        for (String roleCode : roleCodes) {
            authorities.add(new SimpleGrantedAuthority("ROLE_" + roleCode));
        }
        for (String code : codes) {
            authorities.add(new SimpleGrantedAuthority(code));
        }

        List<SysPermission> menus = new ArrayList<>();
        for (SysPermission permission : permissions) {
            if (PermissionTypeEnum.DIR.getCode().equals(permission.getType())
                    || PermissionTypeEnum.MENU.getCode().equals(permission.getType())) {
                menus.add(permission);
            }
        }

        AuthPrincipal principal = new AuthPrincipal(String.valueOf(user.getId()), user.getUsername(),
                user.getRealName(), roleCodes, codes);
        return new UserGrant(principal, authorities, menus);
    }

    /** 全部启用的权限点编码（按 sort、id 排序）；免登模式注入 local-admin 时用它拿到全集 */
    public List<String> allEnabledPermissionCodes() {
        List<String> codes = new ArrayList<>();
        for (SysPermission permission : allEnabledPermissions()) {
            codes.add(permission.getCode());
        }
        return codes;
    }

    /**
     * 全部启用的目录/菜单（不含按钮，按 sort、id 排序）。
     * 免登模式的 local-admin（非 DB 用户、没有角色关联）用它拿到全量菜单树。
     */
    public List<SysPermission> allEnabledMenus() {
        List<SysPermission> menus = new ArrayList<>();
        for (SysPermission permission : allEnabledPermissions()) {
            if (PermissionTypeEnum.DIR.getCode().equals(permission.getType())
                    || PermissionTypeEnum.MENU.getCode().equals(permission.getType())) {
                menus.add(permission);
            }
        }
        return menus;
    }

    private List<SysPermission> allEnabledPermissions() {
        return permissionMapper.selectList(new LambdaQueryWrapper<SysPermission>()
                .eq(SysPermission::getStatus, 1)
                .orderByAsc(SysPermission::getSort)
                .orderByAsc(SysPermission::getId));
    }

    /**
     * 权限点树（GET /system/permissions）：目录 → 菜单/按钮按 parentId 组装，
     * 数据唯一来源是 init.sql 的 sys_permission 种子。
     */
    public List<PermissionNode> permissionTree() {
        List<SysPermission> permissions = permissionMapper.selectList(
                new LambdaQueryWrapper<SysPermission>()
                        .orderByAsc(SysPermission::getSort)
                        .orderByAsc(SysPermission::getId));
        Map<Long, List<SysPermission>> byParent = new HashMap<>();
        for (SysPermission permission : permissions) {
            byParent.computeIfAbsent(permission.getParentId(), k -> new ArrayList<>()).add(permission);
        }
        return buildTree(0L, byParent);
    }

    private List<PermissionNode> buildTree(Long parentId, Map<Long, List<SysPermission>> byParent) {
        List<PermissionNode> nodes = new ArrayList<>();
        List<SysPermission> children = new ArrayList<>(byParent.getOrDefault(parentId, List.of()));
        children.sort(Comparator.comparing(SysPermission::getSort, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(SysPermission::getId));
        for (SysPermission permission : children) {
            nodes.add(new PermissionNode(permission.getId(), permission.getParentId(), permission.getType(),
                    permission.getCode(), permission.getName(), permission.getSort(), permission.getStatus(),
                    buildTree(permission.getId(), byParent)));
        }
        return nodes;
    }
}
