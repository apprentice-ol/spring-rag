package com.jjx.customer.platform.auth.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.jjx.customer.platform.auth.model.entity.SysRole;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * 角色 Mapper。
 *
 * <p>基础增删改查由 {@link BaseMapper} 提供；用户与角色的关联查询使用 XML 自定义 SQL
 * （resources/mapper/SysRoleMapper.xml），与参考项目保持一致。</p>
 */
@Mapper
public interface SysRoleMapper extends BaseMapper<SysRole> {

    /**
     * 查询用户已分配的角色（仅启用状态）。
     *
     * @param userId 用户 ID
     * @return 角色列表；未分配时返回空列表
     */
    List<SysRole> selectByUserId(@Param("userId") Long userId);
}
