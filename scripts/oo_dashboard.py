#!/usr/bin/env python3
"""OpenObserve 监控仪表盘「RAG 平台监控」：定义 → 导入 → 核对。

数据来自平台自己上报的两个流：链路流 `default`（traces：耗时 / 状态 / LLM token 与费用 / 检索步骤）
和日志流 `springai_rag_logs`（级别 / 正文）。四个标签页：概览、对话链路、LLM 与检索、日志。

为什么要用脚本建：面板要写成 OpenObserve 的仪表盘结构（v8：分标签页，每个面板带 SQL 和 X / Y / 分组字段），
在页面上逐个点太慢，也没法进仓库。脚本按标题认同一个仪表盘——改了定义重跑就是覆盖更新。

用法：
    python scripts/oo_dashboard.py --print            # 只输出仪表盘 JSON，不连 OpenObserve
    python scripts/oo_dashboard.py --apply            # 导入（没有就新建，有就覆盖）
    python scripts/oo_dashboard.py --apply --check    # 导入后逐个面板核对：查询能跑通、SQL 里有面板用到的列
    python scripts/oo_dashboard.py --check            # 只核对不导入

地址与账号取 .env：OPENOBSERVE_URL（默认 http://localhost:5080/api/default）、OO_USERNAME、OO_PASSWORD；
环境变量优先于 .env，所以指向别的环境时在命令前直接加变量即可。流名可用 OO_TRACE_STREAM / OO_LOG_STREAM 覆盖。
凭据只在进程内使用，不落盘、不打印。
"""
from __future__ import annotations

import argparse
import base64
import json
import os
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent

DASHBOARD_TITLE = "RAG 平台监控"
DASHBOARD_DESCRIPTION = (
    "平台自身的运行数据：对话请求量与耗时、检索各步骤耗时、LLM 调用 / token / 费用、日志量与异常。"
    "数据来自链路流和日志流，默认看最近 24 小时。"
)

# 仪表盘栅格总宽 192：统计卡片宽 32（一行 6 个），半宽 96，整行 192；行高单位约 17px（卡片 6 行，图 16 行）。
GRID_WIDTH = 192
CARD_W, CARD_H = 32, 6
HALF_W, THIRD_W, FULL_W = 96, 64, 192
CHART_H = 16

# 面板 config 的默认值，照 OpenObserve 前端新建面板时的初始值抄（web/src/composables/dashboard/useDashboardPanelDefaults.ts）。
# 页面渲染时缺了嵌套项（trellis、label_option、color 等）会出错，所以每个面板都带完整的一份，再按需覆盖。
BASE_CONFIG = {
    "trellis": {"layout": None, "num_of_columns": 1, "group_by_y_axis": False},
    "show_gridlines": True,
    "show_legends": True,
    "legends_position": None,
    "legends_type": None,
    "chart_align": None,
    "unit": None,
    "unit_custom": None,
    "decimals": 2,
    "line_thickness": 1.5,
    "step_value": "0",
    "y_axis_min": None,
    "y_axis_max": None,
    "top_results": None,
    "top_results_others": False,
    "axis_width": None,
    "axis_border_show": False,
    "label_option": {"position": None, "rotate": 0},
    "axis_label_rotate": 0,
    "axis_label_truncate_width": None,
    "show_symbol": False,
    "line_interpolation": "smooth",
    "legend_width": {"value": None, "unit": "px"},
    "legend_height": {"value": None, "unit": "px"},
    "base_map": {"type": "osm"},
    "map_type": {"type": "world"},
    "map_view": {"zoom": 1, "lat": 0, "lng": 0},
    "map_symbol_style": {"size": "by Value", "size_by_value": {"min": 1, "max": 100}, "size_fixed": 2},
    "drilldown": [],
    "mark_line": [],
    "override_config": [],
    "connect_nulls": False,
    "no_value_replacement": "",
    "wrap_table_cells": False,
    "table_transpose": False,
    "table_dynamic_columns": False,
    "mappings": [],
    "color": {
        "mode": "palette-classic-by-series",
        "fixedColor": ["#53ca53"],
        "seriesBy": "last",
        "colorBySeries": [],
    },
    "background": None,
    "sparkline": None,
    "aggregation": "last",
    "lat_label": "latitude",
    "lon_label": "longitude",
    "weight_label": "weight",
    "name_label": "name",
    "table_aggregations": ["last"],
    "promql_table_mode": "single",
    "visible_columns": [],
    "hidden_columns": [],
    "sticky_columns": [],
    "sticky_first_column": False,
    "show_exemplars": False,
    "column_order": [],
    "table_pagination": False,
    "table_pagination_rows_per_page": None,
    "table_expandable_rows": False,
    "table_pivot_show_row_totals": False,
    "table_pivot_show_col_totals": False,
    "table_pivot_sticky_row_totals": False,
    "table_pivot_sticky_col_totals": False,
    "panel_time_enabled": False,
    "panel_time_range": None,
}

