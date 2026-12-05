package com.jjx.customer.platform.auth.controller;

import com.jjx.customer.platform.auth.model.dto.PermissionNode;
import com.jjx.customer.platform.auth.service.PermissionService;
import com.jjx.customer.platform.common.auth.AuthPrincipal;
import com.jjx.customer.platform.common.auth.CurrentUserHolder;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 基础系统接口（结构照参考项目 finance-auth 的 SystemController）：当前登录用户信息与
 * 权限点树。两个端点都登录即可，不加权限注解（权限树单独放宽给角色/用户管理岗）。
 */
@RestController
@RequiredArgsConstructor
public class SystemController {

    private final PermissionService permissionService;

    /**
     * 当前登录用户信息（Vben5 标准契约，登录即可）：基础信息 + 角色码 + 权限码。
     * 健康探针在 bootstrap 侧的 PingController（/ping/health），这里不重复。
     */
    @GetMapping("/user/info")
    public Map<String, Object> userInfo() {
        AuthPrincipal user = CurrentUserHolder.get();
        Map<String, Object> data = new LinkedHashMap<>();
        if (user == null) {
            data.put("id", "");
            data.put("username", "");
            data.put("realName", "");
            data.put("roles", List.of());
            data.put("permissions", List.of());
        } else {
            long id = 0L;
            try {
                id = Long.parseLong(user.userId());
            } catch (NumberFormatException e) {
                id = 0L;
            }
            data.put("id", id);
            data.put("username", user.username());
            data.put("realName", user.displayName());
            data.put("roles", new ArrayList<>(user.roles()));
            data.put("permissions", new ArrayList<>(user.permissions()));
        }
        data.put("homePath", "");
        return data;
    }

    /**
     * 权限点树（角色 / 用户管理界面渲染树形多选框用）；管用户的人也要能读目录——
     * system:role:assign 与 system:user:list 任一满足。
     */
    @GetMapping("/system/permissions")
    @PreAuthorize("hasAnyAuthority('system:role:assign','system:user:list')")
    public List<PermissionNode> permissions() {
        return permissionService.permissionTree();
    }
}
