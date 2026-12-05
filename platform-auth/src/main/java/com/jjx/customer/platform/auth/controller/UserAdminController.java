package com.jjx.customer.platform.auth.controller;

import com.jjx.customer.platform.auth.model.dto.CreateUserRequest;
import com.jjx.customer.platform.auth.model.dto.ResetPasswordRequest;
import com.jjx.customer.platform.auth.model.dto.RoleIdsRequest;
import com.jjx.customer.platform.auth.model.dto.UpdateUserRequest;
import com.jjx.customer.platform.auth.model.dto.UserView;
import com.jjx.customer.platform.auth.service.RbacUserService;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 用户管理接口（/system/users，端点划分照参考项目 finance-auth 的 UserAdminController）：
 * 分页/详情、创建、改名与启停、分配角色（system:role:assign）、重置密码、停用（软删）。
 * 业务校验与保护规则（不能停用自己 / 不能去掉自己的 ADMIN / 必须留有可用管理员）都在
 * {@link RbacUserService}，这里只做 HTTP 映射与权限注解。
 */
@RestController
@RequestMapping("/system/users")
@RequiredArgsConstructor
public class UserAdminController {

    private final RbacUserService userService;

    @GetMapping
    @PreAuthorize("hasAuthority('system:user:list')")
    public Map<String, Object> page(@RequestParam(defaultValue = "1") int page,
                                    @RequestParam(defaultValue = "20") int size,
                                    @RequestParam(required = false) String keyword) {
        return userService.page(keyword, page, size);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('system:user:list')")
    public UserView detail(@PathVariable Long id) {
        return userService.get(id);
    }

    @PostMapping
    @PreAuthorize("hasAuthority('system:user:create')")
    public UserView create(@RequestBody CreateUserRequest request) {
        return userService.create(request);
    }

    /** 改真实姓名与启用状态（PUT /{id}，system:user:update） */
    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('system:user:update')")
    public UserView update(@PathVariable Long id, @RequestBody UpdateUserRequest request) {
        return userService.update(id, request);
    }

    /** 分配角色（PUT /{id}/roles，权限点是 system:role:assign——管角色的人才能调角色） */
    @PutMapping("/{id}/roles")
    @PreAuthorize("hasAuthority('system:role:assign')")
    public UserView assignRoles(@PathVariable Long id, @RequestBody RoleIdsRequest request) {
        return userService.assignRoles(id, request.roleIds());
    }

    /** 管理员重置他人密码（不需要旧密码；新密码校验与自己改密码同一套） */
    @PutMapping("/{id}/password")
    @PreAuthorize("hasAuthority('system:user:reset-password')")
    public Map<String, Object> resetPassword(@PathVariable Long id, @RequestBody ResetPasswordRequest request) {
        userService.resetPassword(id, request.password());
        return Map.of("ok", true);
    }

    /** 停用（软删：status=0，保留登录审计数据；保护规则见 service） */
    @DeleteMapping("/{id}")
    @PreAuthorize("hasAuthority('system:user:delete')")
    public UserView disable(@PathVariable Long id) {
        return userService.disable(id);
    }
}
