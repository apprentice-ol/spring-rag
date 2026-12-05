package com.jjx.customer.platform.ingestion.acl.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.jjx.customer.platform.ingestion.acl.DocAclEntity;
import org.apache.ibatis.annotations.Mapper;

/** 文档授权 Mapper（零注解 SQL，条件查询在 Service 层用 Wrapper 组装）。 */
@Mapper
public interface DocAclMapper extends BaseMapper<DocAclEntity> {
}
