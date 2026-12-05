package com.jjx.customer.platform.web;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.jjx.customer.platform.auth.enums.PermissionTypeEnum;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.util.ClassUtils;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 接口权限守护测试（只有 platform-bootstrap 能看到全部模块的控制器，所以放这里）：
 * 1. 每个 @RestController 方法都必须有方法级或类级 @PreAuthorize（白名单：公开端点与
 *    Vben 登录契约端点）；
 * 2. @PreAuthorize 里出现的权限码必须存在于 init.sql 的 sys_permission 种子清单；
 * 3. 种子里每个 BUTTON 权限码，要么被某个 @PreAuthorize 引用，要么在「只用于数据范围判断」
 *    的白名单里——两个方向合起来保证注解与权限目录不漂移。
 */
class RoutePermissionGuardTest {

    private static final String SCAN_PACKAGE = "com.jjx.customer.platform";
    private static final String INIT_SQL_CLASSPATH = "/sql/init.sql";

    /** 整类公开、不加权限注解的控制器（登录探针与系统探测） */
    private static final Set<String> PUBLIC_CLASSES = Set.of(
            "SystemBootstrapController", "PingController");

    /** 登录即可 / 公开、不加权限注解的方法（类名.方法名）：Vben 登录契约端点 */
    private static final Set<String> PUBLIC_METHODS = Set.of(
            "AuthController.login", "AuthController.logout", "AuthController.changeOwnPassword",
            "AuthController.codes",
            "SystemController.userInfo", "SystemController.permissions",
            "MenuController.menus");

    /** 只做数据范围判断、不被任何接口注解引用的权限码（frontend 隐藏位与下一步数据隔离用） */
    private static final Set<String> DATA_SCOPE_ONLY_CODES = Set.of(
            "chat:conversation:list-all", "chat:conversation:manage-all",
            "knowledge:document:read-all", "agent:trace:list-own",
            // 预留：Agent 对照功能还没有后端端点，权限点先入目录
            "agent:compare:run");

    private static final Pattern AUTHORITY_PATTERN =
            Pattern.compile("has(?:Any)?Authority\\s*\\(([^)]*)\\)");

    // ==================== 守护 1：每个控制器方法都有 @PreAuthorize ====================

    @Test
    void 所有控制器方法都有方法级或类级PreAuthorize() throws Exception {
        List<String> missing = new ArrayList<>();
        for (Class<?> controller : scanControllers()) {
            // 路径只用于报错定位：类级映射可以没有（MenuController、SystemController 的方法各自带完整路径），
            // 但守护不能因此跳过整个类——否则这两个类以后新增端点漏了注解也发现不了
            RequestMapping classMapping =
                    AnnotatedElementUtils.findMergedAnnotation(controller, RequestMapping.class);
            String classPath = "";
            if (classMapping != null && classMapping.path().length > 0) {
                classPath = classMapping.path()[0];
            }
            boolean classAnnotated =
                    AnnotatedElementUtils.findMergedAnnotation(controller,
                            org.springframework.security.access.prepost.PreAuthorize.class) != null;
            for (Method method : controller.getDeclaredMethods()) {
                RequestMapping mapping = AnnotatedElementUtils.findMergedAnnotation(method, RequestMapping.class);
                if (mapping == null) {
                    continue;
                }
                if (classAnnotated || PUBLIC_CLASSES.contains(controller.getSimpleName())) {
                    continue;
                }
                if (PUBLIC_METHODS.contains(controller.getSimpleName() + "." + method.getName())) {
                    continue;
                }
                boolean methodAnnotated =
                        AnnotatedElementUtils.findMergedAnnotation(method,
                                org.springframework.security.access.prepost.PreAuthorize.class) != null;
                if (!methodAnnotated) {
                    String path = classPath;
                    if (mapping.path().length > 0) {
                        path = classPath + mapping.path()[0];
                    }
                    missing.add(controller.getSimpleName() + "." + method.getName() + " (" + path + ")");
                }
            }
        }
        assertTrue(missing.isEmpty(), "以下控制器方法缺少 @PreAuthorize（公开端点请加进白名单）："
                + String.join("；", missing));
    }

    // ==================== 守护 2：注解里的权限码必须在 sys_permission 种子里 ====================

    @Test
    void 注解里的权限码都在initSql种子清单里() throws Exception {
        Set<String> seeded = seededPermissionCodes();
        assertFalse(seeded.isEmpty(), "init.sql 里应能解析出 sys_permission 种子");

        Map<String, List<String>> unknown = new LinkedHashMap<>();
        for (Class<?> controller : scanControllers()) {
            collectExpressions(controller).forEach((where, expression) -> {
                for (String code : extractCodes(expression)) {
                    if (!seeded.contains(code)) {
                        unknown.computeIfAbsent(code, k -> new ArrayList<>()).add(where);
                    }
                }
            });
        }
        assertTrue(unknown.isEmpty(), "以下 @PreAuthorize 权限码不在 init.sql 的 sys_permission 种子里："
                + unknown);
    }

    // ==================== 守护 3：种子里的 BUTTON 码要么被引用要么在数据范围白名单 ====================

