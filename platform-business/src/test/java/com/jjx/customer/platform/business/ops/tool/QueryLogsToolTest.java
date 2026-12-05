package com.jjx.customer.platform.business.ops.tool;

import com.agentframework.engine.toolexecutor.ToolInput;
import com.agentframework.engine.toolexecutor.ToolResult;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jjx.customer.platform.business.ops.OpsProperties;
import com.jjx.ai.llmobservability.backends.openobserve.OpenObserveEndpoint;
import com.jjx.ai.llmobservability.backends.openobserve.OpenObserveLogQueryClient;
import com.jjx.ai.llmobservability.backends.openobserve.OpenObserveLogQueryClient.QueryResult;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * QueryLogsTool 缓存与失败语义测试（fake client，无 IO）。
 *
 * <p>钉两件事：① <b>查询失败不写缓存</b>——失败若被 TTL 固化，一次瞬态故障
 * （字段名 400 / 网络抖动）就变成"永远查不到"（2026-10-14 服务器实证：精查 400 被 24h
 * 缓存毒化，卡片一直显示"未命中"，其实从未查成）；② 失败回喂文案明确"这不是没有日志"，
 * 别让用户/模型在"换关键字"的错误方向上打转。</p>
 */
class QueryLogsToolTest {

    /** 假客户端：可控返回 + 调用计数（覆写查询方法，不触网）。 */
    static class FakeClient extends OpenObserveLogQueryClient {

        int calls = 0;

        volatile QueryResult next = QueryResult.ok(List.of());

        FakeClient() {
            super(new Endpoint(), new ObjectMapper());
        }

        @Override
        public boolean isAvailable() {
            return true;
        }

        @Override
        public QueryResult searchLogsByTraceId(String traceId, int limit) {
            calls++;
            return next;
        }

        @Override
        public QueryResult searchLogs(long startMs, long endMs, String whereSql, int limit) {
            calls++;
            return next;
        }
    }

    /** 最小可用端点（fake 客户端不实际发请求，字段只求合法）。 */
    static class Endpoint implements OpenObserveEndpoint {

        @Override
        public String url() {
            return "http://fake";
        }

        @Override
        public String username() {
            return "u";
        }

        @Override
        public String password() {
            return "p";
        }

        @Override
        public String stream() {
            return "s";
        }

        @Override
        public int lookbackDays() {
            return 7;
        }

        @Override
        public boolean queryEnabled() {
            return true;
        }

        @Override
        public int timeoutSeconds() {
            return 5;
        }
    }

    private static QueryLogsTool tool(FakeClient client, boolean cacheEnabled) {
        return new QueryLogsTool(client, new OpsProperties.LogsCache(cacheEnabled, 60, 1440));
    }

    @Test
    void 查询失败不写缓存() {
        FakeClient client = new FakeClient();
        client.next = QueryResult.failed("HTTP 400：unknown field 'traceid'");
        QueryLogsTool tool = tool(client, true);

        ToolResult first = tool.invoke(ToolInput.of(Map.of("trace_id", "t1")), null);
        ToolResult second = tool.invoke(ToolInput.of(Map.of("trace_id", "t1")), null);

        assertFalse(first.success());
        assertFalse(second.success());
        assertEquals(2, client.calls, "失败不得入缓存——每次都必须真查，故障恢复后立刻可见");
        assertTrue(first.error().contains("日志查询执行失败"), first.error());
        assertTrue(first.error().contains("这不是「没有日志」"), first.error());
    }

    /** 防回归：别修过头把"成功空结果"也当失败（历史日志不可变，空结果照旧可缓存）。 */
    @Test
    void 成功空结果仍入缓存() {
        FakeClient client = new FakeClient();
        client.next = QueryResult.ok(List.of());
        QueryLogsTool tool = tool(client, true);

        tool.invoke(ToolInput.of(Map.of("trace_id", "t2")), null);
        tool.invoke(ToolInput.of(Map.of("trace_id", "t2")), null);

        assertEquals(1, client.calls, "成功空结果维持原语义（可缓存）");
    }

    /** 时间窗路径同样：失败回喂失败说明，而不是"时间窗内无命中"的误导文案。 */
    @Test
    void 时间窗查失败回喂失败说明() {
        FakeClient client = new FakeClient();
        client.next = QueryResult.failed("HTTP 500：boom");
        QueryLogsTool tool = tool(client, false);

        ToolResult result = tool.invoke(ToolInput.of(Map.of("keyword", "下单失败")), null);

        assertFalse(result.success());
        assertTrue(result.error().contains("HTTP 500"), result.error());
        assertTrue(result.error().contains("这不是「没有日志」"), result.error());
    }
}
