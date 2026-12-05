package com.jjx.securitytest;

import org.springframework.boot.SpringBootConfiguration;
import org.springframework.context.annotation.ComponentScan;

/**
 * 安全集成测试切片的专用启动配置：放在 com.jjx.customer.platform 包之外，避免业务组件被
 * 组件扫描 / 控制器守护测试误扫；控制器由各测试类的 @WebMvcTest(controllers = ...) 显式指定。
 */
@SpringBootConfiguration(proxyBeanMethods = false)
@ComponentScan("com.jjx.securitytest")
public class SecurityTestBootstrap {
}
