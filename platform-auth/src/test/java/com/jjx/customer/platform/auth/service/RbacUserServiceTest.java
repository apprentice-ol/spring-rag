package com.jjx.customer.platform.auth.service;

import static com.jjx.customer.platform.auth.RbacMapperTestSupport.initTableInfo;
import static com.jjx.customer.platform.auth.RbacMapperTestSupport.renderParams;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.jjx.customer.platform.auth.mapper.SysRoleMapper;
import com.jjx.customer.platform.auth.mapper.SysUserMapper;
import com.jjx.customer.platform.auth.mapper.SysUserRoleMapper;
import com.jjx.customer.platform.auth.model.dto.CreateUserRequest;
import com.jjx.customer.platform.auth.model.dto.UserView;
import com.jjx.customer.platform.auth.model.dto.UpdateUserRequest;
import com.jjx.customer.platform.auth.model.entity.SysRole;
import com.jjx.customer.platform.auth.model.entity.SysUser;
import com.jjx.customer.platform.auth.model.entity.SysUserRole;
import com.jjx.customer.platform.common.auth.AuthPrincipal;
import com.jjx.customer.platform.common.auth.CurrentUserHolder;
import com.jjx.customer.platform.common.exception.ClientException;
import com.jjx.customer.platform.common.exception.ResourceNotFoundException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * 用户管理业务单测（新端点形态）：字段校验、三条保护规则（不能停用自己 / 不能去掉自己的 ADMIN /
 * 必须留有可用管理员）、重置密码、自己改密码验旧密码、DuplicateKeyException 原样抛出（409）。
 *
 * <p>Mapper 全是 mock：wrapper 先渲染再按参数值路由（角色 id 用 1/2，用户 id 从 7 起，
 * 两条普通查询的计数走内存态）。</p>
 */
class RbacUserServiceTest {

    private SysUserMapper userMapper;
    private SysRoleMapper roleMapper;
    private SysUserRoleMapper userRoleMapper;
    private PasswordEncoder encoder;
    private RbacUserService service;

    private Map<Long, SysUser> usersStore;
    private List<SysRole> rolesStore;
    /** userId -> 挂的角色 id（模拟 sys_user_role 行） */
    private Map<Long, List<Long>> roleIdsByUser;
    private long otherEnabledAdminCount;
    private boolean usernameTaken;
    private int userRoleDeleteCount;
    private int userRoleInsertCount;
    private List<SysUser> updatedUsers;

