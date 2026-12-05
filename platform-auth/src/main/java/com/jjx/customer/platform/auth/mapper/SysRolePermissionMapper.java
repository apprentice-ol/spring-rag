package com.jjx.customer.platform.auth.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.jjx.customer.platform.auth.model.entity.SysRolePermission;
import org.apache.ibatis.annotations.Mapper;

/**
 * 角色-权限点关联 Mapper。
 *
 * <p>基础增删改查由 {@link BaseMapper} 提供；单表条件查询在 Service 层用 Wrapper 组装。</p>
 */
@Mapper
public interface SysRolePermissionMapper extends BaseMapper<SysRolePermission> {
}