# 对话入口 span：uri 是对话接口的那一个，一条对话请求一条
CHAT_WHERE = "uri = '/chat/stream'"
# 有 token 用量的 span 才算一次 LLM 调用（对话模型、embedding、rerank 都算，按 gen_ai_request_model 区分）
LLM_WHERE = "gen_ai_usage_total_tokens > 0"
# 「步骤耗时趋势」里展示的平台步骤：一条对话从入口到回答的主干
MAIN_STEPS = ("'rag.chat', 'rag.retrieve', 'rag.channel.vector', 'rag.channel.keyword', "
              "'rag.postproc.rerank', 'rag.answer', 'rag.intent.classify'")
# 图里用的步骤短名：去掉 rag. / channel. / postproc. 前缀。横向柱状图的类目标签和折线图的图例都很窄，
# 全名会被截断成 "channel.vec…"；表里仍用全名。
SHORT_STEP = "replace(replace(replace(customer_platform_step, 'rag.', ''), 'channel.', ''), 'postproc.', '')"
# 日志类别的判定：按正文前缀归到模块上。顺序即优先级（先命中先归），所以「重排」要排在「后处理」前面
LOG_KINDS = [
    ("步骤埋点", """body LIKE '{\"_event\":%'"""),
    ("模型提示词", "body LIKE 'Chat Model Prompt%'"),
    ("对话编排", "body LIKE '%[对话编排]%'"),
    ("多通道检索", "body LIKE '[多通道检索]%'"),
    ("向量检索", "body LIKE '[向量检索]%'"),
    ("关键词检索", "body LIKE '[关键词检索]%'"),
    ("重排", "body LIKE '[后处理][rerank]%' OR body LIKE '[Rerank]%' OR body LIKE '[BaiLianRerank]%'"),
    ("后处理", "body LIKE '[后处理]%'"),
    ("意图分类", "body LIKE '[意图分类]%'"),
    ("登录鉴权", "body LIKE '[Auth]%'"),
]


def load_env() -> dict[str, str]:
    """读 .env；同名变量以环境变量为准（指向别的环境时在命令前加变量即可）。"""
    values: dict[str, str] = {}
    env_file = REPO_ROOT / ".env"
    if env_file.exists():
        for line in env_file.read_text(encoding="utf-8").splitlines():
            line = line.strip()
            if line and not line.startswith("#") and "=" in line:
                k, _, v = line.partition("=")
                values[k.strip()] = v.strip().strip('"').strip("'")
    values.update(os.environ)
    return values


# ---------------------------------------------------------------- 面板定义
# t / l 是带双引号的流名，直接拼进 SQL；面板里的 stream 字段用不带引号的那个。

def field(alias: str, label: str, is_time: bool = False) -> dict:
    """自定义 SQL 面板的轴字段：alias 是 SQL 里的列名（取数用），label 是图例 / 表头显示的中文名。

    is_time：这一列是时间（微秒时间戳）。标了之后表格才会把它显示成日期时间，否则是一串原始数字。
    """
    return {
        "type": "custom",
        "label": label,
        "alias": alias,
        "column": alias,
        "color": None,
        "functionName": None,
        "args": [],
        "sortBy": None,
        "isDerived": False,
        "havingConditions": [],
        "treatAsNonTimestamp": not is_time,
        "showFieldAsJson": False,
    }


def panel(pid: str, ptype: str, title: str, sql: str, stream: str, stream_type: str,
          x: list, y: list, w: int, h: int, breakdown: list | None = None,
          config: dict | None = None, decimals: int = 2) -> dict:
    merged = dict(BASE_CONFIG)
    merged.update(config or {})
    merged["decimals"] = decimals
    return {
        "id": pid,
        "type": ptype,
        "title": title,
        "description": "",
        "config": merged,
        "queryType": "sql",
        "queries": [{
            "query": sql,
            "vrlFunctionQuery": "",
            "customQuery": True,
            "joins": [],
            "fields": {
                "stream": stream,
                "stream_type": stream_type,
                "x": x,
                "y": y,
                "z": [],
                "breakdown": breakdown or [],
                "filter": {"filterType": "group", "logicalOperator": "AND", "conditions": []},
            },
            "config": {"promql_legend": "", "query_label": ""},
        }],
        "layout": {"x": 0, "y": 0, "w": w, "h": h, "i": 0},
    }