    @BeforeEach
    void setUp() {
        initTableInfo(SysUser.class, SysRole.class, SysUserRole.class);
        userMapper = mock(SysUserMapper.class);
        roleMapper = mock(SysRoleMapper.class);
        userRoleMapper = mock(SysUserRoleMapper.class);
        encoder = new BCryptPasswordEncoder();
        service = new RbacUserService(userMapper, roleMapper, userRoleMapper, encoder);

        usersStore = new LinkedHashMap<>();
        updatedUsers = new ArrayList<>();
        roleIdsByUser = new LinkedHashMap<>();
        otherEnabledAdminCount = 0;
        usernameTaken = false;
        userRoleDeleteCount = 0;
        userRoleInsertCount = 0;

        SysRole adminRole = new SysRole();
        adminRole.setId(1L);
        adminRole.setCode("ADMIN");
        adminRole.setName("管理员");
        adminRole.setBuiltin(1);
        SysRole userRole = new SysRole();
        userRole.setId(2L);
        userRole.setCode("USER");
        userRole.setName("普通用户");
        rolesStore = List.of(adminRole, userRole);

        // in(role_id/id/code, ...)：渲染参数值按编码或 id 匹配
        when(roleMapper.selectList(any())).thenAnswer(inv -> {
            Collection<Object> values = renderParams(inv.getArgument(0));
            List<SysRole> matched = new ArrayList<>();
            for (SysRole role : rolesStore) {
                if (values.contains(role.getCode()) || values.contains(role.getId())) {
                    matched.add(role);
                }
            }
            return matched;
        });
        when(roleMapper.selectOne(any())).thenAnswer(inv -> {
            List<Object> values = new ArrayList<>(renderParams((AbstractWrapper<?, ?, ?>) inv.getArgument(0)));
            assertEquals(1, values.size());
            for (SysRole role : rolesStore) {
                if (role.getCode().equals(String.valueOf(values.get(0)))) {
                    return role;
                }
            }
            return null;
        });
        when(roleMapper.selectByIds(any())).thenAnswer(inv -> {
            Collection<Long> ids = inv.getArgument(0);
            List<SysRole> matched = new ArrayList<>();
            for (SysRole role : rolesStore) {
                if (ids.contains(role.getId())) {
                    matched.add(role);
                }
            }
            return matched;
        });
        // eq(user_id, X) / eq(role_id, X) 渲染后都是单个 Long：角色 id 用 1/2、用户 id 从 7 起，按值区分
        when(userRoleMapper.selectList(any())).thenAnswer(inv -> {
            Collection<Object> values = renderParams(inv.getArgument(0));
            List<SysUserRole> matched = new ArrayList<>();
            for (Map.Entry<Long, List<Long>> entry : roleIdsByUser.entrySet()) {
                boolean byUser = values.contains(entry.getKey());
                boolean byRole = entry.getValue().stream().anyMatch(values::contains);
                if (!byUser && !byRole) {
                    continue;
                }
                for (Long roleId : entry.getValue()) {
                    SysUserRole link = new SysUserRole();
                    link.setId((long) (matched.size() + 1));
                    link.setUserId(entry.getKey());
                    link.setRoleId(roleId);
                    matched.add(link);
                }
            }
            return matched;
        });
        when(userRoleMapper.delete(any())).thenAnswer(inv -> {
            userRoleDeleteCount++;
            return 1;
        });
        when(userRoleMapper.insert(any(SysUserRole.class))).thenAnswer(inv -> {
            userRoleInsertCount++;
            return 1;
        });
        // selectCount 两种用途：eq(username, 字符串值) = 用户名占用检查；in(id,..)+eq(status,1) = 可用管理员计数
        when(userMapper.selectCount(any())).thenAnswer(inv -> {
            Collection<Object> values = renderParams(inv.getArgument(0));
            for (Object value : values) {
                if (value instanceof String) {
                    if (usernameTaken) {
                        return 1L;
                    }
                    return 0L;
                }
            }
            return otherEnabledAdminCount;
        });
        when(userMapper.selectById(any())).thenAnswer(inv -> usersStore.get((Long) inv.getArgument(0)));
        when(userMapper.insert(any(SysUser.class))).thenAnswer(inv -> {
            SysUser user = inv.getArgument(0);
            user.setId((long) (usersStore.size() + 100));
            usersStore.put(user.getId(), user);
            return 1;
        });
        when(userMapper.updateById(any(SysUser.class))).thenAnswer(inv -> {
            updatedUsers.add(inv.getArgument(0));
            return 1;
        });
    }

    @AfterEach
    void tearDown() {
        CurrentUserHolder.clear();
    }

    private SysUser storedUser(long id, String username, boolean enabled) {
        SysUser user = new SysUser();
        user.setId(id);
        user.setUsername(username);
        user.setRealName("用户" + id);
        user.setPasswordHash(encoder.encode("Old-Pass-" + id));
        if (enabled) {
            user.setStatus(1);
        } else {
            user.setStatus(0);
        }
        usersStore.put(id, user);
        return user;
    }

    private void loginAs(String userId) {
        CurrentUserHolder.set(new AuthPrincipal(userId, "current", "当前用户",
                Set.of("USER"), Set.of()));
    }

    private CreateUserRequest createRequest(String username, String password, String realName, List<Long> roleIds) {
        return new CreateUserRequest(username, password, realName, roleIds);
    }

    private UpdateUserRequest updateRequest(String realName, Integer status) {
        return new UpdateUserRequest(realName, status);
    }

    @Test
    void 用户名与姓名与密码校验() {
        assertThrows(ClientException.class,
                () -> service.create(createRequest("a", "Test-Pass-123", "显示名", List.of(2L))));
        assertThrows(ClientException.class,
                () -> service.create(createRequest("坏名字", "Test-Pass-123", "显示名", List.of(2L))));
        assertThrows(ClientException.class,
                () -> service.create(createRequest("newuser", "Test-Pass-123", " ", List.of(2L))));
        assertThrows(ClientException.class,
                () -> service.create(createRequest("newuser", "123", "显示名", List.of(2L))));
        ClientException e = assertThrows(ClientException.class,
                () -> service.create(createRequest("newuser", "x".repeat(73), "显示名", List.of(2L))));
        assertTrue(e.getMessage().contains("72"));
    }

