package com.jjx.customer.platform.auth.properties;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 平台鉴权配置（prefix {@code rag.auth}）。
 *
 * <p>默认 {@code enabled=false}（本地免登，token 过滤器自动注入 local-admin principal）；
 * 生产通过环境变量 {@code RAG_AUTH_ENABLED=true} + {@code RAG_AUTH_JWT_SECRET} 开启。
 * 密码一律走环境变量注入，配置文件与代码里绝不落真实密码。</p>
 *
 * <p>2026-12-03 RBAC 改造：账号已入库（sa_user，BCrypt 哈希），{@code admin-*} / {@code user-*}
 * 四个字段只在 InitialAccountSeeder 第一次建内置账号（sa_user 为空）时用一次——环境变量只在那一刻生效，
 * 之后的密码修改走接口，这里的明文配置不再参与登录。</p>
 */
@Data
@Component
@ConfigurationProperties(prefix = "rag.auth")
public class AuthProperties {

    /** 鉴权总开关：false 时所有请求免登（注入 local-admin） */
    private boolean enabled = false;

    /** HS256 签名密钥；为空时进程内随机生成（重启后旧 token 全部失效），生产必须固定 */
    private String jwtSecret = "";

    /** 签发 token 的有效期（分钟），默认 12 小时 */
    private int tokenTtlMinutes = 720;

    /** 管理员账号用户名（仅 InitialAccountSeeder 首次建账号时使用） */
    private String adminUsername = "admin";

    /** 管理员账号密码（环境变量注入，仅 InitialAccountSeeder 首次建账号时使用；为空 = 不创建该账号） */
    private String adminPassword = "";

    /** 普通用户账号用户名（仅 InitialAccountSeeder 首次建账号时使用） */
    private String userUsername = "user";

    /** 普通用户账号密码（环境变量注入，仅 InitialAccountSeeder 首次建账号时使用；为空 = 不创建该账号） */
    private String userPassword = "";

    /**
     * 登录页默认填写普通用户账号密码：true 时公开接口 {@code /system/bootstrap} 带上上面这组普通用户的账号密码
     * （见 LoginPrefillService）。能打开登录页的人都能看到，只适合内部 / 演示环境，默认关闭。
     */
    private boolean loginPrefill = false;
}
