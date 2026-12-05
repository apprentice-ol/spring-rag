package com.jjx.customer.platform.auth.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * 权限点（目录 / 菜单 / 按钮），映射 sys_permission。
 *
 * <p>权限点目录的唯一来源是 init.sql 的种子数据（固定 id 插入，每次启动 upsert）；
 * 编码规范 {@code 模块:对象:动作}，同时作为 Spring Security authority 供
 * {@code @PreAuthorize("hasAuthority(...)")} 引用。</p>
 */
@Data
@TableName("sys_permission")
public class SysPermission {

    /** 权限点主键（种子里固定 id，目录 1~8 / 菜单 10~81 / 按钮 100~322） */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 父节点 ID，根节点为 0 */
    private Long parentId;

    /** 类型：DIR-目录，MENU-菜单，BUTTON-按钮（接口与数据权限） */
    private String type;

    /** 权限编码，全局唯一，同时作为 Spring Security authority */
    private String code;

    /** 显示名称（菜单树标题 / 权限管理界面名称） */
    private String name;

    /** 前端路由 name（Vben 动态路由使用，如 SystemUser） */
    private String routeName;

    /** 前端路由 path（如 /admin/system/users） */
    private String path;

    /** 前端组件路径（暂留 NULL，前端接入后填） */
    private String component;

    /** 菜单图标（Iconify 名称，暂留 NULL） */
    private String icon;

    /** 排序号（菜单树与权限目录按它排序） */
    private Integer sort;

    /** 状态：1-启用，0-停用（停用权限点不进 authorities 与菜单） */
    private Integer status;
}
