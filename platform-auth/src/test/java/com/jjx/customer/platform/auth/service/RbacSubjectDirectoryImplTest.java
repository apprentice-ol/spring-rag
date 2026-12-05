package com.jjx.customer.platform.auth.service;

import static com.jjx.customer.platform.auth.RbacMapperTestSupport.initTableInfo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.jjx.customer.platform.auth.mapper.SysRoleMapper;
import com.jjx.customer.platform.auth.mapper.SysUserMapper;
import com.jjx.customer.platform.auth.model.entity.SysRole;
import com.jjx.customer.platform.auth.model.entity.SysUser;
import com.jjx.customer.platform.common.auth.RbacSubjectDirectory;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * RBAC 主体目录单测：启用过滤（status=1）、id 口径（主键字符串）、角色码→id、
 * 名称兜底（name 空→code、realName 空→username）、脏 id 不进 IN 查询。
 * Mockito 全 mock，wrapper 渲染参数路由桩（同 RbacRoleServiceTest 口径）。
 */
class RbacSubjectDirectoryImplTest {

    private SysRoleMapper roleMapper;
    private SysUserMapper userMapper;
    private RbacSubjectDirectory directory;

    @BeforeEach
    void setUp() {
        initTableInfo(SysRole.class, SysUser.class);
        roleMapper = mock(SysRoleMapper.class);
        userMapper = mock(SysUserMapper.class);
        directory = new RbacSubjectDirectoryImpl(roleMapper, userMapper);
    }

    private static SysRole role(long id, String code, String name, int status) {
        SysRole role = new SysRole();
        role.setId(id);
        role.setCode(code);
        role.setName(name);
        role.setStatus(status);
        return role;
    }

    private static SysUser user(long id, String username, String realName, int status) {
        SysUser user = new SysUser();
        user.setId(id);
        user.setUsername(username);
        user.setRealName(realName);
        user.setStatus(status);
        return user;
    }

    /** 渲染 wrapper 并断言参数值含 expected（eq status=1 / in code / in id 的桩路由依据） */
    private static Collection<Object> params(AbstractWrapper<?, ?, ?> wrapper) {
        wrapper.getSqlSegment();
        return wrapper.getParamNameValuePairs().values();
    }

    @Test
    void listEnabledRoles只返回启用角色且id是主键字符串() {
        when(roleMapper.selectList(any())).thenAnswer(inv -> {
            LambdaQueryWrapper<SysRole> wrapper = inv.getArgument(0);
            // 桩路由：wrapper 参数里必须带 status=1，否则视为查询条件错误
            assertTrue(params(wrapper).contains(1), "listEnabledRoles 查询应限定 status=1");
            return List.of(role(1, "ADMIN", "管理员", 1), role(2, "USER", "普通用户", 1));
        });
        List<RbacSubjectDirectory.RoleSubject> roles = directory.listEnabledRoles();
        assertEquals(2, roles.size());
        assertEquals(new RbacSubjectDirectory.RoleSubject("1", "ADMIN", "管理员"), roles.get(0));
        assertEquals(new RbacSubjectDirectory.RoleSubject("2", "USER", "普通用户"), roles.get(1));
    }

    @Test
    void listEnabledUsers只返回启用用户且id是主键字符串() {
        when(userMapper.selectList(any())).thenAnswer(inv -> {
            LambdaQueryWrapper<SysUser> wrapper = inv.getArgument(0);
            assertTrue(params(wrapper).contains(1), "listEnabledUsers 查询应限定 status=1");
            return List.of(user(10, "zhangsan", "张三", 1));
        });
        List<RbacSubjectDirectory.UserSubject> users = directory.listEnabledUsers();
        assertEquals(1, users.size());
        assertEquals(new RbacSubjectDirectory.UserSubject("10", "zhangsan", "张三"), users.get(0));
    }

    @Test
    void roleIdsByCodes空入参不查库() {
        assertEquals(Set.of(), directory.roleIdsByCodes(List.of()));
        verifyNoInteractions(roleMapper);
    }

    @Test
    void roleIdsByCodes只命启用角色的id() {
        when(roleMapper.selectList(any())).thenReturn(List.of(role(1, "ADMIN", "管理员", 1)));
        Set<String> ids = directory.roleIdsByCodes(Set.of("ADMIN", "NOT_EXIST"));
        assertEquals(Set.of("1"), ids);
    }

    @Test
    void roleNamesByIds名称为空兜底角色码且忽略脏id() {
        when(roleMapper.selectByIds(any())).thenAnswer(inv -> {
            Collection<Long> ids = inv.getArgument(0);
            assertEquals(List.of(3L), ids.stream().toList(), "非数字 id 不应进入 IN 查询");
            return List.of(role(3, "DEV", null, 1));
        });
        var names = directory.roleNamesByIds(Set.of("3", "abc"));
        assertEquals(java.util.Map.of("3", "DEV"), names);
        verify(roleMapper).selectByIds(any());
    }

    @Test
    void userDisplayNamesByIdsrealName为空兜底username() {
        when(userMapper.selectByIds(any())).thenReturn(List.of(user(10, "zhangsan", "", 1)));
        var names = directory.userDisplayNamesByIds(Set.of("10"));
        assertEquals(java.util.Map.of("10", "zhangsan"), names);
    }

    @Test
    void 名称查询入参全为脏值时不查库() {
        assertEquals(java.util.Map.of(), directory.roleNamesByIds(Set.of("abc", "")));
        assertEquals(java.util.Map.of(), directory.userDisplayNamesByIds(List.of()));
        verifyNoInteractions(roleMapper);
        verifyNoInteractions(userMapper);
    }
}
