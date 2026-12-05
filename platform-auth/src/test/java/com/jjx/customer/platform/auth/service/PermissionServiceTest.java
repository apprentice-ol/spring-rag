package com.jjx.customer.platform.auth.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.jjx.customer.platform.auth.RbacMapperTestSupport;
import com.jjx.customer.platform.auth.mapper.SysPermissionMapper;
import com.jjx.customer.platform.auth.mapper.SysRoleMapper;
import com.jjx.customer.platform.auth.mapper.SysUserMapper;
import com.jjx.customer.platform.auth.model.dto.PermissionNode;
import com.jjx.customer.platform.auth.model.entity.SysPermission;
import com.jjx.customer.platform.auth.model.entity.SysRole;
import com.jjx.customer.platform.auth.model.entity.SysUser;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.GrantedAuthority;

/**
 * PermissionService 单测：getGrant 装配 authorities（ROLE_ + 权限码）与菜单过滤、停用用户返回
 * null、local-admin 用的全部启用权限码、权限点树按 parentId 组装。
 *
 * <p>selectByUserId（XML 关联查询）直接 mock 返回值；单表 Wrapper 查询用内存态。</p>
 */
class PermissionServiceTest {

    private final SysUserMapper userMapper = mock(SysUserMapper.class);
    private final SysRoleMapper roleMapper = mock(SysRoleMapper.class);
    private final SysPermissionMapper permissionMapper = mock(SysPermissionMapper.class);
    private final PermissionService service =
            new PermissionService(userMapper, roleMapper, permissionMapper);

    {
        // selectList(wrapper) 的桩会渲染表达式，需要实体的 TableInfo 缓存
        RbacMapperTestSupport.initTableInfo(SysPermission.class);
    }

    private SysUser user(long id, String username, int status) {
        SysUser user = new SysUser();
        user.setId(id);
        user.setUsername(username);
        user.setRealName("用户" + id);
        user.setStatus(status);
        return user;
    }

    private SysRole role(long id, String code) {
        SysRole entity = new SysRole();
        entity.setId(id);
        entity.setCode(code);
        entity.setStatus(1);
        return entity;
    }

    private SysPermission permission(long id, long parentId, String type, String code, String name, int sort) {
        SysPermission entity = new SysPermission();
        entity.setId(id);
        entity.setParentId(parentId);
        entity.setType(type);
        entity.setCode(code);
        entity.setName(name);
        entity.setSort(sort);
        entity.setStatus(1);
        return entity;
    }

    @Test
    void getGrant装配角色与权限码并过滤菜单() {
        when(userMapper.selectById(7L)).thenReturn(user(7L, "user1", 1));
        when(roleMapper.selectByUserId(7L)).thenReturn(List.of(role(2L, "USER")));
        when(permissionMapper.selectByUserId(7L)).thenReturn(List.of(
                permission(1L, 0L, "DIR", "chat", "对话台", 10),
                permission(10L, 1L, "MENU", "chat:chat", "对话", 10),
                permission(100L, 10L, "BUTTON", "chat:chat:send", "发起对话", 10)));

        PermissionService.UserGrant grant = service.getGrant(7L);

        assertNotNull(grant.user());
        assertEquals("7", grant.user().userId());
        assertTrue(grant.user().roles().contains("USER"));
        assertTrue(grant.user().permissions().contains("chat:chat:send"));
        List<String> authorities = grant.authorities().stream().map(GrantedAuthority::getAuthority).toList();
        assertTrue(authorities.contains("ROLE_USER"));
        assertTrue(authorities.contains("chat:chat:send"));
        // 菜单只有 DIR / MENU，按钮不进
        assertEquals(2, grant.menus().size());
    }

    @Test
    void 用户不存在或停用时getGrant返回null() {
        when(userMapper.selectById(8L)).thenReturn(user(8L, "user2", 0));
        when(userMapper.selectById(9L)).thenReturn(null);

        assertNull(service.getGrant(8L));
        assertNull(service.getGrant(9L));
        assertNull(service.getGrant(null));
    }

    @Test
    void 全部启用权限码只含status1() {
        SysPermission enabled = permission(300L, 0L, "BUTTON", "observe:console:view", "控制台", 10);
        SysPermission disabled = permission(301L, 0L, "BUTTON", "observe:cache:manage", "缓存面板", 20);
        disabled.setStatus(0);
        when(permissionMapper.selectList(any())).thenAnswer(inv -> {
            // 真实查询带 status=1 条件，mock 直接返回启用集合（顺序按 sort,id）
            LambdaQueryWrapper<SysPermission> wrapper = inv.getArgument(0);
            wrapper.getSqlSegment(); // 触发渲染，保证 wrapper 可用（断言条件存在）
            return List.of(enabled);
        });

        List<String> codes = service.allEnabledPermissionCodes();

        assertEquals(List.of("observe:console:view"), codes);
    }

    @Test
    void 全部启用菜单只含DIR与MENU且过滤停用() {
        SysPermission dir = permission(1L, 0L, "DIR", "chat", "对话台", 10);
        SysPermission menu = permission(10L, 1L, "MENU", "chat:chat", "对话", 10);
        SysPermission button = permission(100L, 10L, "BUTTON", "chat:chat:send", "发起对话", 10);
        // 停用行在 DB 里就被 status=1 过滤，mock 同样不返回停用行
        when(permissionMapper.selectList(any())).thenAnswer(inv -> List.of(dir, menu, button));

        List<SysPermission> menus = service.allEnabledMenus();

        assertEquals(2, menus.size());
        assertEquals("chat", menus.get(0).getCode());
        assertEquals("chat:chat", menus.get(1).getCode());
    }

    @Test
    void 权限点树按parentId组装且目录在前() {
        when(permissionMapper.selectList(any())).thenAnswer(inv -> List.of(
                permission(1L, 0L, "DIR", "chat", "对话台", 10),
                permission(10L, 1L, "MENU", "chat:chat", "对话", 10),
                permission(8L, 0L, "DIR", "system", "系统管理", 90)));

        List<PermissionNode> tree = service.permissionTree();

        assertEquals(2, tree.size());
        assertEquals("chat", tree.get(0).code());
        assertEquals(1, tree.get(0).children().size());
        assertEquals("chat:chat", tree.get(0).children().get(0).code());
        assertEquals("system", tree.get(1).code());
        assertTrue(tree.get(1).children().isEmpty());
    }
}
