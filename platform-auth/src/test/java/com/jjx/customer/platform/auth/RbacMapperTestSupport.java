package com.jjx.customer.platform.auth;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfo;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import org.apache.ibatis.builder.MapperBuilderAssistant;

/**
 * MyBatis-Plus Mapper 单测支持：脱离 MyBatis 运行时时 LambdaQueryWrapper 的条件是惰性的，
 * 必须先初始化实体的 TableInfo 缓存、再渲染一次表达式，paramNameValuePairs 才有值——
 * mock Mapper 的桩就靠渲染出来的参数值路由（eq/in 的目标 id 或编码）。
 */
public final class RbacMapperTestSupport {

    private RbacMapperTestSupport() {
    }

    /** 初始化实体 TableInfo（幂等，重复调用返回已有缓存） */
    public static void initTableInfo(Class<?>... entityClasses) {
        MapperBuilderAssistant assistant =
                new MapperBuilderAssistant(new MybatisConfiguration(), "");
        for (Class<?> entityClass : entityClasses) {
            TableInfo existing = TableInfoHelper.getTableInfo(entityClass);
            if (existing == null) {
                TableInfoHelper.initTableInfo(assistant, entityClass);
            }
        }
    }

    /** 渲染 wrapper（填充参数）并返回参数值集合（eq/in 的目标值在里面） */
    public static Collection<Object> renderParams(AbstractWrapper<?, ?, ?> wrapper) {
        wrapper.getSqlSegment();
        return wrapper.getParamNameValuePairs().values();
    }

    /** 渲染 wrapper 并返回参数值列表（测试断言用） */
    public static List<Object> renderParamList(AbstractWrapper<?, ?, ?> wrapper) {
        return new ArrayList<>(renderParams(wrapper));
    }
}
