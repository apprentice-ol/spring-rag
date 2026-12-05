package com.jjx.customer.platform.auth.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.jjx.customer.platform.auth.model.entity.SysPermission;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * 权限点 Mapper。
 *
 * <p>基础增删改查由 {@link BaseMapper} 提供；按用户查权限点的三表关联查询写 XML
 * （resources/mapper/SysPermissionMapper.xml），与参考项目保持一致。</p>
 */
@Mapper
public interface SysPermissionMapper extends BaseMapper<SysPermission> {

    /**
     * 查询用户通过角色获得的全部权限点（去重，按排序号升序）。
     *
     * @param userId 用户 ID
     * @return 权限点列表；无权限时返回空列表
     */
    List<SysPermission> selectByUserId(@Param("userId") Long userId);
}
