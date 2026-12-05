package com.jjx.customer.platform.auth.service;

import static com.jjx.customer.platform.auth.RbacMapperTestSupport.initTableInfo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.jjx.customer.platform.auth.mapper.SysPermissionMapper;
import com.jjx.customer.platform.auth.mapper.SysRoleMapper;
import com.jjx.customer.platform.auth.mapper.SysRolePermissionMapper;
import com.jjx.customer.platform.auth.mapper.SysUserRoleMapper;
import com.jjx.customer.platform.auth.model.dto.CreateRoleRequest;
import com.jjx.customer.platform.auth.model.dto.PermissionIdsRequest;
import com.jjx.customer.platform.auth.model.dto.RoleView;
import com.jjx.customer.platform.auth.model.dto.UpdateRoleRequest;
import com.jjx.customer.platform.auth.model.entity.SysPermission;
import com.jjx.customer.platform.auth.model.entity.SysRole;
import com.jjx.customer.platform.auth.model.entity.SysRolePermission;
import com.jjx.customer.platform.auth.model.entity.SysUserRole;
import com.jjx.customer.platform.common.exception.ClientException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;

/**
 * 角色管理业务单测（新端点形态）：编码/名称校验、内置 ADMIN 不可改、内置角色与在用角色不可停用、
 * 授权权限点先删后插且 permissionIds 必须真实存在、DuplicateKeyException 原样抛出（409）。
 */
class RbacRoleServiceTest {

    private SysRoleMapper roleMapper;
    private SysRolePermissionMapper rolePermissionMapper;
    private SysUserRoleMapper userRoleMapper;
    private SysPermissionMapper permissionMapper;
    private RbacRoleService service;

    private Map<Long, SysRole> rolesStore;
    private List<SysRolePermission> rolePerms;
    private List<SysUserRole> userRoleLinks;
    private List<SysPermission> permissionsStore;
    private boolean codeTaken;
    private int permDeleteCount;
    private int permInsertCount;

    @BeforeEach
    void setUp() {
        initTableInfo(SysRole.class, SysRolePermission.class, SysUserRole.class, SysPermission.class);
        roleMapper = mock(SysRoleMapper.class);
        rolePermissionMapper = mock(SysRolePermissionMapper.class);
        userRoleMapper = mock(SysUserRoleMapper.class);
        permissionMapper = mock(SysPermissionMapper.class);
        service = new RbacRoleService(roleMapper, rolePermissionMapper, userRoleMapper, permissionMapper);

        rolesStore = new LinkedHashMap<>();
        rolePerms = new ArrayList<>();
        userRoleLinks = new ArrayList<>();
        permissionsStore = new ArrayList<>();
        codeTaken = false;
        permDeleteCount = 0;
        permInsertCount = 0;

        rolesStore.put(1L, role(1L, "ADMIN", "管理员", 1));
        rolesStore.put(2L, role(2L, "VIEWER", "只读观察", 0));
        permissionsStore.add(permission(300L, "observe:dashboard:view"));
        permissionsStore.add(permission(310L, "system:user:list"));

        when(roleMapper.selectById(any())).thenAnswer(inv -> rolesStore.get((Long) inv.getArgument(0)));
        when(roleMapper.selectCount(any())).thenAnswer(inv -> {
            if (codeTaken) {
                return 1L;
            }
            return 0L;
        });
        when(roleMapper.selectList(any())).thenAnswer(inv -> List.copyOf(rolesStore.values()));
        when(roleMapper.insert(any(SysRole.class))).thenAnswer(inv -> {
            SysRole role = inv.getArgument(0);
            role.setId((long) (rolesStore.size() + 10));
            rolesStore.put(role.getId(), role);
            return 1;
        });
        when(roleMapper.updateById(any(SysRole.class))).thenReturn(1);
        when(rolePermissionMapper.selectList(any())).thenAnswer(inv -> {
            if (inv.getArgument(0) == null) {
                return new ArrayList<>(rolePerms);
            }
            return new ArrayList<>(rolePerms);
        });
        when(rolePermissionMapper.insert(any(SysRolePermission.class))).thenAnswer(inv -> {
            rolePerms.add(inv.getArgument(0));
            permInsertCount++;
            return 1;
        });
        when(rolePermissionMapper.delete(any())).thenAnswer(inv -> {
            permDeleteCount++;
            return 1;
        });
        // selectList(null)（全表小查询）回全量；selectCount 走内存计数
        when(userRoleMapper.selectList(any())).thenAnswer(inv -> {
            if (inv.getArgument(0) == null) {
                return new ArrayList<>(userRoleLinks);
            }
            return new ArrayList<>(userRoleLinks);
        });
        when(userRoleMapper.selectCount(any())).thenAnswer(inv -> (long) userRoleLinks.size());
        when(permissionMapper.selectByIds(any())).thenAnswer(inv -> {
            java.util.Collection<Long> ids = inv.getArgument(0);
            List<SysPermission> matched = new ArrayList<>();
            for (SysPermission permission : permissionsStore) {
                if (ids.contains(permission.getId())) {
                    matched.add(permission);
                }
            }
            return matched;
        });
    }

