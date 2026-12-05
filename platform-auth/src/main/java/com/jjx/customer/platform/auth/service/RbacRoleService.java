package com.jjx.customer.platform.auth.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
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
import com.jjx.customer.platform.common.exception.ResourceNotFoundException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 角色管理业务（/system/roles 接口的后端，端点划分照参考项目 finance-auth 的
 * RoleAdminController）：列表、创建、改名/启停、停用（软删）、授权权限点。
 *
 * <p>保护规则：内置角色不可删除；内置 ADMIN 角色不允许修改（名称/状态/权限都不行）；角色下
 * 还有用户时不能删除；授权的 permissionIds 必须真实存在。code 撞库的并发窗口
 * {@link DuplicateKeyException} 不捕获，由全局异常处理器转 409。Mapper 接口不写注解 SQL，
 * 角色在用人数用 user_role 的 selectCount。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RbacRoleService {

    private static final Pattern ROLE_CODE_PATTERN = Pattern.compile("^[A-Z][A-Z0-9_]{1,63}$");
    private static final String ADMIN_CODE = "ADMIN";

    private final SysRoleMapper roleMapper;
    private final SysRolePermissionMapper rolePermissionMapper;
    private final SysUserRoleMapper userRoleMapper;
    private final SysPermissionMapper permissionMapper;

    // ===== 查询 =====

    public List<RoleView> list() {
        // 全表数据量小（角色 / 关联都是个位数~几十行），4 条查询内存分组，避免逐角色查库
        List<SysRole> roles = roleMapper.selectList(new LambdaQueryWrapper<SysRole>().orderByAsc(SysRole::getId));
        Map<Long, Set<Long>> permsByRole = new HashMap<>();
        rolePermissionMapper.selectList(null).forEach(
                rp -> permsByRole.computeIfAbsent(rp.getRoleId(), k -> new LinkedHashSet<>()).add(rp.getPermissionId()));
        Map<Long, Long> userCountByRole = new HashMap<>();
        userRoleMapper.selectList(null).forEach(
                ur -> userCountByRole.merge(ur.getRoleId(), 1L, Long::sum));

        List<RoleView> views = new ArrayList<>();
        for (SysRole role : roles) {
            views.add(toView(role,
                    List.copyOf(permsByRole.getOrDefault(role.getId(), Set.of())),
                    userCountByRole.getOrDefault(role.getId(), 0L)));
        }
        return views;
    }

    // ===== 写操作 =====

    @Transactional
    public RoleView create(CreateRoleRequest request) {
        String code = "";
        if (request.code() != null) {
            code = request.code().trim();
        }
        if (!ROLE_CODE_PATTERN.matcher(code).matches()) {
            throw new ClientException("角色编码必须为大写字母开头的大写字母/数字/下划线，长度 2~64");
        }
        Long taken = roleMapper.selectCount(new LambdaQueryWrapper<SysRole>().eq(SysRole::getCode, code));
        if (taken != null && taken > 0) {
            throw new ClientException("角色编码已存在: " + code);
        }
        validateName(request.name());

        SysRole role = new SysRole();
        role.setCode(code);
        role.setName(request.name().trim());
        role.setBuiltin(0);
        role.setStatus(1);
        roleMapper.insert(role);
        log.info("[RBAC] 创建角色: {}", code);
        return toView(roleMapper.selectById(role.getId()), List.of(), 0L);
    }

    /** 改名称与启停；内置 ADMIN 不允许修改 */
    @Transactional
    public RoleView update(Long id, UpdateRoleRequest request) {
        SysRole role = requireRole(id);
        ensureAdminNotEditable(role);
        validateName(request.name());

        role.setName(request.name().trim());
        role.setStatus(request.status());
        roleMapper.updateById(role);
        log.info("[RBAC] 更新角色: {} status={}", role.getCode(), request.status());
        return toView(role, loadPermissionIds(id), countUsersOfRole(id));
    }

    /** 停用（DELETE 的语义是软删：status=0）；内置角色不可删、在用角色不可删 */
    @Transactional
    public RoleView disable(Long id) {
        SysRole role = requireRole(id);
        if (role.getBuiltin() != null && role.getBuiltin() == 1) {
            throw new ClientException("内置角色不允许删除");
        }
        long users = countUsersOfRole(id);
        if (users > 0) {
            throw new ClientException("该角色下还有用户，不能删除");
        }
        role.setStatus(0);
        roleMapper.updateById(role);
        log.info("[RBAC] 停用角色: {}", role.getCode());
        return toView(role, loadPermissionIds(id), 0L);
    }

    /** 授权权限点（整体替换，先删后插）；内置 ADMIN 不允许修改；permissionIds 必须真实存在 */
    @Transactional
    public RoleView assignPermissions(Long id, PermissionIdsRequest request) {
        SysRole role = requireRole(id);
        ensureAdminNotEditable(role);
        Set<Long> permissionIds = new LinkedHashSet<>();
        if (request.permissionIds() != null) {
            permissionIds.addAll(request.permissionIds());
        }
        if (!permissionIds.isEmpty()) {
            List<SysPermission> found = permissionMapper.selectByIds(permissionIds);
            if (found.size() != permissionIds.size()) {
                Set<Long> known = new HashSet<>();
                found.forEach(p -> known.add(p.getId()));
                List<Long> missing = new ArrayList<>();
                for (Long pid : permissionIds) {
                    if (!known.contains(pid)) {
                        missing.add(pid);
                    }
                }
                throw new ClientException("权限点不存在: id=" + missing);
            }
        }
        rolePermissionMapper.delete(new LambdaQueryWrapper<SysRolePermission>()
                .eq(SysRolePermission::getRoleId, id));
        for (Long permissionId : permissionIds) {
            SysRolePermission rp = new SysRolePermission();
            rp.setRoleId(id);
            rp.setPermissionId(permissionId);
            rolePermissionMapper.insert(rp);
        }
        log.info("[RBAC] 角色授权: {} (权限点 {} 个)", role.getCode(), permissionIds.size());
        return toView(role, List.copyOf(permissionIds), countUsersOfRole(id));
    }

    // ===== 内部 =====

    private SysRole requireRole(Long id) {
        SysRole role = roleMapper.selectById(id);
        if (role == null) {
            throw new ResourceNotFoundException("角色不存在: id=" + id);
        }
        return role;
    }

    private void ensureAdminNotEditable(SysRole role) {
        if (role.getBuiltin() != null && role.getBuiltin() == 1 && ADMIN_CODE.equals(role.getCode())) {
            throw new ClientException("内置 ADMIN 角色不允许修改");
        }
    }

    private void validateName(String name) {
        if (name == null || name.isBlank() || name.trim().length() > 128) {
            throw new ClientException("角色名称必须为 1~128 个字符");
        }
    }

    /** 角色下的权限点 ID（一条查询） */
    private List<Long> loadPermissionIds(Long roleId) {
        return rolePermissionMapper.selectList(new LambdaQueryWrapper<SysRolePermission>()
                        .eq(SysRolePermission::getRoleId, roleId))
                .stream().map(SysRolePermission::getPermissionId).toList();
    }

    /** 角色下的用户数（删除/在用检查；selectCount 一条查询） */
    private long countUsersOfRole(Long roleId) {
        Long count = userRoleMapper.selectCount(
                new LambdaQueryWrapper<SysUserRole>().eq(SysUserRole::getRoleId, roleId));
        if (count == null) {
            return 0L;
        }
        return count;
    }

    private RoleView toView(SysRole role, List<Long> permissionIds, long userCount) {
        return new RoleView(role.getId(), role.getCode(), role.getName(), role.getBuiltin(),
                role.getStatus(), List.copyOf(permissionIds), userCount);
    }
}
