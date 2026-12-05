package com.jjx.customer.platform.business.ops.node;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * LogBackfill 空结果/失败文案（纯函数）。
 *
 * <p>钉 2026-10-14 两类误导的修复：① 查询执行失败被讲成"未命中"（用户对着假象
 * 反复换关键字）；② 精查模式借关键字变量拼"按关键字 XX 检索"——实际从未查过该关键字
 * （卡片显示"按「下单接口」未命中"，真身是 traceId 精查被 400 拒收）。</p>
 */
class LogBackfillTest {

    @Test
    void 关键字未命中文案带窗口与关键字() {
        String note = LogBackfill.missNote("2026-10-14T08:01~2026-10-14T08:32", "下单失败");
        assertEquals("已在「2026-10-14 08:01 ~ 08:32」内按关键字「下单失败」检索业务日志：未命中", note);
    }

    @Test
    void 精查未命中文案不借关键字() {
        String note = LogBackfill.detailMissNote("8bf3a9a7b41c85d0d9ccacaa7d50402b");
        assertEquals("已按 traceId「8bf3a9a7b41c85d0d9ccacaa7d50402b」精查业务日志：未命中", note);
    }

    @Test
    void 失败文案明确不是没有日志() {
        String note = LogBackfill.failureNote("traceId 精查：HTTP 400：unknown field 'traceid'");
        assertTrue(note.startsWith("日志查询执行失败："), note);
        assertTrue(note.contains("这不是「没有日志」"), note);
        assertTrue(note.contains("stream/字段名配置"), note);
    }
}
