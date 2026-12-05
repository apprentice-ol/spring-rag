package com.jjx.customer.platform.auth.controller;

import com.jjx.customer.platform.auth.model.dto.CreateRoleRequest;
import com.jjx.customer.platform.auth.model.dto.PermissionIdsRequest;
import com.jjx.customer.platform.auth.model.dto.RoleIdsRequest;
import com.jjx.customer.platform.auth.model.dto.RoleView;
import com.jjx.customer.platform.auth.model.dto.UpdateRoleRequest;
import com.jjx.customer.platform.auth.service.RbacRoleService;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 角色管理接口（/system/roles，端点划分照参考项目 finance-auth 的 RoleAdminController）：
 * 列表（管用户的人也要能看）、创建、改名/启停、停用（软删）、授权权限点。
 * 业务保护规则（内置角色不可删 / ADMIN 不可改 / 在用角色不可删 / permissionIds 必须存在）
 * 都在 {@link RbacRoleService}。权限点树在 SystemController（GET /system/permissions）。
 */
@RestController
@RequestMapping("/system/roles")
@RequiredArgsConstructor
public class RoleAdminController {

    private final RbacRoleService roleService;

    /** 角色列表：system:role:list 或 system:user:list 任一满足（管用户的人也要能读角色） */
    @GetMapping
    @PreAuthorize("hasAnyAuthority('system:role:list','system:user:list')")
    public List<RoleView> list() {
        return roleService.list();
    }

    @PostMapping
    @PreAuthorize("hasAuthority('system:role:assign')")
    public RoleView create(@RequestBody CreateRoleRequest request) {
        return roleService.create(request);
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('system:role:update')")
    public RoleView update(@PathVariable Long id, @RequestBody UpdateRoleRequest request) {
        return roleService.update(id, request);
    }

    /** 停用（软删：status=0；内置角色与在用角色不可删，见 service） */
    @DeleteMapping("/{id}")
    @PreAuthorize("hasAuthority('system:role:update')")
    public RoleView disable(@PathVariable Long id) {
        return roleService.disable(id);
    }

    /** 授权权限点（整体替换；内置 ADMIN 不允许改，见 service） */
    @PutMapping("/{id}/permissions")
    @PreAuthorize("hasAuthority('system:role:assign')")
    public RoleView assignPermissions(@PathVariable Long id, @RequestBody PermissionIdsRequest request) {
        return roleService.assignPermissions(id, request);
    }
}