    @Test
    void 用户名已占用拒绝创建() {
        usernameTaken = true;
        ClientException e = assertThrows(ClientException.class,
                () -> service.create(createRequest("admin", "Test-Pass-123", "显示名", List.of(2L))));
        assertTrue(e.getMessage().contains("已存在"));
    }

    @Test
    void 角色不存在拒绝创建() {
        ClientException e = assertThrows(ClientException.class,
                () -> service.create(createRequest("newuser", "Test-Pass-123", "显示名", List.of(999L))));
        assertTrue(e.getMessage().contains("999"));
    }

    @Test
    void 创建成功密码入库为哈希并挂角色() {
        usernameTaken = false;
        UserView view = service.create(createRequest("newuser", "Test-Pass-123", "新用户", List.of(2L)));

        assertEquals("newuser", view.username());
        assertEquals("新用户", view.realName());
        assertEquals(1, view.status());
        assertEquals(1, view.roles().size());
        assertEquals("USER", view.roles().get(0).code());
        SysUser stored = usersStore.get(view.id());
        assertNotNull(stored);
        assertNotEquals("Test-Pass-123", stored.getPasswordHash());
        assertTrue(encoder.matches("Test-Pass-123", stored.getPasswordHash()));
        assertEquals(1, userRoleInsertCount);
    }

    @Test
    void 并发撞库DuplicateKey原样抛出() {
        usernameTaken = false;
        when(userMapper.insert(any(SysUser.class))).thenThrow(new DuplicateKeyException("dup"));
        assertThrows(DuplicateKeyException.class,
                () -> service.create(createRequest("raceuser", "Test-Pass-123", "显示名", List.of(2L))));
    }

    @Test
    void 不能停用自己_update与delete两路都拦() {
        storedUser(7, "self", true);
        loginAs("7");

        ClientException e1 = assertThrows(ClientException.class,
                () -> service.update(7L, updateRequest("新名字", 0)));
        assertTrue(e1.getMessage().contains("不能停用自己"));
        ClientException e2 = assertThrows(ClientException.class, () -> service.disable(7L));
        assertTrue(e2.getMessage().contains("不能停用自己"));
    }

    @Test
    void 不能去掉自己的ADMIN角色() {
        storedUser(7, "self", true);
        roleIdsByUser.put(7L, List.of(1L));
        loginAs("7");

        ClientException e = assertThrows(ClientException.class,
                () -> service.assignRoles(7L, List.of(2L)));
        assertTrue(e.getMessage().contains("不能去掉自己的 ADMIN"));
    }

    @Test
    void 最后一个启用管理员不能被停用或降级() {
        SysUser target = storedUser(8, "admin2", true);
        roleIdsByUser.put(8L, List.of(1L));
        loginAs("9");
        otherEnabledAdminCount = 0; // 除目标外没有其它启用管理员

        ClientException e1 = assertThrows(ClientException.class,
                () -> service.update(8L, updateRequest("新名字", 0)));
        assertTrue(e1.getMessage().contains("管理员"));
        ClientException e2 = assertThrows(ClientException.class, () -> service.disable(8L));
        assertTrue(e2.getMessage().contains("管理员"));
        ClientException e3 = assertThrows(ClientException.class,
                () -> service.assignRoles(8L, List.of(2L)));
        assertTrue(e3.getMessage().contains("管理员"));
        assertEquals(1, target.getStatus(), "停用失败不应改动状态");
    }

    @Test
    void 有其它启用管理员时可正常停用与降级() {
        storedUser(8, "admin2", true);
        roleIdsByUser.put(8L, List.of(1L));
        // 另一个可用管理员（id 9）
        storedUser(9, "admin3", true);
        roleIdsByUser.put(9L, List.of(1L));
        loginAs("9");
        otherEnabledAdminCount = 1;

        UserView disabled = service.disable(8L);
        assertEquals(0, disabled.status());
        assertEquals(1, updatedUsers.size());

        updatedUsers.clear();
        service.assignRoles(8L, List.of(2L));
        assertEquals(1, userRoleDeleteCount);
        assertEquals(1, userRoleInsertCount);
    }

