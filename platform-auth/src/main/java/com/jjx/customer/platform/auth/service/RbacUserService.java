package com.jjx.customer.platform.auth.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.jjx.customer.platform.auth.mapper.SysRoleMapper;
import com.jjx.customer.platform.auth.mapper.SysUserMapper;
import com.jjx.customer.platform.auth.mapper.SysUserRoleMapper;
import com.jjx.customer.platform.auth.model.dto.RoleRef;
import com.jjx.customer.platform.auth.model.dto.CreateUserRequest;
import com.jjx.customer.platform.auth.model.dto.UpdateUserRequest;
import com.jjx.customer.platform.auth.model.dto.UserView;
import com.jjx.customer.platform.auth.model.entity.SysRole;
import com.jjx.customer.platform.auth.model.entity.SysUser;
import com.jjx.customer.platform.auth.model.entity.SysUserRole;
import com.jjx.customer.platform.common.auth.AuthPrincipal;
import com.jjx.customer.platform.common.auth.CurrentUserHolder;
import com.jjx.customer.platform.common.exception.ClientException;
import com.jjx.customer.platform.common.exception.ResourceNotFoundException;
import java.nio.charset.StandardCharsets;
import java.time.format.DateTimeFormatter;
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
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 用户管理业务（/system/users 接口的后端，端点划分照参考项目 finance-auth 的
 * UserAdminController）：分页/详情、创建、改名与启停、分配角色、重置密码、停用。
 *
 * <p>保护规则（违反返回 400）：不能停用自己；不能去掉自己的 ADMIN 角色；系统里必须始终留有
 * 至少一个「启用且带 ADMIN 角色」的用户。当前登录人是 local-admin（鉴权关闭的免登身份，
 * userId 非 DB 主键）时前两条的「自己」判断自然不命中，第三条照常生效。
 * 用户名撞库的并发窗口 {@link DuplicateKeyException} 不捕获、原样抛出，由全局异常处理器转 409。
 * Mapper 接口不写注解 SQL：join 统计拆成两条普通查询（角色关联行 → 用户行 in(id) + status 计数）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RbacUserService {

    private static final Pattern USERNAME_PATTERN = Pattern.compile("^[a-zA-Z0-9_.-]{2,64}$");
    private static final int PASSWORD_MIN_CHARS = 6;
    /** bcrypt 算法只取前 72 字节，超长部分会被静默截断，必须在入口拒绝 */
    private static final int PASSWORD_MAX_BYTES = 72;

    private static final DateTimeFormatter ISO_LOCAL = DateTimeFormatter.ISO_LOCAL_DATE_TIME;

    private final SysUserMapper userMapper;
    private final SysRoleMapper roleMapper;
    private final SysUserRoleMapper userRoleMapper;
    private final PasswordEncoder passwordEncoder;

    // ===== 查询 =====

    public Map<String, Object> page(String keyword, int page, int size) {
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(size, 1), 100);
        // count 用无 orderBy 的干净 wrapper（MP selectCount 会保留 ORDER BY，PG 下 COUNT(*) ... ORDER BY 报错）
        Long total = userMapper.selectCount(buildPageWrapper(keyword));

        List<SysUser> users = userMapper.selectList(buildPageWrapper(keyword)
                .orderByAsc(SysUser::getId)
                .last("LIMIT " + safeSize + " OFFSET " + (long) (safePage - 1) * safeSize));
        Map<Long, List<RoleRef>> rolesByUser = loadRolesByUserIds(
                users.stream().map(SysUser::getId).toList());

        List<UserView> records = new ArrayList<>();
        for (SysUser user : users) {
            records.add(toView(user, rolesByUser.getOrDefault(user.getId(), List.of())));
        }
        Map<String, Object> body = new HashMap<>();
        long safeTotal = 0L;
        if (total != null) {
            safeTotal = total;
        }
        body.put("total", safeTotal);
        body.put("page", safePage);
        body.put("size", safeSize);
        body.put("records", records);
        return body;
    }

    public UserView get(Long id) {
        return toView(requireUser(id), loadRolesByUserIds(List.of(id)).getOrDefault(id, List.of()));
    }

    /** 分页过滤条件（keyword → username/real_name LIKE）：count 与列表各建一次独立 wrapper，count 侧不能带排序 */
    private LambdaQueryWrapper<SysUser> buildPageWrapper(String keyword) {
        LambdaQueryWrapper<SysUser> wrapper = new LambdaQueryWrapper<>();
        if (keyword != null && !keyword.isBlank()) {
            String like = keyword.trim();
            wrapper.and(w -> w.like(SysUser::getUsername, like).or().like(SysUser::getRealName, like));
        }
        return wrapper;
    }

    // ===== 写操作 =====

    @Transactional
    public UserView create(CreateUserRequest request) {
        String username = "";
        if (request.username() != null) {
            username = request.username().trim();
        }
        if (!USERNAME_PATTERN.matcher(username).matches()) {
            throw new ClientException("用户名只能包含字母、数字、下划线、点和连字符，长度 2~64");
        }
        Long taken = userMapper.selectCount(new LambdaQueryWrapper<SysUser>().eq(SysUser::getUsername, username));
        if (taken != null && taken > 0) {
            throw new ClientException("用户名已存在: " + username);
        }
        validateRealName(request.realName());
        validatePassword(request.password());
        List<SysRole> roles = requireRoles(request.roleIds());

        SysUser user = new SysUser();
        user.setUsername(username);
        user.setPasswordHash(passwordEncoder.encode(request.password()));
        user.setRealName(request.realName().trim());
        user.setStatus(1);
        userMapper.insert(user);
        replaceRoles(user.getId(), roles);
        log.info("[RBAC] 创建用户: {} (角色 {})", username, request.roleIds());
        return toView(userMapper.selectById(user.getId()), toRoleRefs(roles));
    }

    /** 改真实姓名与启用状态；停用走保护规则（不能停用自己 / 最后一个可用管理员） */
    @Transactional
    public UserView update(Long id, UpdateUserRequest request) {
        SysUser user = requireUser(id);
        validateRealName(request.realName());
        boolean disabling = request.status() != null && request.status() != 1;
        if (disabling) {
            ensureNotSelf(id);
            if (hasRole(id, "ADMIN") && isEnabled(user)) {
                ensureSomeOtherEnabledAdmin(id);
            }
        }
        if (request.realName() != null) {
            user.setRealName(request.realName().trim());
        }
        if (request.status() != null) {
            user.setStatus(request.status());
        }
        userMapper.updateById(user);
        log.info("[RBAC] 更新用户 id={} status={}", id, request.status());
        return toView(user, loadRolesByUserIds(List.of(id)).getOrDefault(id, List.of()));
    }

    /** 分配角色（整体替换）；自己不能被去掉 ADMIN，降级最后一个可用管理员也要拦 */
    @Transactional
    public UserView assignRoles(Long id, List<Long> roleIds) {
        SysUser user = requireUser(id);
        List<SysRole> roles = requireRoles(roleIds);

        Long selfId = currentDbUserId();
        boolean hadAdmin = hasRole(id, "ADMIN");
        boolean newHasAdmin = hasRole(roles, "ADMIN");
        if (selfId != null && selfId.equals(id) && hadAdmin && !newHasAdmin) {
            throw new ClientException("不能去掉自己的 ADMIN 角色");
        }
        if (hadAdmin && !newHasAdmin && isEnabled(user)) {
            ensureSomeOtherEnabledAdmin(id);
        }

        replaceRoles(id, roles);
        log.info("[RBAC] 调整用户角色: id={} -> {}", id, roleIds);
        return toView(user, toRoleRefs(roles));
    }

    /** 管理员重置他人密码 */
    @Transactional
    public void resetPassword(Long id, String newPassword) {
        SysUser user = requireUser(id);
        validatePassword(newPassword);
        user.setPasswordHash(passwordEncoder.encode(newPassword));
        userMapper.updateById(user);
        log.info("[RBAC] 重置用户密码: id={}", id);
    }

    /** 停用（DELETE 的语义是软删：status=0，保留登录审计数据）；走保护规则 */
    @Transactional
    public UserView disable(Long id) {
        SysUser user = requireUser(id);
        ensureNotSelf(id);
        if (hasRole(id, "ADMIN") && isEnabled(user)) {
            ensureSomeOtherEnabledAdmin(id);
        }
        user.setStatus(0);
        userMapper.updateById(user);
        log.info("[RBAC] 停用用户: id={}", id);
        return toView(user, loadRolesByUserIds(List.of(id)).getOrDefault(id, List.of()));
    }

    /** 自己改密码：先验旧密码（与登录同一套哈希比对）；免登身份（local-admin 等非 DB 主键）不支持 */
    @Transactional
    public void changeOwnPasswordByPrincipal(AuthPrincipal principal,
                                             String oldPassword, String newPassword) {
        Long userId;
        try {
            userId = Long.valueOf(principal.userId());
        } catch (NumberFormatException e) {
            throw new ClientException("当前登录身份不支持修改密码");
        }
        SysUser user = userMapper.selectById(userId);
        if (user == null) {
            throw new ClientException("当前登录身份不支持修改密码");
        }
        if (oldPassword == null || !passwordEncoder.matches(oldPassword, user.getPasswordHash())) {
            throw new ClientException("原密码不正确");
        }
        validatePassword(newPassword);
        user.setPasswordHash(passwordEncoder.encode(newPassword));
        userMapper.updateById(user);
        log.info("[RBAC] 用户修改了自己的密码: id={}", userId);
    }

    // ===== 内部 =====

    private SysUser requireUser(Long id) {
        SysUser user = userMapper.selectById(id);
        if (user == null) {
            throw new ResourceNotFoundException("用户不存在: id=" + id);
        }
        return user;
    }

    private boolean isEnabled(SysUser user) {
        return user.getStatus() != null && user.getStatus() == 1;
    }

    private void validateRealName(String realName) {
        if (realName != null && (realName.isBlank() || realName.trim().length() > 64)) {
            throw new ClientException("真实姓名必须为 1~64 个字符");
        }
    }

    private void validatePassword(String password) {
        if (password == null) {
            throw new ClientException("密码必须为 6~72 个字符");
        }
        if (password.length() < PASSWORD_MIN_CHARS) {
            throw new ClientException("密码必须为 6~72 个字符");
        }
        if (password.getBytes(StandardCharsets.UTF_8).length > PASSWORD_MAX_BYTES) {
            throw new ClientException("密码过长（UTF-8 编码不能超过 72 字节）");
        }
    }

    /** 角色 ID 必须全部存在；返回对应角色行 */
    private List<SysRole> requireRoles(List<Long> roleIds) {
        Set<Long> distinct = new LinkedHashSet<>();
        if (roleIds != null) {
            distinct.addAll(roleIds);
        }
        if (distinct.isEmpty()) {
            throw new ClientException("至少需要分配一个角色");
        }
        List<SysRole> roles = roleMapper.selectByIds(distinct);
        if (roles.size() != distinct.size()) {
            Set<Long> found = new HashSet<>();
            roles.forEach(r -> found.add(r.getId()));
            List<Long> missing = new ArrayList<>();
            for (Long id : distinct) {
                if (!found.contains(id)) {
                    missing.add(id);
                }
            }
            throw new ClientException("角色不存在: id=" + missing);
        }
        return roles;
    }

    /** 整体替换用户的角色（先删后插，调用方在事务内） */
    private void replaceRoles(Long userId, List<SysRole> roles) {
        userRoleMapper.delete(new LambdaQueryWrapper<SysUserRole>().eq(SysUserRole::getUserId, userId));
        for (SysRole role : roles) {
            SysUserRole ur = new SysUserRole();
            ur.setUserId(userId);
            ur.setRoleId(role.getId());
            userRoleMapper.insert(ur);
        }
    }

    /** 某用户当前的角色行（关联行 → 角色行 in(id)，两条查询） */
    private List<SysRole> rolesOf(Long userId) {
        List<Long> roleIds = userRoleMapper.selectList(
                        new LambdaQueryWrapper<SysUserRole>().eq(SysUserRole::getUserId, userId))
                .stream().map(SysUserRole::getRoleId).toList();
        if (roleIds.isEmpty()) {
            return List.of();
        }
        return roleMapper.selectByIds(roleIds);
    }

    private boolean hasRole(Long userId, String roleCode) {
        return hasRole(rolesOf(userId), roleCode);
    }

    private boolean hasRole(List<SysRole> roles, String roleCode) {
        for (SysRole role : roles) {
            if (roleCode.equals(role.getCode())) {
                return true;
            }
        }
        return false;
    }

    /** 不能停用 / 降级自己（local-admin 等免登身份非 DB 主键，判断自然不命中） */
    private void ensureNotSelf(Long targetId) {
        Long selfId = currentDbUserId();
        if (selfId != null && selfId.equals(targetId)) {
            throw new ClientException("不能停用自己");
        }
    }

    /**
     * 系统必须始终留有至少一个「启用且带 ADMIN 角色」的用户（排除当前操作对象后计数）。
     * 拆成两条普通查询：ADMIN 角色的关联 user_id 集合 → 用户表 in(id) + status=1 计数。
     */
    private void ensureSomeOtherEnabledAdmin(Long excludeUserId) {
        SysRole adminRole = roleMapper.selectOne(
                new LambdaQueryWrapper<SysRole>().eq(SysRole::getCode, "ADMIN"));
        if (adminRole == null) {
            // 无 ADMIN 角色本身是异常态（init.sql 种子保证存在），此处按规则放行由后续逻辑兜底
            return;
        }
        List<Long> adminUserIds = new ArrayList<>(userRoleMapper.selectList(
                        new LambdaQueryWrapper<SysUserRole>().eq(SysUserRole::getRoleId, adminRole.getId()))
                .stream().map(SysUserRole::getUserId).toList());
        adminUserIds.removeIf(excludeUserId::equals);
        if (adminUserIds.isEmpty()) {
            throw new ClientException("系统至少需要一个启用状态的 ADMIN 用户，不能停用或降级最后一个管理员");
        }
        Long enabled = userMapper.selectCount(new LambdaQueryWrapper<SysUser>()
                .in(SysUser::getId, adminUserIds).eq(SysUser::getStatus, 1));
        if (enabled == null || enabled == 0) {
            throw new ClientException("系统至少需要一个启用状态的 ADMIN 用户，不能停用或降级最后一个管理员");
        }
    }

    /** 当前登录人的 DB 用户 id；local-admin 等免登身份（非数字）返回 null，保护规则的「自己」判断跳过 */
    private Long currentDbUserId() {
        AuthPrincipal principal = CurrentUserHolder.get();
        if (principal == null || principal.userId() == null) {
            return null;
        }
        try {
            return Long.valueOf(principal.userId());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** 批量装配用户的角色引用（关联行 → 角色行 in(id) → 内存分组），避免逐用户查库 */
    private Map<Long, List<RoleRef>> loadRolesByUserIds(List<Long> userIds) {
        if (userIds.isEmpty()) {
            return Map.of();
        }
        List<SysUserRole> links = userRoleMapper.selectList(
                new LambdaQueryWrapper<SysUserRole>().in(SysUserRole::getUserId, userIds));
        if (links.isEmpty()) {
            return Map.of();
        }
        Set<Long> roleIds = new HashSet<>();
        links.forEach(l -> roleIds.add(l.getRoleId()));
        Map<Long, SysRole> roleById = new HashMap<>();
        roleMapper.selectByIds(roleIds).forEach(r -> roleById.put(r.getId(), r));

        Map<Long, List<RoleRef>> result = new HashMap<>();
        for (SysUserRole link : links) {
            SysRole role = roleById.get(link.getRoleId());
            if (role != null) {
                result.computeIfAbsent(link.getUserId(), k -> new ArrayList<>())
                        .add(new RoleRef(role.getId(), role.getCode(), role.getName()));
            }
        }
        return result;
    }

    private List<RoleRef> toRoleRefs(List<SysRole> roles) {
        List<RoleRef> refs = new ArrayList<>();
        for (SysRole role : roles) {
            refs.add(new RoleRef(role.getId(), role.getCode(), role.getName()));
        }
        return refs;
    }

    private UserView toView(SysUser user, List<RoleRef> roles) {
        String createdAt = "";
        if (user.getCreatedAt() != null) {
            createdAt = ISO_LOCAL.format(user.getCreatedAt());
        }
        String lastLoginAt = "";
        if (user.getLastLoginAt() != null) {
            lastLoginAt = ISO_LOCAL.format(user.getLastLoginAt());
        }
        String email = "";
        if (user.getEmail() != null) {
            email = user.getEmail();
        }
        String phone = "";
        if (user.getPhone() != null) {
            phone = user.getPhone();
        }
        return new UserView(user.getId(), user.getUsername(), user.getRealName(),
                email, phone, user.getStatus(), roles, createdAt, lastLoginAt);
    }
}