def kpi(pid: str, title: str, sql: str, stream: str, stream_type: str, decimals: int) -> dict:
    """统计卡片：SQL 只需返回一列 v。"""
    return panel(pid, "metric", title, sql, stream, stream_type, [], [field("v", title)],
                 CARD_W, CARD_H, config={"show_legends": False, "legends_position": "bottom"},
                 decimals=decimals)


def chart(pid: str, ptype: str, title: str, sql: str, t: str, x: list, y: list, w: int, h: int,
          breakdown: list | None = None, decimals: int = 0) -> dict:
    return panel(pid, ptype, title, sql, t, "traces", x, y, w, h, breakdown=breakdown,
                 config={"show_legends": True, "legends_position": "bottom"}, decimals=decimals)


def table(pid: str, title: str, sql: str, stream: str, stream_type: str, columns: list,
          w: int, h: int, decimals: int = 0, wrap: bool = False) -> dict:
    """表格：第一列放 X，其余列放 Y，表头用 columns 里的中文名；名为 _timestamp 的列按时间显示。"""
    fields = [field(alias, label, alias == "_timestamp") for alias, label in columns]
    return panel(pid, "table", title, sql, stream, stream_type, fields[:1], fields[1:], w, h,
                 config={"wrap_table_cells": wrap}, decimals=decimals)


def time_col() -> dict:
    return field("t", "时间")


def overview_panels(t: str, l: str) -> list:
    return [
        kpi("kpi_chat", "对话请求数", f"SELECT count(*) AS v FROM {t} WHERE {CHAT_WHERE}", t, "traces", 0),
        kpi("kpi_chat_avg", "对话平均耗时(ms)",
            f"SELECT round(avg(duration) / 1000, 1) AS v FROM {t} WHERE {CHAT_WHERE}", t, "traces", 1),
        kpi("kpi_chat_p95", "对话 P95 耗时(ms)",
            f"SELECT round(approx_percentile_cont(duration, 0.95) / 1000, 1) AS v FROM {t} WHERE {CHAT_WHERE}",
            t, "traces", 1),
        kpi("kpi_chat_max", "对话最大耗时(ms)",
            f"SELECT round(max(duration) / 1000.0, 1) AS v FROM {t} WHERE {CHAT_WHERE}", t, "traces", 1),
        kpi("kpi_login", "登录次数", f"SELECT count(*) AS v FROM {l} WHERE body LIKE '[Auth] 登录成功%'",
            l, "logs", 0),
        kpi("kpi_mcp", "MCP 调用次数",
            f"SELECT count(*) AS v FROM {t} WHERE uri = '/mcp' AND span_kind = '2'", t, "traces", 0),
        kpi("kpi_err_span", "错误 span 数",
            f"SELECT count(*) AS v FROM {t} WHERE span_status = 'ERROR'", t, "traces", 0),
        kpi("kpi_http_err", "HTTP 4xx / 5xx",
            f"SELECT count(*) AS v FROM {t} WHERE span_kind = '2' AND (status LIKE '4%' OR status LIKE '5%')",
            t, "traces", 0),
        kpi("kpi_log_warn", "WARN / ERROR 日志数",
            f"SELECT count(*) AS v FROM {l} WHERE severity IN ('WARN', 'ERROR')", l, "logs", 0),
        kpi("kpi_degrade", "检索降级次数",
            f"SELECT count(*) AS v FROM {t} WHERE rag_retrieval_degraded = 'true'", t, "traces", 0),
        kpi("kpi_llm_calls", "LLM 调用次数",
            f"SELECT count(*) AS v FROM {t} WHERE {LLM_WHERE}", t, "traces", 0),
        kpi("kpi_llm_cost", "LLM 费用(元)",
            f"SELECT round(sum(gen_ai_usage_cost), 2) AS v FROM {t} WHERE {LLM_WHERE}", t, "traces", 2),
        chart("ov_chat_trend", "bar", "对话请求量趋势",
              f"SELECT histogram(_timestamp) AS t, count(*) AS cnt FROM {t} WHERE {CHAT_WHERE} GROUP BY t ORDER BY t",
              t, [time_col()], [field("cnt", "请求数")], HALF_W, CHART_H),
        chart("ov_chat_latency", "line", "对话耗时趋势（平均 / P95，ms）",
              f"SELECT histogram(_timestamp) AS t, round(avg(duration) / 1000, 1) AS avg_ms, "
              f"round(approx_percentile_cont(duration, 0.95) / 1000, 1) AS p95_ms "
              f"FROM {t} WHERE {CHAT_WHERE} GROUP BY t ORDER BY t",
              t, [time_col()], [field("avg_ms", "平均"), field("p95_ms", "P95")], HALF_W, CHART_H, decimals=1),
        panel("ov_log_trend", "area-stacked", "日志量趋势（按级别）",
              f"SELECT histogram(_timestamp) AS t, severity AS level, count(*) AS cnt FROM {l} GROUP BY t, level ORDER BY t",
              l, "logs", [time_col()], [field("cnt", "日志数")], FULL_W, CHART_H,
              breakdown=[field("level", "级别")], config={"show_legends": True}, decimals=0),
    ]


