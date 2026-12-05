package com.jjx.securitytest;

import com.jjx.customer.platform.common.auth.CurrentUserHolder;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 安全切片的探针控制器：映射三条真实路径（公开 / 链接 / 控制台），用来看过滤链与方法级
 * @PreAuthorize 的真实行为。/console/overview 的响应带 CurrentUserHolder 里的身份，
 * 供免登注入断言使用。放在 com.jjx.customer.platform 包之外，避免被守护测试扫到。
 */
@RestController
public class ProbeController {

    @GetMapping("/ping/health")
    public Map<String, Object> health() {
        return Map.of("status", "UP");
    }

    @GetMapping("/observe/links")
    @PreAuthorize("hasAuthority('observe:link:view')")
    public Map<String, Object> links() {
        return Map.of("traceUrl", "http://observe.example/web/traces");
    }

    @GetMapping("/console/overview")
    @PreAuthorize("hasAuthority('observe:console:view')")
    public Map<String, Object> overview() {
        com.jjx.customer.platform.common.auth.AuthPrincipal principal = CurrentUserHolder.get();
        String userId = "";
        if (principal != null) {
            userId = principal.userId();
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("currentUserId", userId);
        return body;
    }
}
