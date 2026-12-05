package com.jjx.customer.platform.auth.service;

import static com.jjx.customer.platform.auth.RbacMapperTestSupport.initTableInfo;
import static com.jjx.customer.platform.auth.RbacMapperTestSupport.renderParams;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.jjx.customer.platform.auth.mapper.SysRoleMapper;
import com.jjx.customer.platform.auth.mapper.SysUserMapper;
import com.jjx.customer.platform.auth.mapper.SysUserRoleMapper;
import com.jjx.customer.platform.auth.model.entity.SysRole;
import com.jjx.customer.platform.auth.model.entity.SysUser;
import com.jjx.customer.platform.auth.model.entity.SysUserRole;
import com.jjx.customer.platform.auth.properties.AuthProperties;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * InitialAccountSeeder 单测（mock Mapper，内存态模拟库表）：首次用环境变量建 admin（ADMIN）/
 * user（USER）两个初始账号、已有用户时不再建、密码为空的账号跳过、内置角色缺失时防御性跳过。
 */
class InitialAccountSeederTest {

    private SysUserMapper userMapper;
    private SysRoleMapper roleMapper;
    private SysUserRoleMapper userRoleMapper;
    private PasswordEncoder encoder;
    private AuthProperties props;

    private Map<String, SysRole> rolesByCode;
    private List<SysUser> users;
    private List<SysUserRole> userRoles;
    private long idSeq;
    private int userInsertCount;
    private int userRoleInsertCount;

    @BeforeEach
    void setUp() {
        initTableInfo(SysRole.class, SysUser.class);
        userMapper = mock(SysUserMapper.class);
        roleMapper = mock(SysRoleMapper.class);
        userRoleMapper = mock(SysUserRoleMapper.class);
        encoder = new BCryptPasswordEncoder();
        props = new AuthProperties();
        props.setAdminUsername("admin");
        props.setAdminPassword("Test-Admin-Pass-1");
        props.setUserUsername("user");
        props.setUserPassword("Test-User-Pass-1");

        rolesByCode = new HashMap<>();
        users = new ArrayList<>();
        userRoles = new ArrayList<>();
        idSeq = 0;
        userInsertCount = 0;
        userRoleInsertCount = 0;

        SysRole adminRole = new SysRole();
        adminRole.setId(1L);
        adminRole.setCode("ADMIN");
        adminRole.setBuiltin(1);
        rolesByCode.put("ADMIN", adminRole);
        SysRole userRole = new SysRole();
        userRole.setId(2L);
        userRole.setCode("USER");
        userRole.setBuiltin(1);
        rolesByCode.put("USER", userRole);

        // selectOne 走 wrapper 渲染参数后按角色码路由
        when(roleMapper.selectOne(any())).thenAnswer(inv -> {
            List<Object> values = new ArrayList<>(renderParams((AbstractWrapper<?, ?, ?>) inv.getArgument(0)));
            assertEquals(1, values.size(), "测试桩假设 wrapper 只有一个参数");
            return rolesByCode.get(String.valueOf(values.get(0)));
        });
        when(userMapper.selectCount(any())).thenAnswer(inv -> (long) users.size());
        when(userMapper.insert(any(SysUser.class))).thenAnswer(inv -> {
            SysUser user = inv.getArgument(0);
            user.setId(++idSeq);
            users.add(user);
            userInsertCount++;
            return 1;
        });
        when(userRoleMapper.insert(any(SysUserRole.class))).thenAnswer(inv -> {
            SysUserRole ur = inv.getArgument(0);
            ur.setId(++idSeq);
            userRoles.add(ur);
            userRoleInsertCount++;
            return 1;
        });
    }

    private InitialAccountSeeder newSeeder() {
        return new InitialAccountSeeder(userMapper, roleMapper, userRoleMapper, encoder, props);
    }

    @Test
    void 首次运行创建两个初始账号并挂内置角色() {
        newSeeder().run(null);

        assertEquals(2, users.size());
        SysUser adminUser = users.stream()
                .filter(u -> "admin".equals(u.getUsername())).findFirst().orElse(null);
        assertTrue(adminUser != null, "应创建 admin 初始账号");
        assertEquals("管理员", adminUser.getRealName());
        assertEquals(1, adminUser.getStatus());
        assertNotEquals("Test-Admin-Pass-1", adminUser.getPasswordHash(), "库里不应有明文密码");
        assertTrue(encoder.matches("Test-Admin-Pass-1", adminUser.getPasswordHash()));
        assertTrue(users.stream().anyMatch(u -> "user".equals(u.getUsername())));
        assertEquals(2, userRoles.size(), "两个初始账号各挂一个内置角色");
    }

    @Test
    void 已有用户时不再建账号() {
        SysUser existing = new SysUser();
        existing.setId(99L);
        existing.setUsername("someone");
        users.add(existing);

        newSeeder().run(null);

        assertEquals(0, userInsertCount, "sys_user 非空时不应再建初始账号");
        assertEquals(0, userRoleInsertCount);
    }

    @Test
    void 密码为空的初始账号跳过() {
        props.setAdminPassword("");
        props.setUserPassword("");

        newSeeder().run(null);

        assertEquals(0, users.size(), "用户名或密码为空 = 不启用该账号，不应创建");
    }

    @Test
    void 未配置的账号跳过但其它账号照常创建() {
        props.setAdminPassword("");
        // user 配置了密码，照常创建

        newSeeder().run(null);

        assertEquals(1, users.size());
        assertEquals("user", users.get(0).getUsername());
    }

    @Test
    void 内置角色缺失时防御性跳过() {
        rolesByCode.clear();

        newSeeder().run(null);

        assertEquals(0, users.size(), "init.sql 种子未执行时不应建账号");
    }
}