def chat_panels(t: str) -> list:
    return [
        # user_id 在链路里全程为空（2026-12-05 服务器实测），所以不放这一列
        table("chat_recent", "最近对话（最近 50 次）",
              f"SELECT _timestamp, trace_id, round(duration / 1000.0, 1) AS duration_ms, status, "
              f"customer_platform_trace_metadata_intent AS intent FROM {t} WHERE {CHAT_WHERE} "
              "ORDER BY _timestamp DESC LIMIT 50",
              t, "traces",
              [("_timestamp", "时间"), ("trace_id", "Trace ID"), ("duration_ms", "耗时(ms)"),
               ("status", "状态"), ("intent", "意图")],
              FULL_W, 30, decimals=1),
        table("chat_endpoint", "接口耗时排行（HTTP 入口）",
              f"SELECT method || ' ' || uri AS endpoint, count(*) AS requests, round(avg(duration) / 1000, 1) AS avg_ms, "
              f"round(approx_percentile_cont(duration, 0.95) / 1000, 1) AS p95_ms, round(max(duration) / 1000.0, 1) AS max_ms "
              f"FROM {t} WHERE span_kind = '2' GROUP BY method, uri ORDER BY requests DESC",
              t, "traces",
              [("endpoint", "接口"), ("requests", "请求数"), ("avg_ms", "平均(ms)"),
               ("p95_ms", "P95(ms)"), ("max_ms", "最大(ms)")],
              HALF_W, CHART_H),
        table("chat_slow", "慢请求 Top 20",
              f"SELECT _timestamp, method, uri, round(duration / 1000.0, 1) AS duration_ms, status, trace_id "
              f"FROM {t} WHERE span_kind = '2' ORDER BY duration DESC LIMIT 20",
              t, "traces",
              [("_timestamp", "时间"), ("method", "方法"), ("uri", "接口"), ("duration_ms", "耗时(ms)"),
               ("status", "状态"), ("trace_id", "Trace ID")],
              HALF_W, CHART_H, decimals=1),
        # 图里的步骤名用短名（见 SHORT_STEP）
        chart("chat_step_bar", "h-bar", "步骤平均耗时排行(ms)",
              f"SELECT {SHORT_STEP} AS step, round(avg(duration) / 1000, 1) AS avg_ms "
              f"FROM {t} WHERE customer_platform_step != '' GROUP BY step ORDER BY avg_ms DESC LIMIT 25",
              t, [field("step", "")], [field("avg_ms", "平均耗时(ms)")], HALF_W, 20, decimals=1),
        table("chat_step_table", "步骤耗时明细",
              f"SELECT customer_platform_step AS step, count(*) AS calls, round(avg(duration) / 1000, 1) AS avg_ms, "
              f"round(approx_percentile_cont(duration, 0.95) / 1000, 1) AS p95_ms, round(max(duration) / 1000.0, 1) AS max_ms "
              f"FROM {t} WHERE customer_platform_step != '' GROUP BY step ORDER BY avg_ms DESC",
              t, "traces",
              [("step", "步骤"), ("calls", "次数"), ("avg_ms", "平均(ms)"), ("p95_ms", "P95(ms)"), ("max_ms", "最大(ms)")],
              HALF_W, 20),
        chart("chat_step_trend", "line", "步骤耗时趋势（平均 ms）",
              f"SELECT histogram(_timestamp) AS t, {SHORT_STEP} AS step, "
              f"round(avg(duration) / 1000, 1) AS avg_ms "
              f"FROM {t} WHERE customer_platform_step IN ({MAIN_STEPS}) GROUP BY t, step ORDER BY t",
              t, [time_col()], [field("avg_ms", "平均耗时(ms)")], FULL_W, CHART_H,
              breakdown=[field("step", "步骤")], decimals=1),
        table("chat_errors", "错误链路（最近 50 条）",
              f"SELECT _timestamp, operation_name, span_status, status, status_message, trace_id FROM {t} "
              "WHERE span_status = 'ERROR' OR status LIKE '4%' OR status LIKE '5%' ORDER BY _timestamp DESC LIMIT 50",
              t, "traces",
              [("_timestamp", "时间"), ("operation_name", "操作"), ("span_status", "span 状态"),
               ("status", "HTTP 状态"), ("status_message", "信息"), ("trace_id", "Trace ID")],
              FULL_W, 24, wrap=True),
    ]