    @Test
    void 种子里的按钮权限码都被注解引用或在数据范围白名单() throws Exception {
        Map<String, String> codeToType = seededCodesWithType();
        Set<String> referenced = new HashSet<>();
        for (Class<?> controller : scanControllers()) {
            collectExpressions(controller).values().forEach(
                    expression -> referenced.addAll(extractCodes(expression)));
        }
        // 路径规则里也有引用（非控制器资源）：/mcp 的 observe:mcp:call 在 SecurityConfig 里
        referenced.add("observe:mcp:call");

        List<String> orphan = new ArrayList<>();
        for (Map.Entry<String, String> entry : codeToType.entrySet()) {
            if (!PermissionTypeEnum.BUTTON.getCode().equals(entry.getValue())) {
                continue;
            }
            if (referenced.contains(entry.getKey()) || DATA_SCOPE_ONLY_CODES.contains(entry.getKey())) {
                continue;
            }
            orphan.add(entry.getKey());
        }
        assertTrue(orphan.isEmpty(), "以下 BUTTON 权限码既没有被任何 @PreAuthorize 引用，"
                + "也不在数据范围白名单里（若只做数据层判断请加进 DATA_SCOPE_ONLY_CODES）："
                + String.join("、", orphan));
    }

    // ==================== 实现 ====================

    private List<Class<?>> scanControllers() throws Exception {
        ClassPathScanningCandidateComponentProvider scanner =
                new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(RestController.class));
        Set<BeanDefinition> candidates = scanner.findCandidateComponents(SCAN_PACKAGE);
        assertFalse(candidates.isEmpty(), "扫描 " + SCAN_PACKAGE + " 应至少找到一个 @RestController");
        List<Class<?>> controllers = new ArrayList<>();
        for (BeanDefinition candidate : candidates) {
            controllers.add(ClassUtils.resolveClassName(candidate.getBeanClassName(),
                    getClass().getClassLoader()));
        }
        return controllers;
    }

    /** 类级 + 方法级 @PreAuthorize 表达式：key = 类名.方法名（类级用 类名.<class>） */
    private Map<String, String> collectExpressions(Class<?> controller) {
        Map<String, String> expressions = new LinkedHashMap<>();
        org.springframework.security.access.prepost.PreAuthorize classAnnotation =
                AnnotatedElementUtils.findMergedAnnotation(controller,
                        org.springframework.security.access.prepost.PreAuthorize.class);
        if (classAnnotation != null) {
            expressions.put(controller.getSimpleName() + ".<class>", classAnnotation.value());
        }
        for (Method method : controller.getDeclaredMethods()) {
            org.springframework.security.access.prepost.PreAuthorize annotation =
                    AnnotatedElementUtils.findMergedAnnotation(method,
                            org.springframework.security.access.prepost.PreAuthorize.class);
            if (annotation != null) {
                expressions.put(controller.getSimpleName() + "." + method.getName(), annotation.value());
            }
        }
        return expressions;
    }

    /** 从 hasAuthority / hasAnyAuthority 表达式里提取权限码 */
    private List<String> extractCodes(String expression) {
        List<String> codes = new ArrayList<>();
        Matcher matcher = AUTHORITY_PATTERN.matcher(expression);
        while (matcher.find()) {
            for (String part : matcher.group(1).split(",")) {
                String code = part.trim().replace("'", "").replace("\"", "");
                if (!code.isEmpty()) {
                    codes.add(code);
                }
            }
        }
        return codes;
    }

    /** 解析 classpath 上 init.sql 的 sys_permission INSERT 种子：code → type */
    private Map<String, String> seededCodesWithType() throws Exception {
        String sql = readInitSql();
        Map<String, String> codeToType = new LinkedHashMap<>();
        int valuesIndex = sql.indexOf("INSERT INTO sys_permission");
        while (valuesIndex >= 0) {
            int conflictIndex = sql.indexOf("ON CONFLICT", valuesIndex);
            if (conflictIndex < 0) {
                break;
            }
            String block = sql.substring(valuesIndex, conflictIndex);
            // 每行形如 (100, 10, 'BUTTON', 'chat:chat:send', ...)：第 3 段是 type、第 4 段是 code
            Pattern rowPattern = Pattern.compile(
                    "\\((\\d+),\\s*(\\d+),\\s*'(\\w+)',\\s*'([a-zA-Z0-9_:-]+)'");
            Matcher rowMatcher = rowPattern.matcher(block);
            while (rowMatcher.find()) {
                codeToType.put(rowMatcher.group(4), rowMatcher.group(3));
            }
            valuesIndex = sql.indexOf("INSERT INTO sys_permission", conflictIndex);
        }
        return codeToType;
    }

    private Set<String> seededPermissionCodes() throws Exception {
        return seededCodesWithType().keySet();
    }

    private String readInitSql() throws Exception {
        try (InputStream in = getClass().getResourceAsStream(INIT_SQL_CLASSPATH)) {
            assertTrue(in != null, "classpath 上找不到 " + INIT_SQL_CLASSPATH);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
