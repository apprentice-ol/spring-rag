package com.jjx.customer.platform.auth.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.jjx.customer.platform.auth.mapper.SysUserMapper;
import com.jjx.customer.platform.auth.model.dto.LoginPrefill;
import com.jjx.customer.platform.auth.model.entity.SysUser;
import com.jjx.customer.platform.auth.properties.AuthProperties;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

/**
 * 登录页默认填写的普通用户账号密码。
 *
 * <p>{@code rag.auth.login-prefill=true} 时，公开接口 {@code /system/bootstrap} 带上
 * {@code rag.auth.user-username} / {@code user-password}，前端登录页据此默认填写。能打开登录页的人
 * 都拿得到这组凭据，所以只适合内部 / 演示环境，默认关闭。</p>
 *
 * <p>环境变量里的密码只在首次建账号时用一次，之后在系统管理里改密码它不会跟着变。所以下发之前先和库里的
 * 当前密码核对：密码改过、账号停用或查库出错时都不下发，登录页恢复为空，由使用者自己输入。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LoginPrefillService {

    private final AuthProperties authProperties;
    private final SysUserMapper userMapper;
    private final PasswordEncoder passwordEncoder;

    /** 核对通过后多久之内直接复用结论（登录页每次打开都会请求 bootstrap，次次重算 BCrypt 太浪费）；包级可见，测试里调短 */
    long reuseAfterMillis = 60_000;

    /** 核对没通过时多久之后重查；包级可见，测试里调短 */
    long retryAfterMillis = 5_000;

    private volatile Checked cached;

    /** 上一次核对过的账号密码；配置变了要重新核对，不能沿用旧结论 */
    private record Checked(String username, String password, boolean usable, long checkedAt) {
    }

    /** 没开启预填、没配置普通用户密码，或这个密码已经不是库里的当前密码时返回空 */
    public Optional<LoginPrefill> current() {
        if (!authProperties.isEnabled() || !authProperties.isLoginPrefill()) {
            return Optional.empty();
        }
        String username = authProperties.getUserUsername();
        String password = authProperties.getUserPassword();
        if (username == null || username.isBlank() || password == null || password.isBlank()) {
            return Optional.empty();
        }
        Checked checked = cached;
        long now = System.currentTimeMillis();
        // 核对没通过的结论留不久：启动瞬间账号可能还没建好，不能让登录页空上一分钟
        long validFor = retryAfterMillis;
        if (checked != null && checked.usable()) {
            validFor = reuseAfterMillis;
        }
        if (checked == null || now - checked.checkedAt() >= validFor
                || !checked.username().equals(username) || !checked.password().equals(password)) {
            SysUser user = null;
            try {
                user = userMapper.selectOne(new LambdaQueryWrapper<SysUser>().eq(SysUser::getUsername, username));
            } catch (RuntimeException e) {
                // bootstrap 是登录页的第一个请求，不能因为预填核对不了就整页打不开
                log.warn("[RBAC] 登录预填核对普通用户密码时查库失败，本次不下发: {}", e.getMessage());
            }
            boolean usable = user != null && user.getStatus() != null && user.getStatus() == 1
                    && user.getPasswordHash() != null
                    && passwordEncoder.matches(password, user.getPasswordHash());
            checked = new Checked(username, password, usable, now);
            cached = checked;
        }
        if (!checked.usable()) {
            return Optional.empty();
        }
        return Optional.of(new LoginPrefill(username, password));
    }
}
