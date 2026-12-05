package com.jjx.customer.platform.auth.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.jjx.customer.platform.auth.mapper.SysRoleMapper;
import com.jjx.customer.platform.auth.mapper.SysUserMapper;
import com.jjx.customer.platform.auth.model.entity.SysRole;
import com.jjx.customer.platform.auth.model.entity.SysUser;
import com.jjx.customer.platform.common.auth.RbacSubjectDirectory;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * {@link RbacSubjectDirectory} 的 auth 侧实现：直接读 sys_role / sys_user（MyBatis-Plus
 * Wrapper，零注解 SQL）。供 platform-ingestion 的文档 ACL 解析角色 id、回显主体名——
 * ingestion 只依赖 common 里的接口，不反向依赖 auth 模块。
 */
@Service
@RequiredArgsConstructor
public class RbacSubjectDirectoryImpl implements RbacSubjectDirectory {

    private final SysRoleMapper roleMapper;
    private final SysUserMapper userMapper;

    @Override
    public List<RoleSubject> listEnabledRoles() {
        List<RoleSubject> result = new ArrayList<>();
        for (SysRole role : roleMapper.selectList(new LambdaQueryWrapper<SysRole>()
                .eq(SysRole::getStatus, 1)
                .orderByAsc(SysRole::getId))) {
            result.add(new RoleSubject(String.valueOf(role.getId()), role.getCode(), role.getName()));
        }
        return result;
    }

    @Override
    public List<UserSubject> listEnabledUsers() {
        List<UserSubject> result = new ArrayList<>();
        for (SysUser user : userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getStatus, 1)
                .orderByAsc(SysUser::getId))) {
            result.add(new UserSubject(String.valueOf(user.getId()), user.getUsername(), user.getRealName()));
        }
        return result;
    }

    @Override
    public Set<String> roleIdsByCodes(Collection<String> roleCodes) {
        if (roleCodes == null || roleCodes.isEmpty()) {
            return Set.of();
        }
        Set<String> ids = new java.util.HashSet<>();
        for (SysRole role : roleMapper.selectList(new LambdaQueryWrapper<SysRole>()
                .eq(SysRole::getStatus, 1)
                .in(SysRole::getCode, roleCodes))) {
            ids.add(String.valueOf(role.getId()));
        }
        return ids;
    }

    @Override
    public Map<String, String> roleNamesByIds(Collection<String> roleIds) {
        List<Long> longIds = numericIds(roleIds);
        if (longIds.isEmpty()) {
            return Map.of();
        }
        Map<String, String> names = new LinkedHashMap<>();
        for (SysRole role : roleMapper.selectByIds(longIds)) {
            String name = role.getName();
            if (name == null || name.isBlank()) {
                name = role.getCode();
            }
            names.put(String.valueOf(role.getId()), name);
        }
        return names;
    }

    @Override
    public Map<String, String> userDisplayNamesByIds(Collection<String> userIds) {
        List<Long> longIds = numericIds(userIds);
        if (longIds.isEmpty()) {
            return Map.of();
        }
        Map<String, String> names = new LinkedHashMap<>();
        for (SysUser user : userMapper.selectByIds(longIds)) {
            String display = user.getRealName();
            if (display == null || display.isBlank()) {
                display = user.getUsername();
            }
            names.put(String.valueOf(user.getId()), display);
        }
        return names;
    }

    /** ACL 存的是主键字符串；脏值（非数字）不在主键域内，静默跳过 */
    private static List<Long> numericIds(Collection<String> ids) {
        List<Long> longIds = new ArrayList<>();
        if (ids == null || ids.isEmpty()) {
            return longIds;
        }
        for (String id : ids) {
            if (id == null) {
                continue;
            }
            String trimmed = id.trim();
            if (!isNumeric(trimmed)) {
                continue;
            }
            longIds.add(Long.parseLong(trimmed));
        }
        return longIds;
    }

    private static boolean isNumeric(String value) {
        if (value.isEmpty()) {
            return false;
        }
        return value.chars().allMatch(Character::isDigit);
    }
}