    @Test
    void 自己改密码旧密码不对拒绝() {
        SysUser user = storedUser(7, "self", true);
        ClientException e = assertThrows(ClientException.class,
                () -> service.changeOwnPasswordByPrincipal(principalOf("7"), "Wrong-Pass-1", "New-Pass-123"));
        assertTrue(e.getMessage().contains("原密码不正确"));
        assertTrue(encoder.matches("Old-Pass-7", user.getPasswordHash()));
    }

    @Test
    void 自己改密码成功与免登身份拒绝() {
        storedUser(7, "self", true);
        service.changeOwnPasswordByPrincipal(principalOf("7"), "Old-Pass-7", "New-Pass-123");
        assertTrue(encoder.matches("New-Pass-123", updatedUsers.get(0).getPasswordHash()));

        ClientException e = assertThrows(ClientException.class,
                () -> service.changeOwnPasswordByPrincipal(principalOf("local-admin"), "a", "New-Pass-123"));
        assertTrue(e.getMessage().contains("不支持修改密码"));
    }

    @Test
    void 重置他人密码成功() {
        storedUser(8, "admin2", true);
        service.resetPassword(8L, "Reset-Pass-9");
        assertTrue(encoder.matches("Reset-Pass-9", updatedUsers.get(0).getPasswordHash()));
    }

    @Test
    void 用户不存在返回404语义异常() {
        assertThrows(ResourceNotFoundException.class, () -> service.disable(999L));
        assertThrows(ResourceNotFoundException.class, () -> service.get(999L));
    }

    @Test
    void 改名不停用不触发保护规则且状态不变() {
        SysUser user = storedUser(7, "self", true);
        loginAs("999");

        UserView view = service.update(7L, updateRequest("新名字", 1));
        assertEquals("新名字", view.realName());
        assertEquals(1, view.status());
        assertFalse(updatedUsers.isEmpty());
        assertEquals(1, user.getStatus());
    }

    @Test
    void 分页count不带排序selectList带排序与LIMIT() {
        // 回归：PG 下 COUNT(*) 带 ORDER BY 列会报错（must appear in the GROUP BY clause or be used
        // in an aggregate function），所以 selectCount 的 wrapper 必须干净，排序与 LIMIT 只在 selectList 上
        when(userMapper.selectList(any())).thenReturn(List.of());

        service.page("张三", 2, 5);

        ArgumentCaptor<LambdaQueryWrapper<SysUser>> countCaptor =
                ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(userMapper).selectCount(countCaptor.capture());
        ArgumentCaptor<LambdaQueryWrapper<SysUser>> listCaptor =
                ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(userMapper).selectList(listCaptor.capture());

        String countSegment = countCaptor.getValue().getSqlSegment().toUpperCase(Locale.ROOT);
        assertTrue(countSegment.contains("LIKE"), "count wrapper 应带 keyword 过滤: " + countSegment);
        assertFalse(countSegment.contains("ORDER BY"), "count wrapper 不能带 ORDER BY: " + countSegment);
        assertFalse(countSegment.contains("LIMIT"), "count wrapper 不能带 LIMIT: " + countSegment);

        String listSegment = listCaptor.getValue().getSqlSegment().toUpperCase(Locale.ROOT);
        assertTrue(listSegment.contains("LIKE"), "列表 wrapper 应带 keyword 过滤: " + listSegment);
        assertTrue(listSegment.contains("ORDER BY"), "列表 wrapper 应带 ORDER BY: " + listSegment);
        assertTrue(listSegment.contains("LIMIT"), "列表 wrapper 应带 LIMIT: " + listSegment);
        assertTrue(listSegment.contains("OFFSET"), "列表 wrapper 应带 OFFSET: " + listSegment);
    }

    private AuthPrincipal principalOf(String userId) {
        return new AuthPrincipal(userId, "current", "当前用户", Set.of("USER"), Set.of());
    }
}
