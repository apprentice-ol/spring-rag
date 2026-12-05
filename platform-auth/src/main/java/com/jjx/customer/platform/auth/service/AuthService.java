package com.jjx.customer.platform.auth.service;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.jjx.customer.platform.auth.mapper.SysUserMapper;
import com.jjx.customer.platform.auth.model.dto.LoginRequest;
import com.jjx.customer.platform.auth.model.entity.SysUser;
import com.jjx.customer.platform.auth.properties.AuthProperties;
import com.jjx.customer.platform.common.auth.AuthPrincipal;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 认证服务（结构照参考项目 finance-auth 的 AuthService，去掉租户 / 刷新令牌 / 审计）：
 * 账号密码登录（BCrypt 比对 + 更新最近登录时间 + 装配权限快照 + 签发 JWT）。
 *
 * <p>登录失败统一抛 {@link BadCredentialsException}——含账号不存在 / 已停用，
 * 不向外泄露账号存在性；控制器把它转成 401「用户名或密码错误」。
 * 本项目响应约定不变：直接返回数据，不加 ApiResponse 包装。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AuthService {

    private final SysUserMapper userMapper;
    private final PasswordEncoder passwordEncoder;
    private final JwtTokenService jwtTokenService;
    private final PermissionService permissionService;
    private final AuthProperties authProperties;

    /**
     * 账号密码登录。
     *
     * @param request 用户名 + 明文密码
     * @return accessToken / tokenType / expiresIn（秒）/ 用户信息（id、username、realName、角色码、权限码）
     */
    public Map<String, Object> login(LoginRequest request) {
        String username = "";
        if (request.username() != null) {
            username = request.username().trim();
        }
        String password = "";
        if (request.password() != null) {
            password = request.password();
        }

        Wrapper<SysUser> queryWrapper = Wrappers.lambdaQuery(SysUser.class).eq(SysUser::getUsername, username);

        SysUser user = userMapper.selectOne(queryWrapper);

        boolean passwordMatch = passwordEncoder.matches(password, user.getPasswordHash());
        if (user.getStatus() == null || user.getStatus() != 1 || !passwordMatch) {
            log.info("用户名或密码错误");
            throw new BadCredentialsException("用户名或密码错误");
        }

        PermissionService.UserGrant grant = permissionService.getGrant(user.getId());
        if (grant == null) {
            log.info("用户名或密码错误");
            throw new BadCredentialsException("用户名或密码错误");
        }

        user.setLastLoginAt(LocalDateTime.now());
        userMapper.updateById(user);
        AuthPrincipal grantUser = grant.user();
        JwtTokenService.IssuedToken issued = jwtTokenService.issue(grantUser);

        Map<String, Object> userInfo = new LinkedHashMap<>();
        userInfo.put("id", Long.valueOf(grantUser.userId()));
        userInfo.put("username", grantUser.username());
        userInfo.put("realName", grantUser.displayName());
        userInfo.put("roles", List.of(grantUser.roles()));
        userInfo.put("permissions", List.of(grantUser.permissions()));

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("accessToken", issued.token());
        body.put("tokenType", "Bearer");
        body.put("expiresIn", (long) authProperties.getTokenTtlMinutes() * 60L);
        body.put("user", userInfo);
        log.info("[Auth] 登录成功: {}", username);
        return body;
    }

    /** 当前用户权限码数组（GET /auth/codes 用；免登身份取 principal 里现成的） */
    public List<String> codes(AuthPrincipal principal) {
        List<String> codes = new ArrayList<>();
        if (principal != null && principal.permissions() != null) {
            codes.addAll(principal.permissions());
        }
        return codes;
    }
}
