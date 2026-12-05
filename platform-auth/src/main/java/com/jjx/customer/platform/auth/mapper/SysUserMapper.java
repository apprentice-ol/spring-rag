package com.jjx.customer.platform.auth.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.jjx.customer.platform.auth.model.entity.SysUser;
import org.apache.ibatis.annotations.Mapper;

/**
 * 系统用户 Mapper。
 *
 * <p>基础增删改查由 {@link BaseMapper} 提供；单表条件查询在 Service 层用 Wrapper 组装，
 * 不在接口里写注解 SQL。</p>
 */
@Mapper
public interface SysUserMapper extends BaseMapper<SysUser> {
}
