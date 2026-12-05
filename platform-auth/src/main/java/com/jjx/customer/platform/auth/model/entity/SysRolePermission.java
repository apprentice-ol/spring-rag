package com.jjx.customer.platform.auth.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * 角色-权限点关联，映射 sys_role_permission：角色拥有哪些权限点
 * （permission_id 指向 sys_permission.id，UNIQUE(role_id, permission_id)，不建外键）。
 * ADMIN 的全集由 init.sql 种子每次启动补齐；USER 的出厂默认权限只在角色为空时写入。
 */
@Data
@TableName("sys_role_permission")
public class SysRolePermission {

    /** 主键（自增） */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 角色 ID（sys_role.id） */
    private Long roleId;

    /** 权限点 ID（sys_permission.id） */
    private Long permissionId;
}
