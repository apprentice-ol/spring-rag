package com.jjx.ai.llmobservability.backends.openobserve;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 日志查询的服务排除谓词单测（纯函数，无 IO）。
 *
 * <p><b>为什么值得钉</b>：这道谓词是"日志反查不读平台自己的日志"的唯一保障。少了它，
 * 平台把发给 LLM 的 prompt 打进日志、prompt 模板里又写着「请求报文 / 业务系统响应」，
 * 下一轮反查就会把自家日志当业务报文抓回槽位——一条会自我循环的环（本地实测跑通过）。
 * 它拼错不会报错，只会静默把垃圾当成业务证据，是最难事后归因的那类缺陷。</p>
 */
class OpenObserveLogQueryClientTest {

    @Test
    void 未配置排除项时不加谓词() {
        assertEquals("", OpenObserveLogQueryClient.serviceExclusion("service_name", null));
        assertEquals("", OpenObserveLogQueryClient.serviceExclusion("service_name", ""));
        assertEquals("", OpenObserveLogQueryClient.serviceExclusion("service_name", "   "));
        // 全是分隔符/空白也一样：不能拼出个空的 != '' 把日志查空
        assertEquals("", OpenObserveLogQueryClient.serviceExclusion("service_name", " , ,, "));
    }

    @Test
    void 单个服务名拼成一句不等谓词() {
        assertEquals("service_name != 'customer-platform'",
                OpenObserveLogQueryClient.serviceExclusion("service_name", "customer-platform"));
    }

    @Test
    void 多个服务名用AND连接并去掉空白项() {
        assertEquals("service_name != 'customer-platform' AND service_name != 'rag-console'",
                OpenObserveLogQueryClient.serviceExclusion(
                        "service_name", " customer-platform , rag-console , "));
    }

    /** 服务列名没配（或配成空白）时回落到 OTel 约定的 service_name，而不是拼出 `null != '…'`。 */
    @Test
    void 服务列名缺省回落() {
        assertEquals("service_name != 'x'", OpenObserveLogQueryClient.serviceExclusion(null, "x"));
        assertEquals("service_name != 'x'", OpenObserveLogQueryClient.serviceExclusion("  ", "x"));
    }

    /** 服务名进的是单引号字符串字面量，必须转义——否则一个引号就能把整条 SQL 拆坏。 */
    @Test
    void 服务名里的单引号被转义() {
        assertEquals("service_name != 'o''brien'",
                OpenObserveLogQueryClient.serviceExclusion("service_name", "o'brien"));
    }

    /**
     * 0/负值端点必须被兜底替换，绝不透传给 OO——start_time=0 会被 400 拒收
     * （{@code [file_list] invalid time range}），客户端吞掉后"不限时间全量查"静默全空。
     */
    @Test
    void 无窗查询兜底为回溯窗() {
        long now = 1_789_920_000_000L;
        long day = 86_400_000L;
        // start/end 均缺省：end=now，start=now-7d
        assertArrayEquals(new long[]{now - 7 * day, now},
                OpenObserveLogQueryClient.normalizeWindow(0, 0, now, 7));
        // 只缺 start：end 按调用方给的算，start=end-7d
        assertArrayEquals(new long[]{now - 5 * day - 7 * day, now - 5 * day},
                OpenObserveLogQueryClient.normalizeWindow(0, now - 5 * day, now, 7));
        // 只缺 end：end=now，start 原样
        assertArrayEquals(new long[]{now - day, now},
                OpenObserveLogQueryClient.normalizeWindow(now - day, 0, now, 7));
        // 双端齐全：原样返回
        assertArrayEquals(new long[]{now - day, now},
                OpenObserveLogQueryClient.normalizeWindow(now - day, now, now, 7));
        // lookbackDays 配成 0/负：按 1 天兜底，不能拼出倒置窗口
        assertArrayEquals(new long[]{now - day, now},
                OpenObserveLogQueryClient.normalizeWindow(0, 0, now, 0));
    }

    /**
     * 精查 SQL 的字段名必须来自配置，<b>不得出现候选字段兜底</b>——
     * OO 对 SQL 里的未知字段强校验，"trace_id OR traceid" 看似兼容，
     * 实则流 schema 缺任一候选就整条 400（2026-10-14 服务器实证）。
     * 本测试即"通用性"锚点：任何新增硬编码字段名都会在此被拦下。
     */
    @Test
    void 精查SQL字段来自配置且无候选兜底() {
        String sql = OpenObserveLogQueryClient.traceSql("my_stream", "my_trace_col", "abc123",
                "service_name != 'x'", 30);
        assertEquals("SELECT * FROM \"my_stream\" WHERE my_trace_col='abc123'"
                + " AND service_name != 'x' ORDER BY _timestamp DESC LIMIT 30", sql);
        assertFalse(sql.contains("traceid"), "不得出现候选字段兜底：" + sql);
        assertFalse(sql.contains("trace_id"), "字段名应完全来自配置：" + sql);
    }

    /** 字段名缺省/空白回落 trace_id；traceId 值转义单引号（防 SQL 拼接破坏）。 */
    @Test
    void 精查SQL字段缺省回落与转义() {
        assertEquals("SELECT * FROM \"s\" WHERE trace_id='a''b' ORDER BY _timestamp DESC LIMIT 30",
                OpenObserveLogQueryClient.traceSql("s", null, "a'b", "", 30));
        assertTrue(OpenObserveLogQueryClient.traceSql("s", "  ", "x", "", 30)
                .contains("WHERE trace_id='x'"), "空白字段名应回落 trace_id");
    }
}
