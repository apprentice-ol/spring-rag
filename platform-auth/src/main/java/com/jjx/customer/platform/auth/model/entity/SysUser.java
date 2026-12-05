package com.jjx.customer.platform.auth.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Data;

/**
 * 系统用户（登录账号），映射 sys_user。
 *
 * <p>用户名全局唯一；密码只保存 BCrypt 哈希，不保存明文。用户通过 sys_user_role 关联角色，
 * 权限由角色间接获得。初始账号由 InitialAccountSeeder 用环境变量首次创建。</p>
 */
@Data
@TableName("sys_user")
public class SysUser {

    /** 用户主键（自增） */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 登录名，全局唯一（2~64 位字母/数字/下划线/点/连字符） */
    private String username;

    /** BCrypt 密码哈希（算法输出 60 字符，列宽 100 留余量） */
    private String passwordHash;

    /** 真实姓名（界面与 Vben 契约 realName 取它） */
    private String realName;

    /** 邮箱（可空，管理界面维护） */
    private String email;

    /** 手机号（可空，管理界面维护） */
    private String phone;

    /** 状态：1-启用，0-停用（停用后登录与鉴权一律拒绝） */
    private Integer status;

    /** 最近登录时间（登录成功后更新） */
    private LocalDateTime lastLoginAt;

    /** 创建时间 */
    private LocalDateTime createdAt;

    /** 更新时间 */
    private LocalDateTime updatedAt;
}
