package com.jjx.customer.platform.config;

import io.micrometer.observation.ObservationPredicate;
import io.micrometer.tracing.Tracer;
import lombok.extern.slf4j.Slf4j;
import net.ttddyy.observation.boot.autoconfigure.ProxyDataSourceBuilderCustomizer;
import net.ttddyy.observation.boot.autoconfigure.opentelemetry.JdbcOpenTelemetryProperties;
import net.ttddyy.observation.tracing.QueryContext;
import net.ttddyy.observation.tracing.opentelemetry.OpenTelemetryAttributesManager;
import net.ttddyy.observation.tracing.opentelemetry.OpenTelemetryQueryObservationConvention;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * JDBC 观测的官方扩展点装配（2026-10-12 依据 datasource-micrometer 官方文档重构）。
 *
 * <p>OTel 语义（db.system / db.statement / db.operation，经 JSqlParser 分析归一化）由官方
 * {@code datasource-micrometer-opentelemetry} 模块自动产出——模块在 classpath 即被
 * Spring Boot 自动配置（官方文档 §4.5："No additional manual configuration is required
 * beyond adding the module to the classpath"）。本类只保留官方文档明示的定制点：</p>
 *
 * <ul>
 *   <li><b>{@link ProxyDataSourceBuilderCustomizer}</b>（官方文档 §5.2.7 "How to Customize the
 *       ProxyDataSource Creation"）：datasource 名即 span 的 remote service name（§3.2.3），
 *       也就是 trace 视图中数据库节点的显示名——用官方定制点改名，而非事后覆盖 span 属性。</li>
 *   <li><b>{@link ObservationPredicate}</b>（官方文档 §5.2.10 的选择性机制）：无激活 trace
 *       上下文的 JDBC observation（应用启动期建表校验、无请求上下文的异步 SQL）不产生 span——
 *       否则它们以独立迷你 trace 在 Traces 列表刷屏（2026-10-12 实测 532 条 "query" 条目）；
 *       {@code SET} / {@code RESET} 会话控制语句也不产生 span（2026-12-05，见下方方法说明）。</li>
 *   <li><b>{@link OpenTelemetryQueryObservationConvention}</b>（ObservationConvention 定制点：库的自动配置按
 *       {@code @ConditionalOnMissingBean} 认这个类型的 bean）：SQL 解析失败时 span 名的兜底，
 *       见 {@link FallbackNamedQueryObservationConvention}（2026-12-05）。</li>
 * </ul>
 *
 * <p>被本类取代的历史实现（同日重构）：手写 jdbc.*→db.* 翻译 filter（官方 OTel 模块接管）、
 * SpanExportingPredicate 层的事后过滤（includes=QUERY 从源头控制 + 本判定上移到 observation 层）。</p>
 */
@Slf4j
@Configuration
public class JdbcObservationConfig {

    /** 数据库节点显示名（remote service name；2026-10-12 用户拍板的自解释形态）。 */
    private static final String DATASOURCE_DISPLAY_NAME = "PostgreSQL/springai_rag";

    @Bean
    public ProxyDataSourceBuilderCustomizer datasourceDisplayNameCustomizer() {
        return (builder, dataSource, beanName, dataSourceName) -> {
            builder.name(DATASOURCE_DISPLAY_NAME);
            log.info("[JdbcObs] datasource 显示名 -> {}（bean={}, 原解析名={}）",
                    DATASOURCE_DISPLAY_NAME, beanName, dataSourceName);
        };
    }