def llm_panels(t: str) -> list:
    return [
        # 小数位只能按面板统一设，token 是整数、费用是小数，所以拆成两张表
        table("llm_usage_tokens", "模型调用量与 token",
              f"SELECT gen_ai_request_model AS model, count(*) AS calls, sum(gen_ai_usage_input_tokens) AS input_tokens, "
              f"sum(gen_ai_usage_output_tokens) AS output_tokens, sum(gen_ai_usage_total_tokens) AS total_tokens "
              f"FROM {t} WHERE {LLM_WHERE} GROUP BY model ORDER BY calls DESC",
              t, "traces",
              [("model", "模型"), ("calls", "调用次数"), ("input_tokens", "输入 tokens"),
               ("output_tokens", "输出 tokens"), ("total_tokens", "总 tokens")],
              HALF_W, 12),
        table("llm_usage_cost", "模型耗时与费用",
              f"SELECT gen_ai_request_model AS model, round(sum(gen_ai_usage_cost), 2) AS cost, "
              f"round(avg(duration) / 1000, 1) AS avg_ms, round(approx_percentile_cont(duration, 0.95) / 1000, 1) AS p95_ms, "
              f"round(max(duration) / 1000.0, 1) AS max_ms "
              f"FROM {t} WHERE {LLM_WHERE} GROUP BY model ORDER BY cost DESC",
              t, "traces",
              [("model", "模型"), ("cost", "费用(元)"), ("avg_ms", "平均(ms)"), ("p95_ms", "P95(ms)"),
               ("max_ms", "最大(ms)")],
              HALF_W, 12, decimals=2),
        # 会话 ID 只挂在 LLM 调用的 span 上（对话入口 span 没有），排查单次调用从这里拿
        table("llm_calls", "LLM 调用明细（最近 50 次）",
              f"SELECT _timestamp, gen_ai_request_model AS model, gen_ai_conversation_id AS conversation_id, "
              f"gen_ai_usage_input_tokens AS input_tokens, gen_ai_usage_output_tokens AS output_tokens, "
              f"round(duration / 1000.0, 0) AS duration_ms, trace_id "
              f"FROM {t} WHERE {LLM_WHERE} ORDER BY _timestamp DESC LIMIT 50",
              t, "traces",
              [("_timestamp", "时间"), ("model", "模型"), ("conversation_id", "会话 ID"),
               ("input_tokens", "输入 tokens"), ("output_tokens", "输出 tokens"),
               ("duration_ms", "耗时(ms)"), ("trace_id", "Trace ID")],
              FULL_W, 30),
        chart("llm_calls_donut", "donut", "LLM 调用次数（按模型）",
              f"SELECT gen_ai_request_model AS model, count(*) AS calls FROM {t} WHERE {LLM_WHERE} "
              "GROUP BY model ORDER BY calls DESC",
              t, [field("model", "模型")], [field("calls", "调用次数")], THIRD_W, CHART_H),
        chart("llm_tokens_donut", "donut", "Token 占比（按模型）",
              f"SELECT gen_ai_request_model AS model, sum(gen_ai_usage_total_tokens) AS tokens FROM {t} "
              f"WHERE {LLM_WHERE} GROUP BY model ORDER BY tokens DESC",
              t, [field("model", "模型")], [field("tokens", "tokens")], THIRD_W, CHART_H),
        # 横向柱状图的类目轴不写轴名：写了会被图表顶部裁掉，只剩半个字
        chart("llm_latency_bar", "h-bar", "模型平均耗时(ms)",
              f"SELECT gen_ai_request_model AS model, round(avg(duration) / 1000, 1) AS avg_ms FROM {t} "
              f"WHERE {LLM_WHERE} GROUP BY model ORDER BY avg_ms DESC",
              t, [field("model", "")], [field("avg_ms", "平均耗时(ms)")], THIRD_W, CHART_H, decimals=1),
        chart("llm_cost_trend", "area-stacked", "LLM 费用趋势（按模型，元）",
              f"SELECT histogram(_timestamp) AS t, gen_ai_request_model AS model, round(sum(gen_ai_usage_cost), 2) AS cost "
              f"FROM {t} WHERE {LLM_WHERE} GROUP BY t, model ORDER BY t",
              t, [time_col()], [field("cost", "费用(元)")], HALF_W, CHART_H,
              breakdown=[field("model", "模型")], decimals=2),
        chart("llm_token_trend", "area-stacked", "Token 用量趋势（按模型）",
              f"SELECT histogram(_timestamp) AS t, gen_ai_request_model AS model, sum(gen_ai_usage_total_tokens) AS tokens "
              f"FROM {t} WHERE {LLM_WHERE} GROUP BY t, model ORDER BY t",
              t, [time_col()], [field("tokens", "tokens")], HALF_W, CHART_H,
              breakdown=[field("model", "模型")]),
        chart("llm_latency_trend", "line", "LLM 调用耗时趋势（平均 ms，按模型）",
              f"SELECT histogram(_timestamp) AS t, gen_ai_request_model AS model, round(avg(duration) / 1000, 1) AS avg_ms "
              f"FROM {t} WHERE {LLM_WHERE} GROUP BY t, model ORDER BY t",
              t, [time_col()], [field("avg_ms", "平均耗时(ms)")], HALF_W, CHART_H,
              breakdown=[field("model", "模型")], decimals=1),
        chart("rag_channel_trend", "line", "检索通道耗时趋势（平均 ms）",
              f"SELECT histogram(_timestamp) AS t, {SHORT_STEP} AS step, "
              f"round(avg(duration) / 1000, 1) AS avg_ms "
              f"FROM {t} WHERE customer_platform_step IN ('rag.channel.vector', 'rag.channel.keyword', "
              "'rag.postproc.rerank') GROUP BY t, step ORDER BY t",
              t, [time_col()], [field("avg_ms", "平均耗时(ms)")], HALF_W, CHART_H,
              breakdown=[field("step", "步骤")], decimals=1),
    ]


