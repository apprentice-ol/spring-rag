package com.jjx.customer.platform.auth.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Data;

/**
 * 角色，映射 sys_role：权限的授予单位（角色挂用户、权限点挂角色）。
 * ADMIN / USER 两个内置角色（builtin = 1）由 init.sql 种子数据保证存在。
 */
@Data
@TableName("sys_role")
public class SysRole {

    /** 角色主键（自增；种子里 ADMIN=1 / USER=2，setval 校正序列） */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 角色编码（唯一，大写字母开头的大写/数字/下划线，如 ADMIN / USER） */
    private String code;

    /** 角色名称（界面展示） */
    private String name;

    /** 是否内置角色：1-是（不允许删除，ADMIN 不允许修改），0-否 */
    private Integer builtin;

    /** 状态：1-启用，0-停用（停用角色携带的权限点一并失效） */
    private Integer status;

    /** 创建时间 */
    private LocalDateTime createdAt;
}
