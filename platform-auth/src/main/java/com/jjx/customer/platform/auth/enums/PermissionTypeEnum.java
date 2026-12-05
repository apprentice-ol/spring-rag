package com.jjx.customer.platform.auth.enums;

import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 权限点类型（sys_permission.type）：目录 / 菜单进菜单树，按钮进 authorities 做接口与数据权限。
 */
@Getter
@AllArgsConstructor
public enum PermissionTypeEnum {
    /** 目录 */
    DIR("DIR", "目录"),
    /** 菜单 */
    MENU("MENU", "菜单"),
    /** 按钮（接口与数据权限） */
    BUTTON("BUTTON", "按钮");

    private final String code;
    private final String desc;
}