def log_panels(l: str) -> list:
    kinds = " ".join(f"WHEN {condition} THEN '{name}'" for name, condition in LOG_KINDS)
    return [
        panel("log_trend", "area-stacked", "日志量趋势（按级别）",
              f"SELECT histogram(_timestamp) AS t, severity AS level, count(*) AS cnt FROM {l} "
              "GROUP BY t, level ORDER BY t",
              l, "logs", [time_col()], [field("cnt", "日志数")], HALF_W, CHART_H,
              breakdown=[field("level", "级别")], config={"show_legends": True}, decimals=0),
        panel("log_kind", "pie", "日志类别占比",
              f"SELECT CASE {kinds} ELSE '其他' END AS kind, count(*) AS cnt FROM {l} GROUP BY kind ORDER BY cnt DESC",
              l, "logs", [field("kind", "类别")], [field("cnt", "日志数")], HALF_W, CHART_H,
              config={"show_legends": True, "legends_position": "right"}),
        table("log_warn", "WARN / ERROR 日志（最近 100 条）",
              f"SELECT _timestamp, severity, substr(body, 1, 400) AS body, trace_id FROM {l} "
              "WHERE severity IN ('WARN', 'ERROR') ORDER BY _timestamp DESC LIMIT 100",
              l, "logs",
              [("_timestamp", "时间"), ("severity", "级别"), ("body", "正文"), ("trace_id", "Trace ID")],
              FULL_W, 30, wrap=True),
        table("log_warn_top", "WARN / ERROR 来源 Top 20",
              f"SELECT substr(body, 1, 160) AS body, severity, count(*) AS cnt, max(_timestamp) AS _timestamp "
              f"FROM {l} WHERE severity IN ('WARN', 'ERROR') GROUP BY body, severity ORDER BY cnt DESC LIMIT 20",
              l, "logs",
              [("body", "正文"), ("severity", "级别"), ("cnt", "次数"), ("_timestamp", "最近出现")],
              FULL_W, CHART_H, wrap=True),
        table("log_latest", "最新日志（最近 100 条）",
              f"SELECT _timestamp, severity, substr(body, 1, 300) AS body, trace_id FROM {l} "
              "ORDER BY _timestamp DESC LIMIT 100",
              l, "logs",
              [("_timestamp", "时间"), ("severity", "级别"), ("body", "正文"), ("trace_id", "Trace ID")],
              FULL_W, 30, wrap=True),
    ]


