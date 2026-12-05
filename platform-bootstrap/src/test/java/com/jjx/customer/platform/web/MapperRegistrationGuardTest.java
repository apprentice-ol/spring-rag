package com.jjx.customer.platform.web;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Mapper 注册守护测试（反方向守护，只有 platform-bootstrap 能看到全部模块的源码，所以放这里）：
 * {@code MapperPackageConventionTest}（platform-business）守的是「{@code *.mapper} 包里只能放
 * Mapper」，这里守<b>反方向</b>——「每个继承 {@code BaseMapper} 的 Mapper 接口必须声明在
 * {@code *.mapper} 包里」。
 *
 * <p><b>这条约定为什么必须守</b>：启动类上是 {@code @MapperScan("com.jjx.customer.platform.**.mapper")}
 * ——<b>按包</b>注册，只认最后一段为 {@code mapper} 的包。Mapper 接口若放在别的包（如
 * {@code ingestion.acl}），扫描不到它，就没有 bean，注入点启动即失败：</p>
 *
 * <pre>
 * APPLICATION FAILED TO START
 * Parameter 2 of constructor in …DocumentAccessService required a bean of type '…DocAclMapper'
 *     that could not be found.
 * </pre>
 *
 * <p><b>真实踩过</b>（2026-12-04）：单测全绿、编译通过，但应用起不来——bean 缺失只在容器
 * {@code refresh()} 时暴露，单测用的最小上下文覆盖不到新增的注入点。因此和反方向的守护一样，
 * 这里用<b>源码级</b>断言：直接遍历仓库 main 源码，凡是「接口声明 + 继承 BaseMapper」的文件，
 * 其 {@code package} 必须以 {@code .mapper} 结尾；越界的文件被点名，而不是等到某次启动才炸。</p>
 *
 * <p>放在 bootstrap 而不是 business：{@code -DscaffoldOnly} 模式下 business 不参与构建，
 * 放 business 里守护不到 ingestion / auth 等模块。</p>
 */
class MapperRegistrationGuardTest {

    /** 接口声明（含修饰符）。 */
    private static final Pattern INTERFACE = Pattern.compile("\\binterface\\s+(\\w+)");

    /** Mapper 的特征：继承 MyBatis-Plus 的 BaseMapper。 */
    private static final Pattern MAPPER = Pattern.compile("\\bBaseMapper\\s*<");

    /** package 声明。 */
    private static final Pattern PACKAGE = Pattern.compile("^\\s*package\\s+([\\w.]+)\\s*;",
            Pattern.MULTILINE);

    @Test
    void 继承BaseMapper的接口必须声明在mapper包里() throws IOException {
        Optional<Path> root = repoRoot();
        assumeTrue(root.isPresent(), "非源码检出（找不到含 <modules> 的父 pom），跳过 Mapper 注册检查");

        List<String> offenders = new ArrayList<>();
        for (Path file : mainSources(root.get())) {
            String source = Files.readString(file, StandardCharsets.UTF_8);
            boolean isInterface = INTERFACE.matcher(source).find();
            boolean isMapper = MAPPER.matcher(source).find();
            if (!isInterface || !isMapper) {
                continue;
            }
            Matcher packageMatcher = PACKAGE.matcher(source);
            String packageName = "";
            if (packageMatcher.find()) {
                packageName = packageMatcher.group(1);
            }
            if (!packageName.endsWith(".mapper")) {
                offenders.add(root.get().relativize(file).toString().replace('\\', '/')
                        + "（package " + packageName + "）");
            }
        }

        assertTrue(offenders.isEmpty(),
                "继承 BaseMapper 的 Mapper 接口必须声明在 *.mapper 包里——@MapperScan"
                        + "（\"com.jjx.customer.platform.**.mapper\"）按包注册，"
                        + "Mapper 不在 *.mapper 包里就不会被注册成 bean，注入点启动即失败"
                        + "（APPLICATION FAILED TO START：required a bean … that could not be found），"
                        + "而单测全绿也发现不了。\n"
                        + "请把下列接口移入所在业务的 mapper 子包（并同步修正引用处 import）：\n  "
                        + String.join("\n  ", offenders));
    }

    /**
     * 收集所有 Maven 模块下 {@code src/main/java} 里的 Java 源文件。
     *
     * <p><b>只走 {@code platform-★ / src/main/java}</b>，不扫全仓：仓库里还有 {@code .git}
     * （百 MB 级）与 {@code node_modules}（数千条目），全量遍历既慢又毫无意义；只扫 main
     * 是因为测试里的 mock / 桩不会被注册成 bean，不在守护范围。顺带天然避开了 {@code target/}。</p>
     */
    private static List<Path> mainSources(Path root) throws IOException {
        List<Path> found = new ArrayList<>();
        try (Stream<Path> modules = Files.list(root)) {
            for (Path module : modules.filter(Files::isDirectory)
                    .filter(p -> p.getFileName().toString().startsWith("platform-"))
                    .toList()) {
                Path mainJava = module.resolve("src/main/java");
                if (!Files.isDirectory(mainJava)) {
                    continue;
                }
                try (Stream<Path> files = Files.walk(mainJava)) {
                    files.filter(Files::isRegularFile)
                            .filter(p -> p.getFileName().toString().endsWith(".java"))
                            .forEach(found::add);
                }
            }
        }
        return found;
    }

    /** 从工作目录向上找到含 {@code <modules>} 的父 pom（即仓库根）。 */
    private static Optional<Path> repoRoot() {
        Path dir = Path.of("").toAbsolutePath();
        for (int depth = 0; depth < 6 && dir != null; depth++, dir = dir.getParent()) {
            Path pom = dir.resolve("pom.xml");
            if (!Files.isRegularFile(pom)) {
                continue;
            }
            try {
                if (Files.readString(pom, StandardCharsets.UTF_8).contains("<modules>")) {
                    return Optional.of(dir);
                }
            } catch (IOException ignored) {
                return Optional.empty();
            }
        }
        return Optional.empty();
    }
}
