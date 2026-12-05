package com.jjx.customer.platform.auth.service;

import static com.jjx.customer.platform.auth.RbacMapperTestSupport.initTableInfo;
import static com.jjx.customer.platform.auth.RbacMapperTestSupport.renderParams;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.jjx.customer.platform.auth.mapper.SysUserMapper;
import com.jjx.customer.platform.auth.model.dto.LoginPrefill;
import com.jjx.customer.platform.auth.model.entity.SysUser;
import com.jjx.customer.platform.auth.properties.AuthProperties;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * LoginPrefillService 单测（mock Mapper）：开启预填且密码仍是当前密码时下发；未开启 / 未配置 / 密码已改 /
 * 账号不存在或停用 / 查库出错时不下发；核对结论通过后复用、没通过时很快重查，配置变了要重新核对。
 */
class LoginPrefillServiceTest {

    private SysUserMapper userMapper;
    private PasswordEncoder encoder;
    private AuthProperties props;
    private LoginPrefillService service;

    /** 库里那个普通用户；null = 账号不存在 */
    private SysUser stored;
    private RuntimeException dbFailure;

    @BeforeEach
    void setUp() {
        initTableInfo(SysUser.class);
        // 强度调到 4：单测要反复核对，默认强度 10 每次都要等上百毫秒
        encoder = new BCryptPasswordEncoder(4);
        userMapper = mock(SysUserMapper.class);
        props = new AuthProperties();
        props.setEnabled(true);
        props.setLoginPrefill(true);
        props.setUserUsername("user");
        props.setUserPassword("Test-User-Pass-1");
        stored = new SysUser();
        stored.setId(2L);
        stored.setUsername("user");
        stored.setStatus(1);
        stored.setPasswordHash(encoder.encode("Test-User-Pass-1"));
        dbFailure = null;

        // selectOne 走 wrapper 渲染参数后按用户名路由；dbFailure 非空时模拟查库出错
        when(userMapper.selectOne(any())).thenAnswer(inv -> {
            if (dbFailure != null) {
                throw dbFailure;
            }
            List<Object> values = new ArrayList<>(renderParams((AbstractWrapper<?, ?, ?>) inv.getArgument(0)));
            assertEquals(1, values.size(), "测试桩假设 wrapper 只有一个参数");
            SysUser found = null;
            if (stored != null && stored.getUsername().equals(String.valueOf(values.get(0)))) {
                found = stored;
            }
            return found;
        });
        service = new LoginPrefillService(props, userMapper, encoder);
    }

    @Test
    void 开启预填且密码仍是当前密码时下发账号密码() {
        Optional<LoginPrefill> prefill = service.current();

        assertTrue(prefill.isPresent(), "密码与库里一致时应下发");
        assertEquals("user", prefill.get().username());
        assertEquals("Test-User-Pass-1", prefill.get().password());
    }

    @Test
    void 未开启预填时不下发也不查库() {
        props.setLoginPrefill(false);

        assertTrue(service.current().isEmpty());
        verify(userMapper, never()).selectOne(any());
    }

    @Test
    void 鉴权未开启时不下发也不查库() {
        props.setEnabled(false);

        assertTrue(service.current().isEmpty());
        verify(userMapper, never()).selectOne(any());
    }

    @Test
    void 未配置普通用户密码时不下发() {
        props.setUserPassword(" ");

        assertTrue(service.current().isEmpty());
        verify(userMapper, never()).selectOne(any());
    }

    @Test
    void 系统管理里改过密码后不再下发() {
        stored.setPasswordHash(encoder.encode("Changed-In-System-2"));

        assertTrue(service.current().isEmpty(), "配置里的旧密码已经不是当前密码，不能继续下发");
    }

    @Test
    void 账号不存在时不下发() {
        stored = null;

        assertTrue(service.current().isEmpty());
    }

    @Test
    void 账号已停用时不下发() {
        stored.setStatus(0);

        assertTrue(service.current().isEmpty());
    }

    @Test
    void 核对通过后一段时间内不再查库() {
        service.current();
        service.current();

        verify(userMapper, times(1)).selectOne(any());
    }

    @Test
    void 核对没通过时不长期沿用结论() {
        // retryAfterMillis 调成负数 = 每次都重查，不用在测试里等
        service.retryAfterMillis = -1;
        stored = null;
        assertTrue(service.current().isEmpty());

        // 启动瞬间账号建好了：下一次请求就要能下发
        stored = new SysUser();
        stored.setUsername("user");
        stored.setStatus(1);
        stored.setPasswordHash(encoder.encode("Test-User-Pass-1"));
        assertTrue(service.current().isPresent());
        verify(userMapper, times(2)).selectOne(any());
    }

    @Test
    void 查库出错时不下发也不抛异常() {
        service.retryAfterMillis = -1;
        dbFailure = new RuntimeException("connection refused");

        assertTrue(service.current().isEmpty(), "查不了库就不下发，但 bootstrap 本身不能失败");

        dbFailure = null;
        assertTrue(service.current().isPresent(), "库恢复后自动恢复下发");
    }

    @Test
    void 配置换了密码后即使结论还在有效期也要重新核对() {
        assertTrue(service.current().isPresent());

        props.setUserPassword("Another-Pass-2");
        Optional<LoginPrefill> second = service.current();

        assertFalse(second.isPresent(), "新密码和库里的不一致：不能沿用旧密码的通过结论");
        verify(userMapper, times(2)).selectOne(any());
    }
}
