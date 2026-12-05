package com.jjx.customer.platform.auth.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.jjx.customer.platform.auth.mapper.SysRoleMapper;
import com.jjx.customer.platform.auth.mapper.SysUserMapper;
import com.jjx.customer.platform.auth.mapper.SysUserRoleMapper;
import com.jjx.customer.platform.auth.model.entity.SysRole;
import com.jjx.customer.platform.auth.model.entity.SysUser;
import com.jjx.customer.platform.auth.model.entity.SysUserRole;
import com.jjx.customer.platform.auth.properties.AuthProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 初始账号播种（幂等，启动时执行）：仅当 sys_user 为空（首次部署）时，用
 * {@code rag.auth.admin-*} / {@code rag.auth.user-*} 配置创建 admin（ADMIN）/ user（USER）
 * 两个初始账号（密码 BCrypt 入库，挂对应的内置角色；用户名或密码为空 = 不启用该账号，
 * 跳过并 warn）。
 *
 * <p>权限点目录、内置角色与角色授权的种子不在这里——它们由 init.sql 每次启动维护；
 * 初始账号不写进 SQL（密码来自环境变量、需要算 BCrypt）。环境变量只在第一次建账号时生效，
 * 之后的密码修改走接口，配置里的明文不再参与登录。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class InitialAccountSeeder implements ApplicationRunner {

    private final SysUserMapper userMapper;
    private final SysRoleMapper roleMapper;
    private final SysUserRoleMapper userRoleMapper;
    private final PasswordEncoder passwordEncoder;
    private final AuthProperties authProperties;

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        Long count = userMapper.selectCount(null);
        if (count != null && count > 0) {
            return;
        }
        seedUser(authProperties.getAdminUsername(), authProperties.getAdminPassword(),
                "管理员", "ADMIN");
        seedUser(authProperties.getUserUsername(), authProperties.getUserPassword(),
                "普通用户", "USER");
    }

    /** 建一个初始账号并挂内置角色；用户名或密码为空跳过（该账号视为未启用） */
    private void seedUser(String username, String rawPassword, String realName, String roleCode) {
        if (username == null || username.isBlank() || rawPassword == null || rawPassword.isBlank()) {
            log.warn("[RBAC] 初始账号 {} 未配置用户名或密码（rag.auth.*-username / *-password），跳过创建", roleCode);
            return;
        }
        SysRole role = roleMapper.selectOne(new LambdaQueryWrapper<SysRole>().eq(SysRole::getCode, roleCode));
        if (role == null) {
            // init.sql 种子保证 ADMIN/USER 存在；走到这里说明种子未执行，防御性跳过
            log.warn("[RBAC] 内置角色 {} 不存在（init.sql 种子未执行？），跳过账号 {} 创建", roleCode, username);
            return;
        }
        SysUser user = new SysUser();
        user.setUsername(username.trim());
        user.setPasswordHash(passwordEncoder.encode(rawPassword));
        user.setRealName(realName);
        user.setStatus(1);
        userMapper.insert(user);

        SysUserRole ur = new SysUserRole();
        ur.setUserId(user.getId());
        ur.setRoleId(role.getId());
        userRoleMapper.insert(ur);
        log.info("[RBAC] 已创建初始账号: {} ({})", username, roleCode);
    }
}
