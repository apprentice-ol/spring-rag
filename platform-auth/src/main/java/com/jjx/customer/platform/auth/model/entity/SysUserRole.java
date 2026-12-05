package com.jjx.customer.platform.auth.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * 用户-角色关联，映射 sys_user_role：一人可挂多个角色（UNIQUE(user_id, role_id)）。
 * 用户的角色码 / 权限点都从这张表出发联查得到。
 */
@Data
@TableName("sys_user_role")
public class SysUserRole {

    /** 主键（自增） */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 用户 ID（sys_user.id） */
    private Long userId;

    /** 角色 ID（sys_role.id） */
    private Long roleId;
}
