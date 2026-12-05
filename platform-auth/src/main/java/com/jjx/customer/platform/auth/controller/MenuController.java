package com.jjx.customer.platform.auth.controller;

import com.jjx.customer.platform.auth.enums.PermissionTypeEnum;
import com.jjx.customer.platform.auth.model.entity.SysPermission;
import com.jjx.customer.platform.auth.service.PermissionService;
import com.jjx.customer.platform.common.auth.AuthPrincipal;
import com.jjx.customer.platform.common.auth.CurrentUserHolder;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.*;

/**
 * 动态菜单接口（结构照参考项目 finance-auth 的 MenuController，登录即可）。
 *
 * <p>根据当前用户的权限点（DIR/MENU）构建 Vben 可识别的菜单树，
 * 目录节点自动 redirect 到第一个子菜单。菜单数据唯一来源是 init.sql 的
 * sys_permission 种子（route_name / path / sort），component / icon 暂留 NULL。</p>
 */
@RestController
@RequiredArgsConstructor
public class MenuController {

    private final PermissionService permissionService;

    /** 获取当前用户可见的菜单树（GET /menu/all，登录即可） */
    @GetMapping("/menu/all")
    public List<Map<String, Object>> menus() {
        AuthPrincipal user = CurrentUserHolder.get();
        if (user == null) {
            return Collections.emptyList();
        }
        // 免登管理员（local-admin，userId 非 DB 主键）没有角色关联，直接给全量启用的目录/菜单
        List<SysPermission> menus;
        try {
            Long.valueOf(user.userId());
            PermissionService.UserGrant grant = permissionService.getGrant(Long.valueOf(user.userId()));
            if (grant != null) {
                menus = grant.menus();
            } else {
                menus = List.of();
            }
        } catch (NumberFormatException e) {
            menus = permissionService.allEnabledMenus();
        }
        Map<Long, List<SysPermission>> byParent = new LinkedHashMap<>();
        for (SysPermission menu : menus) {
            byParent.computeIfAbsent(menu.getParentId(), k -> new ArrayList<>()).add(menu);
        }
        return build(0L, byParent);
    }

    /** 递归构建 Vben 菜单树：目录节点 redirect 到第一个子菜单 */
    private List<Map<String, Object>> build(Long parentId, Map<Long, List<SysPermission>> byParent) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (SysPermission permission : byParent.getOrDefault(parentId, List.of())) {
            List<Map<String, Object>> children = build(permission.getId(), byParent);
            Map<String, Object> node = new LinkedHashMap<>();
            node.put("name", permission.getRouteName());
            node.put("path", permission.getPath());
            if (permission.getComponent() != null && !permission.getComponent().isBlank()) {
                node.put("component", permission.getComponent());
            }
            Map<String, Object> meta = new LinkedHashMap<>();
            meta.put("title", permission.getName());
            if (permission.getIcon() != null && !permission.getIcon().isBlank()) {
                meta.put("icon", permission.getIcon());
            }
            int order = 0;
            if (permission.getSort() != null) {
                order = permission.getSort();
            }
            meta.put("order", order);
            node.put("meta", meta);
            if (!children.isEmpty()) {
                node.put("children", children);
                if (PermissionTypeEnum.DIR.getCode().equals(permission.getType())) {
                    node.put("redirect", children.get(0).get("path"));
                }
            }
            result.add(node);
        }
        return result;
    }
}