def place(panels: list, first_index: int) -> None:
    """按顺序排版：从左到右放，放不下就换行，行高取这一行最高面板；i 全仪表盘连续且唯一。"""
    x, y, row_h, index = 0, 0, 0, first_index
    for item in panels:
        layout = item["layout"]
        if x + layout["w"] > GRID_WIDTH:
            x = 0
            y += row_h
            row_h = 0
        layout["x"], layout["y"], layout["i"] = x, y, index
        x += layout["w"]
        row_h = max(row_h, layout["h"])
        index += 1


def build_dashboard(trace_stream: str, log_stream: str) -> dict:
    t, l = f'"{trace_stream}"', f'"{log_stream}"'
    tabs = [
        {"tabId": "overview", "name": "概览", "panels": overview_panels(t, l)},
        {"tabId": "chat", "name": "对话链路", "panels": chat_panels(t)},
        {"tabId": "llm", "name": "LLM 与检索", "panels": llm_panels(t)},
        {"tabId": "logs", "name": "日志", "panels": log_panels(l)},
    ]
    index = 0
    for tab in tabs:
        place(tab["panels"], index)
        index += len(tab["panels"])
    return {
        "dashboardId": "",
        "title": DASHBOARD_TITLE,
        "description": DASHBOARD_DESCRIPTION,
        # 打开仪表盘默认看最近 24 小时
        "defaultDatetimeDuration": {"type": "relative", "relativeTimePeriod": "24h"},
        "variables": {"list": [], "showDynamicFilters": False},
        "tabs": tabs,
    }


# ---------------------------------------------------------------- OpenObserve 接口

class OpenObserve:
    """只用到建 / 改 / 查仪表盘和跑 SQL 这几个接口，Basic Auth。"""

    def __init__(self, base: str, user: str, password: str):
        self.base = base.rstrip("/")
        token = base64.b64encode(f"{user}:{password}".encode("utf-8")).decode("ascii")
        self.headers = {"Authorization": f"Basic {token}", "Content-Type": "application/json"}

    def call(self, method: str, path: str, body: dict | None = None, timeout: int = 60):
        data = None
        if body is not None:
            data = json.dumps(body, ensure_ascii=False).encode("utf-8")
        request = urllib.request.Request(self.base + path, data=data, headers=self.headers, method=method)
        try:
            with urllib.request.urlopen(request, timeout=timeout) as response:
                text = response.read().decode("utf-8")
            parsed = None
            if text:
                parsed = json.loads(text)
            return response.status, parsed
        except urllib.error.HTTPError as error:
            text = error.read().decode("utf-8", "replace")
            try:
                parsed = json.loads(text)
            except ValueError:
                parsed = {"message": text[:300]}
            return error.code, parsed


def find_dashboard(oo: OpenObserve) -> tuple[str, str]:
    """按标题找已有仪表盘，返回 (dashboardId, hash)；没有就是两个空串。"""
    status, data = oo.call("GET", "/dashboards?folder=default")
    if status != 200 or not isinstance(data, dict):
        raise SystemExit(f"读取仪表盘列表失败：http {status} {str(data)[:200]}")
    for item in data.get("dashboards", []):
        current = item.get("v8")
        if isinstance(current, dict) and current.get("title") == DASHBOARD_TITLE:
            return str(current.get("dashboardId", "")), str(item.get("hash", ""))
    return "", ""