    private SysRole role(long id, String code, String name, int builtin) {
        SysRole entity = new SysRole();
        entity.setId(id);
        entity.setCode(code);
        entity.setName(name);
        entity.setBuiltin(builtin);
        entity.setStatus(1);
        return entity;
    }

    private SysPermission permission(long id, String code) {
        SysPermission entity = new SysPermission();
        entity.setId(id);
        entity.setCode(code);
        entity.setType("BUTTON");
        entity.setStatus(1);
        return entity;
    }

    private SysRolePermission roleIdPerm(long roleId, long permissionId) {
        SysRolePermission rp = new SysRolePermission();
        rp.setId((long) (rolePerms.size() + 1));
        rp.setRoleId(roleId);
        rp.setPermissionId(permissionId);
        return rp;
    }

    @Test
    void 角色列表带权限点与用户数() {
        rolePerms.add(roleIdPerm(1L, 300L));
        rolePerms.add(roleIdPerm(1L, 310L));
        for (long userId : List.of(11L, 12L, 13L)) {
            SysUserRole link = new SysUserRole();
            link.setId(userId);
            link.setUserId(userId);
            link.setRoleId(2L);
            userRoleLinks.add(link);
        }

        List<RoleView> views = service.list();

        assertEquals(2, views.size());
        RoleView admin = views.get(0);
        assertEquals("ADMIN", admin.code());
        assertEquals(1, admin.builtin());
        assertEquals(List.of(300L, 310L), admin.permissionIds());
        assertEquals(0L, admin.userCount());
        RoleView viewer = views.get(1);
        assertEquals(0, viewer.builtin());
        assertEquals(3L, viewer.userCount());
    }

    @Test
    void 编码与名称校验() {
        assertThrows(ClientException.class, () -> service.create(new CreateRoleRequest("editor", "编辑")));
        assertThrows(ClientException.class, () -> service.create(new CreateRoleRequest("E", "编辑")));
        assertThrows(ClientException.class, () -> service.create(new CreateRoleRequest("EDITOR", " ")));
    }

    @Test
    void 编码已存在拒绝() {
        codeTaken = true;
        ClientException e = assertThrows(ClientException.class,
                () -> service.create(new CreateRoleRequest("VIEWER", "只读观察")));
        assertTrue(e.getMessage().contains("已存在"));
    }

    @Test
    void 创建成功() {
        RoleView view = service.create(new CreateRoleRequest("EDITOR", "编辑"));

        assertNotNull(view.id());
        assertEquals("EDITOR", view.code());
        assertEquals(0, view.builtin());
        assertEquals(1, view.status());
        assertTrue(view.permissionIds().isEmpty());
    }

    @Test
    void 并发撞码DuplicateKey原样抛出() {
        codeTaken = false;
        when(roleMapper.insert(any(SysRole.class))).thenThrow(new DuplicateKeyException("dup"));
        assertThrows(DuplicateKeyException.class,
                () -> service.create(new CreateRoleRequest("RACE", "竞争")));
    }

    @Test
    void 内置ADMIN不可修改() {
        ClientException e = assertThrows(ClientException.class,
                () -> service.update(1L, new UpdateRoleRequest("超级管理员", 1)));
        assertTrue(e.getMessage().contains("ADMIN"));
        ClientException e2 = assertThrows(ClientException.class,
                () -> service.assignPermissions(1L, new PermissionIdsRequest(List.of(300L))));
        assertTrue(e2.getMessage().contains("ADMIN"));
    }

    @Test
    void 内置ADMIN之外的内置角色可以改名() {
        RoleView view = service.update(2L, new UpdateRoleRequest("只读观察改", 1));
        assertEquals("只读观察改", view.name());
        assertEquals(1, view.status());
    }

    @Test
    void 内置角色不可删除() {
        ClientException e = assertThrows(ClientException.class, () -> service.disable(1L));
        assertTrue(e.getMessage().contains("内置角色"));
    }

    @Test
    void 在用角色不可删除() {
        SysUserRole link = new SysUserRole();
        link.setId(21L);
        link.setUserId(11L);
        link.setRoleId(2L);
        userRoleLinks.add(link);

        ClientException e = assertThrows(ClientException.class, () -> service.disable(2L));
        assertTrue(e.getMessage().contains("该角色下还有用户"));
        verify(roleMapper, never()).updateById(any(SysRole.class));
    }

    @Test
    void 普通空闲角色停用成功() {
        RoleView view = service.disable(2L);
        assertEquals(0, view.status());
    }

    @Test
    void 授权权限点先删后插且ids必须存在() {
        RoleView view = service.assignPermissions(2L, new PermissionIdsRequest(List.of(300L, 310L)));
        assertEquals(List.of(300L, 310L), view.permissionIds());
        assertEquals(1, permDeleteCount);
        assertEquals(2, permInsertCount);

        ClientException e = assertThrows(ClientException.class,
                () -> service.assignPermissions(2L, new PermissionIdsRequest(List.of(999L))));
        assertTrue(e.getMessage().contains("999"));
    }

    @Test
    void 角色不存在返回404语义异常() {
        assertThrows(com.jjx.customer.platform.common.exception.ResourceNotFoundException.class,
                () -> service.disable(999L));
    }
}