    /**
     * 两类 JDBC observation 不产生 span。
     *
     * <p><b>会话控制语句（{@code SET} / {@code RESET}）</b>：向量检索每次查询前后要调一批
     * {@code SET hnsw.ef_search = …} / {@code RESET …} 调执行参数（见 {@code VectorSearchChannel}），
     * 一条对话 trace 里固定多出 11 个这样的 span，夹在 {@code rag.channel.vector} 下面（2026-12-05 实测）。
     * 它们不是业务 SQL，全部滤掉。判定用 {@link QueryContext#getQueries()}：库在开 observation 之前就把语句
     * 文本填进 context，所以谓词里读得到；一批里只要有一条不是 SET / RESET，整批照常产生 span。</p>
     *
     * <p><b>无 trace 上下文的 observation</b>：判定用 micrometer {@link Tracer#currentSpan()}——observation
     * 启动时外层若无激活 span（启动期 schema 初始化、无请求上下文的异步任务），该 SQL 不属于任何调用链，
     * 产生与否只增噪。对话/请求内的 SQL 始终有业务 span 在上下文中，不受影响。</p>
     */
    @Bean
    public ObservationPredicate jdbcObservationPredicate(Tracer tracer) {
        return (name, context) -> {
            if (context instanceof QueryContext query) {
                List<String> queries = query.getQueries();
                if (queries != null && !queries.isEmpty()) {
                    boolean sessionControl = true;
                    for (String sql : queries) {
                        String normalized = sql == null ? "" : sql.stripLeading().toUpperCase(Locale.ROOT);
                        if (!normalized.startsWith("SET ") && !normalized.startsWith("RESET ")) {
                            sessionControl = false;
                            break;
                        }
                    }
                    if (sessionControl) {
                        return false;
                    }
                }
            }
            if (name != null && name.startsWith("jdbc.")) {
                return tracer.currentSpan() != null;
            }
            return true;
        };
    }

    /**
     * 取代库的默认约定（它是 {@code @ConditionalOnMissingBean}，按类型判定）：属性照旧由库产出，名字规则只多一条
     * 「解析失败时按正则补出命令 + 表」，见 {@link FallbackNamedQueryObservationConvention}。
     * 开关与库的默认 bean 保持一致。
     */
    @Bean
    @ConditionalOnProperty(prefix = "jdbc.opentelemetry.spans", name = "enabled", havingValue = "true", matchIfMissing = true)
    public OpenTelemetryQueryObservationConvention openTelemetryQueryObservationConvention(
            JdbcOpenTelemetryProperties properties, OpenTelemetryAttributesManager attributesManager) {
        FallbackNamedQueryObservationConvention convention =
                new FallbackNamedQueryObservationConvention(attributesManager);
        Map<String, String> overrides = properties.getAttributes().getOverrides();
        if (!overrides.isEmpty()) {
            convention.setAttributesOverrides(overrides);
        }
        return convention;
    }

    /**
     * SQL 解析不了时 span 名的兜底。
     *
     * <p>库的名字规则是 JSqlParser 归一化出的「命令 + 表」（{@code SELECT sa_message}）。BM25 检索的
     * {@code content @@@ ?} 语法 JSqlParser 不认，属性里没有命令和表，名字一路回退到库名 {@code springai_rag}——
     * 在瀑布 / DAG 里是一个看不出在做什么的节点（2026-12-05 实测）。这里只在解析失败时出手：单条语句按正则取
     * 第一个 {@code FROM / INTO / UPDATE / JOIN} 后面的表，拼成同样的「命令 + 表」形态；取不到就沿用库的名字。</p>
     */
    static final class FallbackNamedQueryObservationConvention extends OpenTelemetryQueryObservationConvention {

        private static final Pattern COMMAND_AND_TABLE = Pattern.compile(
                "^\\s*(SELECT|INSERT|UPDATE|DELETE|WITH|MERGE)\\b[\\s\\S]*?\\b(?:FROM|INTO|UPDATE|JOIN)\\s+([A-Za-z_\"][\\w.\"$]*)",
                Pattern.CASE_INSENSITIVE);

        private final OpenTelemetryAttributesManager attributesManager;

        FallbackNamedQueryObservationConvention(OpenTelemetryAttributesManager attributesManager) {
            super(attributesManager);
            this.attributesManager = attributesManager;
        }

        @Override
        public String getContextualName(QueryContext context) {
            String name = super.getContextualName(context);
            // 解析成功时属性里有命令（db.operation.name），名字沿用库的
            if (attributesManager.getOrCreateAttributes(context).getOperationName() != null) {
                return name;
            }
            List<String> queries = context.getQueries();
            if (queries == null || queries.size() != 1 || queries.get(0) == null) {
                return name;
            }
            Matcher matcher = COMMAND_AND_TABLE.matcher(queries.get(0));
            if (!matcher.find()) {
                return name;
            }
            return matcher.group(1).toUpperCase(Locale.ROOT) + " " + matcher.group(2);
        }
    }
}