def apply(oo: OpenObserve, dashboard: dict) -> str:
    dashboard_id, hash_value = find_dashboard(oo)
    if dashboard_id:
        body = dict(dashboard)
        body["dashboardId"] = dashboard_id
        status, data = oo.call("PUT", f"/dashboards/{dashboard_id}?folder=default&hash={hash_value}", body)
        action = "覆盖更新"
    else:
        status, data = oo.call("POST", "/dashboards?folder=default", dashboard)
        action = "新建"
    if status != 200 or not isinstance(data, dict):
        raise SystemExit(f"{action}仪表盘失败：http {status} {str(data)[:300]}")
    saved = data.get("v8")
    if not isinstance(saved, dict):
        raise SystemExit(f"{action}仪表盘失败：返回里没有 v8 定义 {str(data)[:300]}")
    return f"{action}成功：{saved.get('title')}（id {saved.get('dashboardId')}，{len(saved.get('tabs', []))} 个标签页）"


def panel_aliases(panel_data: dict) -> list:
    fields = panel_data["queries"][0]["fields"]
    return [item["alias"] for key in ("x", "y", "breakdown") for item in fields[key]]


def check(oo: OpenObserve, dashboard: dict, hours: int) -> int:
    """逐个面板跑一遍 SQL：能跑通、返回的列里有面板用到的列就算过。返回出错的面板数（无数据不算错）。"""
    end = int(time.time() * 1_000_000)
    start = end - hours * 3600 * 1_000_000
    failed, empty, total = 0, 0, 0
    for tab in dashboard["tabs"]:
        print(f"[{tab['name']}]")
        for item in tab["panels"]:
            total += 1
            query = item["queries"][0]
            body = {"query": {"sql": query["query"], "start_time": start, "end_time": end,
                              "from": 0, "size": 1000}}
            status, data = oo.call("POST", f"/_search?type={query['fields']['stream_type']}", body)
            hits, problem = [], ""
            if status != 200 or not isinstance(data, dict):
                problem = f"http {status} {str(data)[:200]}"
            elif data.get("code") not in (None, 200):
                problem = f"{data.get('code')} {data.get('message', '')}"
            else:
                hits = data.get("hits") or []
                # OpenObserve 会把值为空的字段整个省掉，所以只要有一行带这个列就算 SQL 里有它
                keys = set()
                for hit in hits:
                    keys.update(hit.keys())
                missing = [alias for alias in panel_aliases(item) if alias not in keys]
                if missing:
                    problem = f"SQL 结果里没有这些列：{missing}"
            mark = "ok    "
            if not hits:
                mark = "无数据"
            if problem:
                failed += 1
                print(f"  !! {item['id']} {item['title']}：{problem}")
            else:
                if not hits:
                    empty += 1
                print(f"  {mark} {item['id']} {item['title']}（{len(hits)} 行）")
    print(f"共 {total} 个面板：{total - failed - empty} 个有数据，{empty} 个当前时间范围内无数据，{failed} 个出错")
    return failed


def main() -> int:
    parser = argparse.ArgumentParser(description="OpenObserve 监控仪表盘：定义 → 导入 → 核对")
    parser.add_argument("--print", action="store_true", help="只输出仪表盘 JSON")
    parser.add_argument("--apply", action="store_true", help="导入到 OpenObserve（没有就新建，有就覆盖）")
    parser.add_argument("--check", action="store_true", help="逐个面板核对查询")
    parser.add_argument("--hours", type=int, default=24, help="核对时查最近多少小时（默认 24，和仪表盘默认时间范围一致）")
    args = parser.parse_args()

    env = load_env()
    dashboard = build_dashboard(env.get("OO_TRACE_STREAM", "default"), env.get("OO_LOG_STREAM", "springai_rag_logs"))
    if args.print:
        # 直接写 UTF-8 字节：重定向到文件时不随控制台编码变
        sys.stdout.buffer.write(json.dumps(dashboard, ensure_ascii=False, indent=2).encode("utf-8") + b"\n")
        return 0
    if not args.apply and not args.check:
        parser.print_help()
        return 2

    sys.stdout.reconfigure(errors="replace")
    user, password = env.get("OO_USERNAME", ""), env.get("OO_PASSWORD", "")
    if not user or not password:
        raise SystemExit("没有 OpenObserve 账号：请在 .env 或环境变量里设置 OO_USERNAME / OO_PASSWORD")
    oo = OpenObserve(env.get("OPENOBSERVE_URL", "http://localhost:5080/api/default"), user, password)
    if args.apply:
        print(apply(oo, dashboard))
    return 1 if check(oo, dashboard, args.hours) else 0


if __name__ == "__main__":
    sys.exit(main())
