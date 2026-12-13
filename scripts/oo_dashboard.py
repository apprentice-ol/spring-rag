#!/usr/bin/env python3
"""OpenObserve 监控仪表盘：定义 → 导入 → 核对。

内置的仪表盘（按标题认同一个，改了定义重跑就是覆盖更新）：
  「RAG 平台监控」  平台自身的运行数据，来自它上报的两个流：链路流 default（traces：耗时 / 状态 /
                   LLM token 与费用 / 检索步骤）和日志流 springai_rag_logs（级别 / 正文）。
                   四个标签页：概览、对话链路、LLM 与检索、日志。
  「系统状态监控」  主机、Docker 容器、PostgreSQL、Redis、应用进程、服务探测的运行状态，数据是指标流
                   （metrics）：系统指标采集器 docker/metrics-collector 采的，加上应用自己上报的 Micrometer 指标。
                   六个标签页：概览、主机资源、容器、PostgreSQL、Redis、应用进程。

为什么要用脚本建：面板要写成 OpenObserve 的仪表盘结构（v8：分标签页，每个面板带 SQL 和 X / Y / 分组字段），
在页面上逐个点太慢，也没法进仓库。

用法：
    python scripts/oo_dashboard.py --print                  # 只输出全部仪表盘的 JSON，不连 OpenObserve
    python scripts/oo_dashboard.py --apply                  # 全部导入（没有就新建，有就覆盖）
    python scripts/oo_dashboard.py --apply --check          # 导入后逐个面板核对：查询能跑通、SQL 里有面板用到的列
    python scripts/oo_dashboard.py --check                  # 只核对不导入
    以上都可以加 --only 平台 / --only 系统，只处理标题含这个词的仪表盘

地址与账号取 .env：OPENOBSERVE_URL（默认 http://127.0.0.1:5080/api/default）、OO_USERNAME、OO_PASSWORD；
环境变量优先于 .env，所以指向别的环境时在命令前直接加变量即可。流名可用 OO_TRACE_STREAM / OO_LOG_STREAM 覆盖。
凭据只在进程内使用，不落盘、不打印。

兼容的版本：OpenObserve v1.1.2 和 v1.2.0（仪表盘都是 v8 结构）。SQL 按 v1.1.2 的限制写，两版都能跑：
GROUP BY 里要写原始列或表达式，不能写 SELECT 里起的别名（v1.1.2 的查询引擎会把别名当成不存在的一列）；
几个流合在一起算时用 UNION ALL 纵向拼、再按来源做条件聚合，不做 JOIN（v1.1.2 里 JOIN 出来的派生表字段名有歧义）。
显示单位（MB、%、每分钟）都在 SQL 里算好，不用面板的「单位」设置（两版的单位换算实现不同）。
"""
from __future__ import annotations

import argparse
import base64
import json
import os
import re
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent

# 默认连本机。不用 localhost：Windows 上它先解析成 IPv6，Docker 的端口映射在 IPv6 上不回应，
# 每个请求都要挂 21 秒再回落到 IPv4（2026-12-05 实测）；127.0.0.1 直接走 IPv4。
DEFAULT_URL = "http://127.0.0.1:5080/api/default"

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

def field(alias: str, label: str, is_time: bool = False, column: str | None = None) -> dict:
    """自定义 SQL 面板的轴字段：alias 是 SQL 里的列名（取数用），label 是图例 / 表头显示的中文名。

    is_time：这一列是时间（微秒时间戳）。标了之后表格才会把它显示成日期时间，否则是一串原始数字。
    column：取数用的列名和别名不同时才写（在页面上手动改过别名的字段会是这样），不写就和别名相同。
    """
    return {
        "type": "custom",
        "label": label,
        "alias": alias,
        "column": column or alias,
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


def kpi(pid: str, title: str, sql: str, stream: str, stream_type: str, decimals: int, w: int = CARD_W) -> dict:
    """统计卡片：SQL 只需返回一列 v。"""
    return panel(pid, "metric", title, sql, stream, stream_type, [], [field("v", title)],
                 w, CARD_H, config={"show_legends": False, "legends_position": "bottom"},
                 decimals=decimals)


def chart(pid: str, ptype: str, title: str, sql: str, t: str, x: list, y: list, w: int, h: int,
          breakdown: list | None = None, decimals: int = 0) -> dict:
    return panel(pid, ptype, title, sql, t, "traces", x, y, w, h, breakdown=breakdown,
                 config={"show_legends": True, "legends_position": "bottom"}, decimals=decimals)


def table(pid: str, title: str, sql: str, stream: str, stream_type: str, columns: list,
          w: int, h: int, decimals: int = 0, wrap: bool = False) -> dict:
    """表格：第一列放 X，其余列放 Y，表头用 columns 里的中文名；名为 _timestamp 的列按时间显示。
    columns 每项是 (列名, 中文表名)，可以带第三项：True / False 表示是不是时间；写成字符串表示是时间、且取数用的列名是这个字符串。"""
    fields = []
    for col in columns:
        source = col[2] if len(col) == 3 else None
        fields.append(field(col[0], col[1], col[0] == "_timestamp" or bool(source), column=source or None))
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
              f"SELECT histogram(_timestamp) AS t, count(*) AS cnt FROM {t} WHERE {CHAT_WHERE} "
              "GROUP BY histogram(_timestamp) ORDER BY t",
              t, [time_col()], [field("cnt", "请求数")], HALF_W, CHART_H),
        chart("ov_chat_latency", "line", "对话耗时趋势（平均 / P95，ms）",
              f"SELECT histogram(_timestamp) AS t, round(avg(duration) / 1000, 1) AS avg_ms, "
              f"round(approx_percentile_cont(duration, 0.95) / 1000, 1) AS p95_ms "
              f"FROM {t} WHERE {CHAT_WHERE} GROUP BY histogram(_timestamp) ORDER BY t",
              t, [time_col()], [field("avg_ms", "平均"), field("p95_ms", "P95")], HALF_W, CHART_H, decimals=1),
        panel("ov_log_trend", "area-stacked", "日志量趋势（按级别）",
              f"SELECT histogram(_timestamp) AS t, severity AS level, count(*) AS cnt FROM {l} "
              "GROUP BY histogram(_timestamp), severity ORDER BY t",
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
              f"FROM {t} WHERE customer_platform_step != '' GROUP BY {SHORT_STEP} ORDER BY avg_ms DESC LIMIT 25",
              t, [field("step", "")], [field("avg_ms", "平均耗时(ms)")], HALF_W, 20, decimals=1),
        table("chat_step_table", "步骤耗时明细",
              f"SELECT customer_platform_step AS step, count(*) AS calls, round(avg(duration) / 1000, 1) AS avg_ms, "
              f"round(approx_percentile_cont(duration, 0.95) / 1000, 1) AS p95_ms, round(max(duration) / 1000.0, 1) AS max_ms "
              f"FROM {t} WHERE customer_platform_step != '' GROUP BY customer_platform_step ORDER BY avg_ms DESC",
              t, "traces",
              [("step", "步骤"), ("calls", "次数"), ("avg_ms", "平均(ms)"), ("p95_ms", "P95(ms)"), ("max_ms", "最大(ms)")],
              HALF_W, 20),
        chart("chat_step_trend", "line", "步骤耗时趋势（平均 ms）",
              f"SELECT histogram(_timestamp) AS t, {SHORT_STEP} AS step, "
              f"round(avg(duration) / 1000, 1) AS avg_ms "
              f"FROM {t} WHERE customer_platform_step IN ({MAIN_STEPS}) "
              f"GROUP BY histogram(_timestamp), {SHORT_STEP} ORDER BY t",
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
              f"FROM {t} WHERE {LLM_WHERE} GROUP BY gen_ai_request_model ORDER BY calls DESC",
              t, "traces",
              [("model", "模型"), ("calls", "调用次数"), ("input_tokens", "输入 tokens"),
               ("output_tokens", "输出 tokens"), ("total_tokens", "总 tokens")],
              HALF_W, 12),
        table("llm_usage_cost", "模型耗时与费用",
              f"SELECT gen_ai_request_model AS model, round(sum(gen_ai_usage_cost), 2) AS cost, "
              f"round(avg(duration) / 1000, 1) AS avg_ms, round(approx_percentile_cont(duration, 0.95) / 1000, 1) AS p95_ms, "
              f"round(max(duration) / 1000.0, 1) AS max_ms "
              f"FROM {t} WHERE {LLM_WHERE} GROUP BY gen_ai_request_model ORDER BY cost DESC",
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
              "GROUP BY gen_ai_request_model ORDER BY calls DESC",
              t, [field("model", "模型")], [field("calls", "调用次数")], THIRD_W, CHART_H),
        chart("llm_tokens_donut", "donut", "Token 占比（按模型）",
              f"SELECT gen_ai_request_model AS model, sum(gen_ai_usage_total_tokens) AS tokens FROM {t} "
              f"WHERE {LLM_WHERE} GROUP BY gen_ai_request_model ORDER BY tokens DESC",
              t, [field("model", "模型")], [field("tokens", "tokens")], THIRD_W, CHART_H),
        # 横向柱状图的类目轴不写轴名：写了会被图表顶部裁掉，只剩半个字
        chart("llm_latency_bar", "h-bar", "模型平均耗时(ms)",
              f"SELECT gen_ai_request_model AS model, round(avg(duration) / 1000, 1) AS avg_ms FROM {t} "
              f"WHERE {LLM_WHERE} GROUP BY gen_ai_request_model ORDER BY avg_ms DESC",
              t, [field("model", "")], [field("avg_ms", "平均耗时(ms)")], THIRD_W, CHART_H, decimals=1),
        chart("llm_cost_trend", "area-stacked", "LLM 费用趋势（按模型，元）",
              f"SELECT histogram(_timestamp) AS t, gen_ai_request_model AS model, round(sum(gen_ai_usage_cost), 2) AS cost "
              f"FROM {t} WHERE {LLM_WHERE} GROUP BY histogram(_timestamp), gen_ai_request_model ORDER BY t",
              t, [time_col()], [field("cost", "费用(元)")], HALF_W, CHART_H,
              breakdown=[field("model", "模型")], decimals=2),
        chart("llm_token_trend", "area-stacked", "Token 用量趋势（按模型）",
              f"SELECT histogram(_timestamp) AS t, gen_ai_request_model AS model, sum(gen_ai_usage_total_tokens) AS tokens "
              f"FROM {t} WHERE {LLM_WHERE} GROUP BY histogram(_timestamp), gen_ai_request_model ORDER BY t",
              t, [time_col()], [field("tokens", "tokens")], HALF_W, CHART_H,
              breakdown=[field("model", "模型")]),
        chart("llm_latency_trend", "line", "LLM 调用耗时趋势（平均 ms，按模型）",
              f"SELECT histogram(_timestamp) AS t, gen_ai_request_model AS model, round(avg(duration) / 1000, 1) AS avg_ms "
              f"FROM {t} WHERE {LLM_WHERE} GROUP BY histogram(_timestamp), gen_ai_request_model ORDER BY t",
              t, [time_col()], [field("avg_ms", "平均耗时(ms)")], HALF_W, CHART_H,
              breakdown=[field("model", "模型")], decimals=1),
        chart("rag_channel_trend", "line", "检索通道耗时趋势（平均 ms）",
              f"SELECT histogram(_timestamp) AS t, {SHORT_STEP} AS step, "
              f"round(avg(duration) / 1000, 1) AS avg_ms "
              f"FROM {t} WHERE customer_platform_step IN ('rag.channel.vector', 'rag.channel.keyword', "
              f"'rag.postproc.rerank') GROUP BY histogram(_timestamp), {SHORT_STEP} ORDER BY t",
              t, [time_col()], [field("avg_ms", "平均耗时(ms)")], HALF_W, CHART_H,
              breakdown=[field("step", "步骤")], decimals=1),
    ]


def log_panels(l: str) -> list:
    kinds = " ".join(f"WHEN {condition} THEN '{name}'" for name, condition in LOG_KINDS)
    return [
        panel("log_trend", "area-stacked", "日志量趋势（按级别）",
              f"SELECT histogram(_timestamp) AS t, severity AS level, count(*) AS cnt FROM {l} "
              "GROUP BY histogram(_timestamp), severity ORDER BY t",
              l, "logs", [time_col()], [field("cnt", "日志数")], HALF_W, CHART_H,
              breakdown=[field("level", "级别")], config={"show_legends": True}, decimals=0),
        panel("log_kind", "pie", "日志类别占比",
              f"SELECT CASE {kinds} ELSE '其他' END AS kind, count(*) AS cnt FROM {l} GROUP BY 1 ORDER BY cnt DESC",
              l, "logs", [field("kind", "类别")], [field("cnt", "日志数")], HALF_W, CHART_H,
              config={"show_legends": True, "legends_position": "right"}),
        table("log_warn", "WARN / ERROR 日志（最近 100 条）",
              f"SELECT _timestamp, severity, substr(body, 1, 400) AS body, trace_id FROM {l} "
              "WHERE severity IN ('WARN', 'ERROR') ORDER BY _timestamp DESC LIMIT 100",
              l, "logs",
              [("_timestamp", "时间"), ("severity", "级别"), ("body", "正文"), ("trace_id", "Trace ID")],
              FULL_W, 30, wrap=True),
        table("log_warn_top", "WARN / ERROR 来源 Top 20",
              # 时间列的别名是 ts（页面上手动改过，服务器上保存的就是这样），取数仍然用 _timestamp
              f"SELECT substr(body, 1, 160) AS body, severity, count(*) AS cnt, max(_timestamp) AS ts "
              f"FROM {l} WHERE severity IN ('WARN', 'ERROR') GROUP BY body, severity ORDER BY cnt DESC LIMIT 20",
              l, "logs",
              [("body", "正文"), ("severity", "级别"), ("cnt", "次数"), ("ts", "最近出现", "_timestamp")],
              FULL_W, CHART_H, wrap=True),
        table("log_latest", "最新日志（最近 100 条）",
              f"SELECT _timestamp, severity, substr(body, 1, 300) AS body, trace_id FROM {l} "
              "ORDER BY _timestamp DESC LIMIT 100",
              l, "logs",
              [("_timestamp", "时间"), ("severity", "级别"), ("body", "正文"), ("trace_id", "Trace ID")],
              FULL_W, 30, wrap=True),
    ]


# ---------------------------------------------------------------- 系统状态监控
# 数据来自两处：系统指标采集器（docker/metrics-collector，30 秒一次：主机 / 容器 / PostgreSQL / Redis / 服务探测）
# 和应用自己上报的 Micrometer 指标（60 秒一次：JVM / 连接池 / HTTP / 日志计数）。
# 指标流是一个指标一个流，每一行是一次采样：value 是值，其余列是标签。时间类的量在这个版本里都以毫秒计
# （GC 暂停、进程运行时长等），使用率是 0~1 的小数，字节数是原始字节。

SYSTEM_TITLE = "系统状态监控"
SYSTEM_DESCRIPTION = (
    "主机、Docker 容器、PostgreSQL、Redis、应用进程和服务探测的运行状态。"
    "数据来自系统指标采集器和应用自己上报的指标，每 30~60 秒采样一次，默认看最近 6 小时。"
)

# 「当前值」取所选时间范围内最后一次采样附近的 60 秒（30~60 秒采一次，能覆盖 1~3 个样本），取平均
RECENT_US = 60_000_000
GAUGE_H = 12
GAUGE_CONFIG = {"show_legends": False, "legends_position": "bottom", "axis_border_show": True, "show_symbol": True,
                "color": {"mode": "palette-classic", "fixedColor": [], "seriesBy": "last"}}
# 磁盘面板只看真实的读写文件系统（去掉 tmpfs 这类内存盘）
REAL_FS = "mode = 'rw' AND type NOT IN ('tmpfs', 'devtmpfs')"
# 磁盘读写只看整盘：分区的读写字节数已经计在整盘里，两个都画会重一倍。
# 「字母 + 数字」是整盘名后加了分区号（vda1、sda2）；「p + 数字」是 nvme / mmcblk / md 的分区（nvme0n1p1）。
# md、mmcblk、sr 自身的名字也是字母加数字，属于整盘，先排除。
WHOLE_DISK = ("device NOT LIKE 'loop%' AND NOT (regexp_like(device, 'p[0-9]+$') "
              "OR (regexp_like(device, '^[a-z]+[0-9]+$') AND device NOT LIKE 'md%' "
              "AND device NOT LIKE 'mmcblk%' AND device NOT LIKE 'sr%'))")
# 服务探测的目标按端口认：两套环境的探测地址主机名不同（本机 host.docker.internal，服务器是服务名），端口相同
SERVICE = ("CASE WHEN http_url LIKE '%:9081%' THEN '应用' WHEN http_url LIKE '%:5080%' "
           "THEN 'OpenObserve' ELSE '对象存储' END")

# 采集器给的英文状态值，在图例里换成中文。分组仍然用原来的列，所以是 SELECT 里用 CASE 起一个新列名 name
CPU_STATES = {"user": "用户", "system": "系统", "wait": "IO 等待", "nice": "低优先级", "interrupt": "硬中断",
              "softirq": "软中断", "steal": "被宿主机占用"}
MEM_STATES = {"used": "已用", "cached": "缓存", "buffered": "缓冲", "free": "空闲"}
SWAP_STATES = {"used": "已用", "free": "空闲"}
DISK_DIRECTIONS = {"read": "读", "write": "写"}
NET_DIRECTIONS = {"receive": "收", "transmit": "发"}
THREAD_STATES = {"runnable": "运行", "waiting": "等待", "timed-waiting": "限时等待", "blocked": "阻塞",
                 "new": "新建", "terminated": "已结束"}


def label_sql(column: str, names: dict) -> str:
    """把一列里的英文值换成中文；没列到的原样保留。"""
    cases = " ".join(f"WHEN '{key}' THEN '{text}'" for key, text in names.items())
    return f"CASE {column} {cases} ELSE {column} END"

SYSTEM_NOTE = (
    "- **数据来源**：采集器（主机 / 容器 / PostgreSQL / Redis / 服务探测，30 秒一次）和应用自己上报的指标"
    "（JVM / 连接池 / HTTP / 日志计数，60 秒一次）。\n"
    "- **当前值**取最后一次采样；「每分钟」类的量按相邻两次采样的差和时间差算。\n"
    "- 容器 CPU 100% 表示占满 1 个核（同 `docker stats`）；没设内存上限的容器，「上限」一栏是宿主机的总内存。\n"
    "- 命中率在所选时间内没有任何读取时是空的；采集器看不到宿主机的 TCP 连接，所以没有连接数的面板。\n"
    "- Docker Desktop 上，主机指标读到的是 Docker 的那台虚拟机，不是 Windows 本身。\n"
    "- 主机 / 容器 / PostgreSQL / Redis 的面板是空的，说明采集器没在跑：项目根目录执行 "
    "`docker compose -f docker/docker-compose.yml up -d --no-deps metrics-collector`（服务器把文件换成 "
    "`docker-compose.dev.yml`）。"
)


def recent(stream: str, us: int = RECENT_US) -> str:
    """「当前值」的时间条件：这个流在所选时间范围内的最后 us 微秒。"""
    return f'_timestamp >= (SELECT max(_timestamp) - {us} FROM "{stream}")'


def union(parts: list, us: int | None = RECENT_US) -> str:
    """把几个指标流纵向拼成一张表：列是 _timestamp、kind（这一行来自哪个流）、value 和附加列。
    parts 每项是 (流名, kind) 或 (流名, kind, 附加条件, 附加列)。us 为空时不限时间，由页面选的范围决定。"""
    rows = []
    for part in parts:
        stream, kind = part[0], part[1]
        if len(part) == 2:
            where, extra = "", ""
        elif len(part) == 4:
            where, extra = part[2], part[3]
        else:
            # 三项的写法不合法：以前会悄悄丢掉第三项（过滤条件），面板数值就错了
            raise ValueError(f"union 的每一项要是 (流名, kind) 或 (流名, kind, 附加条件, 附加列)：{part[:2]}")
        conditions = [item for item in (where, recent(stream, us) if us else "") if item]
        columns = ', ' + extra if extra else ''
        rows.append(f"SELECT _timestamp, '{kind}' AS kind, value{columns} FROM \"{stream}\""
                    + (f' WHERE {" AND ".join(conditions)}' if conditions else ''))
    return ' UNION ALL '.join(rows)


def with_delta(source: str, by: str) -> str:
    """累计值的每个序列和上一个样本相比的增量 d、两个样本的时间差 dt（秒）。by 是区分序列的列，source 带查询。"""
    return (f"SELECT *, value - lag(value) OVER (PARTITION BY {by} ORDER BY _timestamp) AS d, "
            f"(_timestamp - lag(_timestamp) OVER (PARTITION BY {by} ORDER BY _timestamp)) / 1000000.0 AS dt "
            f"FROM ({source})")


def deltas(source: str, by: str) -> str:
    """累计值的增量：上面那张表去掉每个序列的第一行（没有上一个样本）。应用重启后计数从头开始，增量为负的样本丢掉。"""
    return f"SELECT * FROM ({with_delta(source, by)}) WHERE d IS NOT NULL AND d >= 0"


def rate_sum(when: str | None = None, decimals: int = 1) -> str:
    """一组序列在同一个时间桶里的总速率（每分钟）：增量之和 ÷ 采样间隔之和 × 60。
    每个序列各自按自己的采样间隔算，所以结果和页面的时间粒度无关。when 用来只取其中几类序列（可省）。"""
    d, dt = ("d", "dt") if when is None else (f"CASE WHEN {when} THEN d END", f"CASE WHEN {when} THEN dt END")
    return f"round(sum({d}) / sum({dt}) * 60, {decimals})"


def heap_pct_sql() -> str:
    """应用堆内存使用率：各内存区先各取平均再相除（已用 ÷ 上限），不受两个流在窗口里样本数不同的影响。"""
    heap = union([("jvm_memory_used", "used", "area = 'heap'", "id"),
                  ("jvm_memory_max", "max", "area = 'heap' AND value > 0", "id")])
    return ("SELECT round(100.0 * sum(u) / sum(m), 1) AS v FROM (SELECT id, "
            "avg(CASE WHEN kind = 'used' THEN value END) AS u, avg(CASE WHEN kind = 'max' THEN value END) AS m "
            f"FROM ({heap}) GROUP BY id)")


def gauge(pid: str, title: str, sql: str, stream: str, decimals: int = 1) -> dict:
    # 仪表盘卡片一行放 3 个（192 ÷ 3 = 64）：放 6 个时每个太窄，标题会被截成「主机 CPU…」
    return panel(pid, "gauge", title, sql, stream, "metrics", [], [field("v", title)], THIRD_W, GAUGE_H,
                 config=GAUGE_CONFIG, decimals=decimals)


def mkpi(pid: str, title: str, sql: str, stream: str, decimals: int = 0) -> dict:
    return kpi(pid, title, sql, stream, "metrics", decimals, THIRD_W)


def mchart(pid: str, ptype: str, title: str, sql: str, stream: str, series: list, w: int, h: int,
           breakdown: tuple | None = None, decimals: int = 0, config: dict | None = None) -> dict:
    """指标趋势图：X 是时间；series 是 [(列名, 图例)]，breakdown 是 (列名, 图例)。"""
    # 只有一条序列、又按一列分组时，图例显示的是分组的值，序列自己的名字只会被当成纵轴名画出来（三个字以上会被裁掉），留空
    names = [(alias, "" if breakdown and len(series) == 1 else label) for alias, label in series]
    return panel(pid, ptype, title, sql, stream, "metrics", [time_col()], [field(alias, label) for alias, label in names],
                 w, h, breakdown=[field(breakdown[0], breakdown[1])] if breakdown else [], decimals=decimals,
                 config={"show_legends": True, "legends_position": "bottom", **(config or {})})


def markdown(pid: str, title: str, text: str, w: int = FULL_W, h: int = 6) -> dict:
    return {
        "id": pid, "type": "markdown", "title": title, "description": "",
        "config": dict(BASE_CONFIG),
        "queryType": "sql", "queries": [], "htmlContent": "", "customChartContent": "", "markdownContent": text,
        "layout": {"x": 0, "y": 0, "w": w, "h": h, "i": 0},
    }


def disk_table_sql() -> str:
    """各块磁盘的已用 / 可用 / 使用率。同一块盘可能挂在多个挂载点（Docker Desktop 上很常见），按设备归并。"""
    fs = "system_filesystem_usage"
    return (
        "SELECT device, min(mountpoint) AS mountpoint, min(type) AS type, "
        "round(avg(used_gb), 1) AS used_gb, round(avg(free_gb), 1) AS free_gb, round(avg(pct), 1) AS pct FROM ("
        "SELECT mountpoint, device, type, _timestamp, "
        "sum(CASE WHEN state = 'used' THEN value ELSE 0 END) / 1073741824.0 AS used_gb, "
        "sum(CASE WHEN state = 'free' THEN value ELSE 0 END) / 1073741824.0 AS free_gb, "
        "100.0 * sum(CASE WHEN state = 'used' THEN value ELSE 0 END) "
        "/ sum(CASE WHEN state IN ('used', 'free') THEN value ELSE 0 END) AS pct "
        f'FROM "{fs}" WHERE {REAL_FS} AND {recent(fs)} GROUP BY mountpoint, device, type, _timestamp) '
        "GROUP BY device ORDER BY used_gb DESC")


def disk_pct_sql() -> str:
    """最大的一块文件系统的使用率。"""
    fs, fsu = "system_filesystem_usage", "system_filesystem_utilization"
    return (
        f'SELECT round(avg(value) * 100, 1) AS v FROM "{fsu}" WHERE {REAL_FS} AND {recent(fsu)} AND device = ('
        f'SELECT device FROM (SELECT device, mountpoint, _timestamp, sum(value) AS total FROM "{fs}" '
        f"WHERE {REAL_FS} AND state IN ('used', 'free') AND {recent(fs)} GROUP BY device, mountpoint, _timestamp) "
        "GROUP BY device ORDER BY max(total) DESC LIMIT 1)")


def service_table_sql() -> str:
    """服务探测的当前结果：最近一分钟里有没有成功的探测、状态码、响应耗时。"""
    status, duration = "httpcheck_status", "httpcheck_duration"
    return (
        f"SELECT {SERVICE} AS svc, http_url AS url, "
        "CASE WHEN sum(CASE WHEN kind = 'status' AND value > 0 THEN 1 ELSE 0 END) > 0 THEN '正常' ELSE '异常' END AS health, "
        "max(http_status_code) AS code, round(avg(CASE WHEN kind = 'ms' THEN value END), 1) AS ms FROM ("
        f"SELECT _timestamp, http_url, 'status' AS kind, http_status_code, value FROM \"{status}\" "
        f"WHERE http_status_class = '2xx' AND {recent(status)} UNION ALL "
        f"SELECT _timestamp, http_url, 'ms' AS kind, '' AS http_status_code, value FROM \"{duration}\" "
        f"WHERE {recent(duration)}) GROUP BY http_url ORDER BY svc")


def system_overview_panels() -> list:
    cpu, mem = "system_cpu_utilization", "system_memory_utilization"
    load, up, procs = "system_cpu_load_average_1m", "system_uptime", "system_processes_count"
    containers, pg, rd = "container_cpu_utilization", "postgresql_backends", "redis_memory_used"
    status, duration = "httpcheck_status", "httpcheck_duration"
    pool = union([("hikaricp_connections_active", "active"), ("hikaricp_connections_max", "max")])
    cpu_mem = union([("system_cpu_utilization", "cpu", "state = 'idle'", ""),
                     ("system_memory_utilization", "mem", "state = 'used'", "")], us=None)
    return [
        markdown("sys_note", "说明", SYSTEM_NOTE, h=14),
        gauge("sys_cpu", "主机 CPU 使用率(%)",
              f"SELECT round(100 * (1 - avg(value)), 1) AS v FROM \"{cpu}\" WHERE state = 'idle' AND {recent(cpu)}", cpu),
        gauge("sys_mem", "主机内存使用率(%)",
              f"SELECT round(avg(value) * 100, 1) AS v FROM \"{mem}\" WHERE state = 'used' AND {recent(mem)}", mem),
        gauge("sys_disk", "磁盘使用率(%)", disk_pct_sql(), "system_filesystem_utilization"),
        gauge("app_heap", "应用堆内存使用率(%)", heap_pct_sql(), "jvm_memory_used"),
        gauge("app_pool", "应用连接池使用率(%)",
              "SELECT round(100.0 * avg(CASE WHEN kind = 'active' THEN value END) "
              "/ avg(CASE WHEN kind = 'max' THEN value END), 1) AS v FROM (" + pool + ")", "hikaricp_connections_active"),
        gauge("svc_ok", "服务探测成功率(%)",
              f"SELECT round(avg(value) * 100, 1) AS v FROM \"{status}\" WHERE http_status_class = '2xx' "
              f"AND {recent(status, 600_000_000)}", status),
        mkpi("sys_load", "1 分钟负载", f"SELECT round(avg(value), 2) AS v FROM \"{load}\" WHERE {recent(load)}", load, 2),
        mkpi("sys_uptime", "主机运行时长(天)",
             f"SELECT round(avg(value) / 86400, 1) AS v FROM \"{up}\" WHERE {recent(up)}", up, 1),
        mkpi("ct_count", "运行中的容器",
             f"SELECT count(DISTINCT container_name) AS v FROM \"{containers}\" WHERE {recent(containers)}", containers),
        mkpi("pg_conn", "数据库连接数", f"SELECT round(avg(value), 0) AS v FROM \"{pg}\" WHERE {recent(pg)}", pg),
        mkpi("rd_mem", "Redis 已用内存(MB)",
             f"SELECT round(avg(value) / 1048576, 2) AS v FROM \"{rd}\" WHERE {recent(rd)}", rd, 2),
        mkpi("app_cpu", "应用进程 CPU(%)",
             "SELECT round(avg(value) * 100, 2) AS v FROM \"process_cpu_usage\" "
             f"WHERE {recent('process_cpu_usage')}", "process_cpu_usage", 2),
        mkpi("sys_swap", "交换分区使用率(%)",
              "SELECT round(100.0 * sum(CASE WHEN state = 'used' THEN value ELSE 0 END) / sum(value), 1) AS v "
              f"FROM \"system_paging_usage\" WHERE {recent('system_paging_usage')}", "system_paging_usage"),
        mkpi("sys_procs", "进程数",
             f"SELECT round(sum(value) / count(DISTINCT _timestamp), 0) AS v FROM \"{procs}\" WHERE {recent(procs)}", procs),
        mkpi("app_uptime", "应用已运行(天)",
             "SELECT round(avg(value) / 86400000, 1) AS v FROM \"process_uptime\" WHERE "
             f"{recent('process_uptime')}", "process_uptime", 1),
        mkpi("app_threads", "应用线程数",
             "SELECT round(avg(value), 0) AS v FROM \"jvm_threads_live\" "
             f"WHERE {recent('jvm_threads_live')}", "jvm_threads_live"),
        mkpi("rd_keys", "Redis 键数",
             "SELECT round(sum(value) / count(DISTINCT _timestamp), 0) AS v FROM \"redis_db_keys\" "
             f"WHERE {recent('redis_db_keys')}", "redis_db_keys"),
        mkpi("svc_bad", "探测异常的服务",
             "SELECT count(*) AS v FROM (SELECT http_url FROM \"httpcheck_status\" WHERE http_status_class = '2xx' AND "
             f"{recent(status, 120_000_000)} GROUP BY http_url HAVING sum(CASE WHEN value > 0 THEN 1 ELSE 0 END) = 0)",
             status),
        table("svc_table", "服务探测", service_table_sql(), status, "metrics",
              [("svc", "服务"), ("url", "探测地址"), ("health", "状态"), ("code", "HTTP 状态码"), ("ms", "响应耗时(ms)")],
              FULL_W, 10, decimals=1),
        mchart("sys_cpu_mem_trend", "line", "主机 CPU 与内存使用率（%）",
               f"SELECT histogram(_timestamp) AS t, round(avg(CASE WHEN kind = 'cpu' THEN 1 - value END) * 100, 1) AS cpu_pct, "
               f"round(avg(CASE WHEN kind = 'mem' THEN value END) * 100, 1) AS mem_pct FROM ({cpu_mem}) "
               "GROUP BY histogram(_timestamp) ORDER BY t", cpu,
               [("cpu_pct", "CPU 使用率"), ("mem_pct", "内存使用率")], HALF_W, CHART_H, decimals=1),
        mchart("sys_svc_trend", "line", "服务可用性（%）",
               f"SELECT histogram(_timestamp) AS t, {SERVICE} AS svc, round(avg(value) * 100, 0) AS up_pct "
               f"FROM \"{status}\" WHERE http_status_class = '2xx' GROUP BY histogram(_timestamp), http_url ORDER BY t",
               status, [("up_pct", "可用率")], HALF_W, CHART_H, breakdown=("svc", "服务")),
        mchart("sys_mem_trend", "area-stacked", "主机内存构成（GB）",
               f"SELECT histogram(_timestamp) AS t, {label_sql('state', MEM_STATES)} AS name, "
               f"round(avg(value) / 1073741824.0, 1) AS gb "
               f"FROM \"system_memory_usage\" WHERE state IN ('used', 'cached', 'buffered', 'free') "
               "GROUP BY histogram(_timestamp), state ORDER BY t", "system_memory_usage",
               [("gb", "内存")], HALF_W, CHART_H, breakdown=("name", "状态"), decimals=1),
        mchart("sys_svc_ms_trend", "line", "服务探测响应耗时（ms）",
               f"SELECT histogram(_timestamp) AS t, {SERVICE} AS svc, round(avg(value), 1) AS ms "
               f"FROM \"{duration}\" GROUP BY histogram(_timestamp), http_url ORDER BY t", duration,
               [("ms", "响应耗时")], HALF_W, CHART_H, breakdown=("svc", "服务"), decimals=1),
    ]


def system_host_panels() -> list:
    cpu, mem, usage = "system_cpu_utilization", "system_memory_utilization", "system_memory_usage"
    swap, procs = "system_paging_usage", "system_processes_count"
    disk_io, net_io = "system_disk_io", "system_network_io"
    loads = union([("system_cpu_load_average_1m", "1m"), ("system_cpu_load_average_5m", "5m"),
                   ("system_cpu_load_average_15m", "15m")], us=None)
    disk_rate = deltas(union([(disk_io, "io", WHOLE_DISK, "device, direction")], us=None), "device, direction")
    paging = deltas(union([("system_paging_operations", "in", "type = 'major' AND direction = 'page_in'", ""),
                           ("system_paging_operations", "out", "type = 'major' AND direction = 'page_out'", "")],
                          us=None), "kind")
    # 采集器上报的换入 / 换出是字节数（内核的页数 × 页大小），不是次数
    net_rate = deltas(union([(net_io, "io", "device != 'lo'", "device, direction")], us=None), "device, direction")
    return [
        mchart("host_cpu_states", "area-stacked", "主机 CPU 使用率（按状态，%）",
               f"SELECT histogram(_timestamp) AS t, {label_sql('state', CPU_STATES)} AS name, "
               f"round(avg(value) * 100, 2) AS pct FROM \"{cpu}\" "
               "WHERE state != 'idle' GROUP BY histogram(_timestamp), state ORDER BY t", cpu,
               [("pct", "使用率")], HALF_W, CHART_H, breakdown=("name", "状态"), decimals=2),
        mchart("host_cpu", "line", "主机 CPU 忙碌率与 IO 等待（%）",
               f"SELECT histogram(_timestamp) AS t, round(100 * (1 - avg(CASE WHEN state = 'idle' THEN value END)), 1) AS busy_pct, "
               f"round(100 * avg(CASE WHEN state = 'wait' THEN value END), 2) AS iowait_pct FROM \"{cpu}\" "
               "GROUP BY histogram(_timestamp) ORDER BY t", cpu,
               [("busy_pct", "忙碌率"), ("iowait_pct", "IO 等待")], HALF_W, CHART_H, decimals=2),
        mchart("host_mem", "area-stacked", "主机内存构成（GB）",
               f"SELECT histogram(_timestamp) AS t, {label_sql('state', MEM_STATES)} AS name, "
               f"round(avg(value) / 1073741824.0, 1) AS gb FROM \"{usage}\" "
               "WHERE state IN ('used', 'cached', 'buffered', 'free') GROUP BY histogram(_timestamp), state ORDER BY t",
               usage, [("gb", "内存")], HALF_W, CHART_H, breakdown=("name", "状态"), decimals=1),
        mchart("host_mem_pct", "line", "主机内存使用率（%）",
               f"SELECT histogram(_timestamp) AS t, round(avg(value) * 100, 1) AS pct FROM \"{mem}\" "
               "WHERE state = 'used' GROUP BY histogram(_timestamp) ORDER BY t", mem,
               [("pct", "使用率")], HALF_W, CHART_H, decimals=1),
        mchart("host_load", "line", "主机负载（1 / 5 / 15 分钟）",
               "SELECT histogram(_timestamp) AS t, round(avg(CASE WHEN kind = '1m' THEN value END), 2) AS load_1m, "
               "round(avg(CASE WHEN kind = '5m' THEN value END), 2) AS load_5m, "
               "round(avg(CASE WHEN kind = '15m' THEN value END), 2) AS load_15m "
               f"FROM ({loads}) GROUP BY histogram(_timestamp) ORDER BY t", "system_cpu_load_average_1m",
               [("load_1m", "1 分钟"), ("load_5m", "5 分钟"), ("load_15m", "15 分钟")], HALF_W, CHART_H, decimals=2),
        mchart("host_swap", "line", "交换分区（MB）",
               f"SELECT histogram(_timestamp) AS t, {label_sql('state', SWAP_STATES)} AS name, "
               f"round(avg(value) / 1048576, 0) AS mb FROM \"{swap}\" "
               "GROUP BY histogram(_timestamp), state ORDER BY t", swap,
               [("mb", "交换分区")], HALF_W, CHART_H, breakdown=("name", "状态")),
        mchart("host_disk_io", "line", "磁盘读写速率（KB/s）",
               f"SELECT histogram(_timestamp) AS t, device || ' ' || {label_sql('direction', DISK_DIRECTIONS)} AS io, "
               "round(sum(d) / sum(dt) / 1024, 2) AS kbps FROM (" + disk_rate + ") "
               "GROUP BY histogram(_timestamp), device, direction ORDER BY t", disk_io,
               [("kbps", "读写速率")], HALF_W, CHART_H, breakdown=("io", "设备"), decimals=2),
        mchart("host_net_io", "line", "网络收发速率（KB/s）",
               f"SELECT histogram(_timestamp) AS t, device || ' ' || {label_sql('direction', NET_DIRECTIONS)} AS io, "
               "round(sum(d) / sum(dt) / 1024, 1) AS kbps FROM (" + net_rate + ") "
               "GROUP BY histogram(_timestamp), device, direction ORDER BY t", net_io,
               [("kbps", "收发速率")], HALF_W, CHART_H, breakdown=("io", "网卡"), decimals=1),
        mchart("host_paging", "line", "交换分区换入 / 换出（KB/s）",
               "SELECT histogram(_timestamp) AS t, round(sum(CASE WHEN kind = 'in' THEN d ELSE 0 END) / "
               "sum(CASE WHEN kind = 'in' THEN dt ELSE 0 END) / 1024, 1) AS swap_in_kbs, "
               "round(sum(CASE WHEN kind = 'out' THEN d ELSE 0 END) / sum(CASE WHEN kind = 'out' THEN dt ELSE 0 END) / 1024, 1) "
               "AS swap_out_kbs FROM (" + paging + ") GROUP BY histogram(_timestamp) ORDER BY t", "system_paging_operations",
               [("swap_in_kbs", "换入"), ("swap_out_kbs", "换出")], FULL_W, CHART_H, decimals=1),
        table("host_disk_table", "磁盘（按设备）", disk_table_sql(), "system_filesystem_usage", "metrics",
              [("mountpoint", "挂载点"), ("device", "设备"), ("type", "文件系统"),
               ("used_gb", "已用(GB)"), ("free_gb", "可用(GB)"), ("pct", "使用率(%)")],
              FULL_W, CHART_H, decimals=1),
    ]


def system_container_panels() -> list:
    cpu, mem, limit = "container_cpu_utilization", "container_memory_usage_total", "container_memory_usage_limit"
    name = "container_name"
    latest = union([(cpu, "cpu", "", "container_image_name, container_name"),
                    (mem, "mem", "", "'', container_name"), (limit, "limit", "", "'', container_name")])
    return [
        table("ct_table", "容器资源（当前）",
              f"SELECT container_name AS name, min(CASE WHEN kind = 'cpu' THEN container_image_name END) AS image, "
              "round(avg(CASE WHEN kind = 'cpu' THEN value END), 2) AS cpu_pct, "
              "round(avg(CASE WHEN kind = 'mem' THEN value END) / 1073741824.0, 2) AS mem_gb, "
              "round(max(CASE WHEN kind = 'limit' THEN value END) / 1073741824.0, 2) AS limit_gb "
              f"FROM ({latest}) GROUP BY container_name ORDER BY mem_gb DESC", cpu, "metrics",
              [("name", "容器"), ("image", "镜像"), ("cpu_pct", "CPU 占用(%)"), ("mem_gb", "内存(GB)"),
               ("limit_gb", "内存上限(GB)")], FULL_W, CHART_H, decimals=2),
        panel("ct_cpu_bar", "h-bar", "容器 CPU 占用排行(%)",
              f"SELECT container_name AS name, round(avg(value), 2) AS cpu_pct FROM \"{cpu}\" WHERE {recent(cpu)} "
              f"GROUP BY container_name ORDER BY cpu_pct DESC LIMIT 15", cpu, "metrics", [field("name", "")],
              [field("cpu_pct", "CPU 占用(%)")], THIRD_W, 20, config={"show_legends": True, "legends_position": "bottom"},
              decimals=2),
        panel("ct_mem_bar", "h-bar", "容器内存占用排行(MB)",
              f"SELECT container_name AS name, round(avg(value) / 1048576, 0) AS mem_mb FROM \"{mem}\" WHERE {recent(mem)} "
              f"GROUP BY container_name ORDER BY mem_mb DESC LIMIT 15", mem, "metrics", [field("name", "")],
              [field("mem_mb", "内存(MB)")], THIRD_W, 20, config={"show_legends": True, "legends_position": "bottom"}),
        mchart("ct_count_trend", "line", "运行中的容器数",
               f"SELECT histogram(_timestamp) AS t, count(DISTINCT container_name) AS cnt FROM \"{cpu}\" "
               "GROUP BY histogram(_timestamp) ORDER BY t", cpu, [("cnt", "容器数")], THIRD_W, 20),
        mchart("ct_cpu_trend", "line", "容器 CPU 占用趋势（%）",
               f"SELECT histogram(_timestamp) AS t, {name}, round(avg(value), 2) AS cpu_pct FROM \"{cpu}\" "
               f"GROUP BY histogram(_timestamp), {name} ORDER BY t", cpu, [("cpu_pct", "CPU 占用(%)")],
               HALF_W, CHART_H, breakdown=(name, "容器"), decimals=2),
        mchart("ct_mem_trend", "line", "容器内存趋势（MB）",
               f"SELECT histogram(_timestamp) AS t, {name}, round(avg(value) / 1048576, 0) AS mem_mb FROM \"{mem}\" "
               f"GROUP BY histogram(_timestamp), {name} ORDER BY t", mem, [("mem_mb", "内存(MB)")],
               HALF_W, CHART_H, breakdown=(name, "容器")),
    ]


def system_postgres_panels() -> list:
    backends, max_conn = "postgresql_backends", "postgresql_connection_max"
    size, tables, blocks = "postgresql_db_size", "postgresql_table_count", "postgresql_blocks_read"
    commits, rollbacks = "postgresql_commits", "postgresql_rollbacks"
    by = "postgresql_table_name, source"
    hit_ratio = "round(100.0 * sum(CASE WHEN source LIKE '%hit' THEN d ELSE 0 END) / sum(d), 2)"
    hit_now = deltas(union([(blocks, "blk", "", by)], us=3600_000_000), by)
    hit_trend = deltas(union([(blocks, "blk", "", by)], us=None), by)
    blocks_now = deltas(union([(blocks, "blk", "", by)], us=None), by)
    txn = deltas(union([(commits, "commit"), (rollbacks, "rollback")], us=None), "kind")
    txn_now = deltas(union([(commits, "commit")], us=600_000_000), "kind")
    pool = union([("hikaricp_connections_active", "active"), ("hikaricp_connections_idle", "idle"),
                  ("hikaricp_connections_pending", "pending")], us=None)
    acquire = union([("hikaricp_connections_acquire_sum", "sum", "", "start_time"),
                     ("hikaricp_connections_acquire_count", "cnt", "", "start_time")], us=None)
    return [
        mkpi("pg_conn2", "连接数", f"SELECT round(avg(value), 0) AS v FROM \"{backends}\" WHERE {recent(backends)}", backends),
        mkpi("pg_max", "最大连接数",
             f"SELECT round(avg(value), 0) AS v FROM \"{max_conn}\" WHERE {recent(max_conn)}", max_conn),
        mkpi("pg_hit", "缓存命中率(%，近 1 小时；没有读取时为空)", f"SELECT {hit_ratio} AS v FROM ({hit_now})", blocks, 2),
        mkpi("pg_size", "数据库大小(GB)",
             f"SELECT round(max(value) / 1073741824.0, 2) AS v FROM \"{size}\" WHERE {recent(size)}", size, 2),
        mkpi("pg_tables", "表数量", f"SELECT round(avg(value), 0) AS v FROM \"{tables}\" WHERE {recent(tables)}", tables),
        mkpi("pg_txn", "事务提交（次/分，最近 10 分钟）", f"SELECT {rate_sum()} AS v FROM ({txn_now})", commits, 1),
        mchart("pg_txn_trend", "line", "事务（提交 / 回滚，次/分）",
               "SELECT histogram(_timestamp) AS t, " + rate_sum("kind = 'commit'") + " AS commits_per_min, "
               + rate_sum("kind = 'rollback'") + " AS rollbacks_per_min FROM (" + txn + ") "
               "GROUP BY histogram(_timestamp) ORDER BY t", commits,
               [("commits_per_min", "提交"), ("rollbacks_per_min", "回滚")], HALF_W, CHART_H, decimals=1),
        mchart("pg_hit_trend", "line", "缓存命中率（%）",
               f"SELECT histogram(_timestamp) AS t, {hit_ratio} AS hit_pct FROM ({hit_trend}) "
               "GROUP BY histogram(_timestamp) ORDER BY t", blocks, [("hit_pct", "命中率")], HALF_W, CHART_H, decimals=2),
        mchart("pg_conn_trend", "line", "连接数",
               f"SELECT histogram(_timestamp) AS t, round(avg(value), 1) AS conn FROM \"{backends}\" "
               "GROUP BY histogram(_timestamp) ORDER BY t", backends, [("conn", "连接数")], HALF_W, CHART_H, decimals=1),
        mchart("pg_size_trend", "line", "数据库大小（GB）",
               f"SELECT histogram(_timestamp) AS t, round(avg(value) / 1073741824.0, 2) AS size_gb FROM \"{size}\" "
               "GROUP BY histogram(_timestamp) ORDER BY t", size, [("size_gb", "大小")], HALF_W, CHART_H, decimals=2),
        mchart("pg_blocks_trend", "line", "缓冲命中与磁盘读取（次/分）",
               "SELECT histogram(_timestamp) AS t, "
               "round(sum(CASE WHEN source LIKE '%hit' THEN d ELSE 0 END) "
               "/ sum(CASE WHEN source LIKE '%hit' THEN dt END) * 60, 1) AS hit_per_min, "
               "round(sum(CASE WHEN source LIKE '%read' THEN d ELSE 0 END) "
               "/ sum(CASE WHEN source LIKE '%read' THEN dt END) * 60, 1) AS read_per_min FROM (" + blocks_now + ") "
               "GROUP BY histogram(_timestamp) ORDER BY t", blocks,
               [("hit_per_min", "缓冲命中"), ("read_per_min", "磁盘读取")], HALF_W, CHART_H, decimals=1),
        mchart("pool_trend", "line", "应用连接池（活跃 / 空闲 / 等待）",
               "SELECT histogram(_timestamp) AS t, round(avg(CASE WHEN kind = 'active' THEN value END), 1) AS active, "
               "round(avg(CASE WHEN kind = 'idle' THEN value END), 1) AS idle, "
               "round(avg(CASE WHEN kind = 'pending' THEN value END), 1) AS pending FROM (" + pool + ") "
               "GROUP BY histogram(_timestamp) ORDER BY t", "hikaricp_connections_active",
               [("active", "活跃"), ("idle", "空闲"), ("pending", "等待")], HALF_W, CHART_H, decimals=1),
        mchart("pool_acquire_trend", "line", "应用获取数据库连接的平均耗时（ms）",
               "SELECT histogram(_timestamp) AS t, round(sum(CASE WHEN kind = 'sum' THEN d END) "
               "/ sum(CASE WHEN kind = 'cnt' THEN d END), 2) AS mean_ms FROM (" + deltas(acquire, "kind, start_time") + ") "
               "GROUP BY histogram(_timestamp) ORDER BY t", "hikaricp_connections_acquire_sum",
               [("mean_ms", "平均耗时")], FULL_W, CHART_H, decimals=2),
        table("pg_table_sizes", "表大小 Top 20",
              f"SELECT replace(postgresql_table_name, 'public.', '') AS tbl, round(avg(value) / 1048576.0, 1) AS size_mb "
              f"FROM \"postgresql_table_size\" WHERE {recent('postgresql_table_size')} "
              "GROUP BY postgresql_table_name ORDER BY size_mb DESC LIMIT 20",
              "postgresql_table_size", "metrics", [("tbl", "表"), ("size_mb", "大小(MB)")], FULL_W, CHART_H, decimals=1),
    ]


def system_redis_panels() -> list:
    mem, peak, clients, keys = "redis_memory_used", "redis_memory_peak", "redis_clients_connected", "redis_db_keys"
    hits, misses, cmds = "redis_keyspace_hits", "redis_keyspace_misses", "redis_commands_processed"
    expired, evicted = "redis_keys_expired", "redis_keys_evicted"
    hit_ratio = "round(100.0 * sum(CASE WHEN kind = 'hit' THEN d ELSE 0 END) / sum(d), 2)"
    hit_now = deltas(union([(hits, "hit"), (misses, "miss")], us=3600_000_000), "kind")
    hit_trend = deltas(union([(hits, "hit"), (misses, "miss")], us=None), "kind")
    ops = deltas(union([(cmds, "cmd"), (expired, "expired"), (evicted, "evicted")], us=None), "kind")
    ops_now = deltas(union([(cmds, "cmd")], us=600_000_000), "kind")
    return [
        mkpi("rd_mem2", "已用内存(MB)",
             f"SELECT round(avg(value) / 1048576, 2) AS v FROM \"{mem}\" WHERE {recent(mem)}", mem, 2),
        mkpi("rd_peak", "峰值内存(MB)",
             f"SELECT round(avg(value) / 1048576, 2) AS v FROM \"{peak}\" WHERE {recent(peak)}", peak, 2),
        mkpi("rd_clients", "连接数",
             f"SELECT round(avg(value), 0) AS v FROM \"{clients}\" WHERE {recent(clients)}", clients),
        mkpi("rd_hit", "命中率(%，近 1 小时；没有读取时为空)", f"SELECT {hit_ratio} AS v FROM ({hit_now})", hits, 2),
        mkpi("rd_keys2", "键数量",
             f"SELECT round(sum(value) / count(DISTINCT _timestamp), 0) AS v FROM \"{keys}\" WHERE {recent(keys)}", keys),
        mkpi("rd_cmds", "命令数（次/分，最近 10 分钟）", f"SELECT {rate_sum()} AS v FROM ({ops_now})", cmds, 1),
        mchart("rd_mem_trend", "line", "已用内存（MB）",
               f"SELECT histogram(_timestamp) AS t, round(avg(value) / 1048576, 2) AS used_mb FROM \"{mem}\" "
               "GROUP BY histogram(_timestamp) ORDER BY t", mem, [("used_mb", "已用内存")], HALF_W, CHART_H, decimals=2),
        mchart("rd_clients_trend", "line", "连接数",
               f"SELECT histogram(_timestamp) AS t, round(avg(value), 1) AS conn FROM \"{clients}\" "
               "GROUP BY histogram(_timestamp) ORDER BY t", clients, [("conn", "连接数")], HALF_W, CHART_H, decimals=1),
        mchart("rd_cmds_trend", "line", "命令数（次/分）",
               "SELECT histogram(_timestamp) AS t, " + rate_sum() + " AS per_min FROM ("
               + deltas(union([(cmds, "cmd")], us=None), "kind") + ") GROUP BY histogram(_timestamp) ORDER BY t",
               cmds, [("per_min", "命令数")], HALF_W, CHART_H, decimals=1),
        mchart("rd_hit_trend", "line", "命中率（%）",
               f"SELECT histogram(_timestamp) AS t, {hit_ratio} AS hit_pct FROM ({hit_trend}) "
               "GROUP BY histogram(_timestamp) ORDER BY t", hits, [("hit_pct", "命中率")], HALF_W, CHART_H, decimals=2),
        mchart("rd_keys_trend", "line", "键数量",
               f"SELECT histogram(_timestamp) AS t, db, round(avg(value), 0) AS key_count FROM \"{keys}\" "
               "GROUP BY histogram(_timestamp), db ORDER BY t", keys,
               [("key_count", "键数量")], HALF_W, CHART_H, breakdown=("db", "库")),
        mchart("rd_evict_trend", "line", "过期与淘汰（次/分）",
               "SELECT histogram(_timestamp) AS t, " + rate_sum("kind = 'expired'") + " AS expired_per_min, "
               + rate_sum("kind = 'evicted'") + " AS evicted_per_min FROM (" + ops + ") "
               "GROUP BY histogram(_timestamp) ORDER BY t", expired,
               [("expired_per_min", "过期"), ("evicted_per_min", "淘汰")], HALF_W, CHART_H, decimals=1),
    ]


def system_app_panels() -> list:
    heap_used, live = "jvm_memory_used", "jvm_threads_live"
    http_by = "method, uri, status, outcome, exception, error, start_time"
    gc_by = "kind, gc, start_time"
    log_by = "level, start_time"
    gc = deltas(union([("jvm_gc_pause_sum", "sum", "", "gc, start_time"),
                       ("jvm_gc_pause_count", "cnt", "", "gc, start_time")], us=None), gc_by)
    gc_now = deltas(union([("jvm_gc_pause_sum", "sum", "", "gc, start_time")], us=600_000_000), gc_by)
    logs = deltas(union([("logback_events", "log", "level IN ('info', 'warn', 'error')", log_by)], us=None), log_by)
    http = deltas(union([("http_server_requests_count", "http", "", http_by)], us=None), http_by)
    http_now = deltas(union([("http_server_requests_count", "http", "", http_by)], us=600_000_000), http_by)
    cpu = union([("process_cpu_usage", "process"), ("system_cpu_usage", "system")], us=None)
    executors = union([("executor_active", "active", "", "name"), ("executor_queued", "queued", "", "name"),
                       ("executor_pool_size", "pool", "", "name")])
    heap_trend = union([(heap_used, "used", "area = 'heap'", "id"),
                        ("jvm_memory_committed", "committed", "area = 'heap'", "id")], us=None)
    # JVM 各内存分区的样本时间戳各不相同，不能按时间戳分组求和；用「每个采样的平均值 × 分区数」还原总量
    heap_total = ("SELECT histogram(_timestamp) AS t, "
                  "round(sum(CASE WHEN kind = 'used' THEN value END) / count(CASE WHEN kind = 'used' THEN value END) "
                  "* count(DISTINCT id) / 1048576, 0) AS used_mb, "
                  "round(sum(CASE WHEN kind = 'committed' THEN value END) / count(CASE WHEN kind = 'committed' THEN value END) "
                  "* count(DISTINCT id) / 1048576, 0) AS committed_mb "
                  "FROM ({}) GROUP BY histogram(_timestamp) ORDER BY t").format(heap_trend)
    return [
        mkpi("app_heap_pct", "堆内存使用率(%)", heap_pct_sql(), heap_used, 1),
        mkpi("app_heap_mb", "堆已用(MB)",
             f"SELECT round(sum(v) / 1048576, 0) AS v FROM (SELECT avg(value) AS v FROM \"{heap_used}\" "
             f"WHERE area = 'heap' AND {recent(heap_used)} GROUP BY id)", heap_used),
        mkpi("app_nonheap_mb", "非堆已用(MB)",
             f"SELECT round(sum(v) / 1048576, 0) AS v FROM (SELECT avg(value) AS v FROM \"{heap_used}\" "
             f"WHERE area = 'nonheap' AND {recent(heap_used)} GROUP BY id)", heap_used),
        mkpi("app_threads2", "线程数", f"SELECT round(avg(value), 0) AS v FROM \"{live}\" WHERE {recent(live)}", live),
        mkpi("app_cpu2", "进程 CPU(%)",
             "SELECT round(avg(value) * 100, 2) AS v FROM \"process_cpu_usage\" "
             f"WHERE {recent('process_cpu_usage')}", "process_cpu_usage", 2),
        mkpi("app_uptime2", "已运行(天)",
             "SELECT round(avg(value) / 86400000, 1) AS v FROM \"process_uptime\" "
             f"WHERE {recent('process_uptime')}", "process_uptime", 1),
        mkpi("app_files", "打开文件数",
             f"SELECT round(avg(value), 0) AS v FROM \"process_files_open\" WHERE {recent('process_files_open')}",
             "process_files_open"),
        mkpi("app_classes", "已加载类数",
             f"SELECT round(avg(value), 0) AS v FROM \"jvm_classes_loaded\" WHERE {recent('jvm_classes_loaded')}",
             "jvm_classes_loaded"),
        mkpi("app_gc_ms", "GC 暂停（ms/分，最近 10 分钟）", f"SELECT {rate_sum(decimals=2)} AS v FROM ({gc_now})",
             "jvm_gc_pause_sum", 2),
        mkpi("app_log_err", "ERROR 日志（条/分，最近 10 分钟）",
             "SELECT " + rate_sum() + " AS v FROM ("
             + deltas(union([("logback_events", "log", "level = 'error'", log_by)], us=600_000_000), log_by) + ")",
             "logback_events", 1),
        mkpi("app_log_warn", "WARN 日志（条/分，最近 10 分钟）",
             "SELECT " + rate_sum() + " AS v FROM ("
             + deltas(union([("logback_events", "log", "level = 'warn'", log_by)], us=600_000_000), log_by) + ")",
             "logback_events", 1),
        mkpi("app_http", "HTTP 请求（次/分，最近 10 分钟）", f"SELECT {rate_sum()} AS v FROM ({http_now})",
             "http_server_requests_count", 1),
        mchart("app_heap_trend", "line", "堆内存（已用 / 已提交，MB）", heap_total, heap_used,
               [("used_mb", "已用"), ("committed_mb", "已提交")], HALF_W, CHART_H),
        mchart("app_heap_pools", "area-stacked", "堆内存分区（MB）",
               f"SELECT histogram(_timestamp) AS t, id, round(avg(value) / 1048576, 0) AS mb FROM \"{heap_used}\" "
               "WHERE area = 'heap' GROUP BY histogram(_timestamp), id ORDER BY t", heap_used,
               [("mb", "内存")], HALF_W, CHART_H, breakdown=("id", "内存区")),
        mchart("app_nonheap_pools", "area-stacked", "非堆内存分区（MB）",
               f"SELECT histogram(_timestamp) AS t, id, round(avg(value) / 1048576, 0) AS mb FROM \"{heap_used}\" "
               "WHERE area = 'nonheap' GROUP BY histogram(_timestamp), id ORDER BY t", heap_used,
               [("mb", "内存")], HALF_W, CHART_H, breakdown=("id", "内存区")),
        mchart("app_thread_states", "area-stacked", "线程状态",
               f"SELECT histogram(_timestamp) AS t, {label_sql('state', THREAD_STATES)} AS name, "
               f"round(avg(value), 0) AS cnt FROM \"jvm_threads_states\" "
               "GROUP BY histogram(_timestamp), state ORDER BY t", "jvm_threads_states",
               [("cnt", "线程数")], HALF_W, CHART_H, breakdown=("name", "状态")),
        mchart("app_gc_ms_trend", "line", "GC 暂停（ms/分，按 GC）",
               "SELECT histogram(_timestamp) AS t, gc, " + rate_sum("kind = 'sum'", 2) + " AS ms_per_min FROM (" + gc + ") "
               "GROUP BY histogram(_timestamp), gc ORDER BY t", "jvm_gc_pause_sum",
               [("ms_per_min", "暂停时间")], HALF_W, CHART_H, breakdown=("gc", "GC"), decimals=2),
        mchart("app_gc_cnt_trend", "line", "GC 次数（次/分，按 GC）",
               "SELECT histogram(_timestamp) AS t, gc, " + rate_sum("kind = 'cnt'", 2) + " AS times_per_min FROM (" + gc + ") "
               "GROUP BY histogram(_timestamp), gc ORDER BY t", "jvm_gc_pause_count",
               [("times_per_min", "次数")], HALF_W, CHART_H, breakdown=("gc", "GC"), decimals=2),
        mchart("app_cpu_trend", "line", "应用进程 CPU 与系统 CPU（%）",
               "SELECT histogram(_timestamp) AS t, round(avg(CASE WHEN kind = 'process' THEN value END) * 100, 2) AS process_pct, "
               "round(avg(CASE WHEN kind = 'system' THEN value END) * 100, 2) AS system_pct FROM (" + cpu + ") "
               "GROUP BY histogram(_timestamp) ORDER BY t", "process_cpu_usage",
               [("process_pct", "应用进程"), ("system_pct", "系统")], HALF_W, CHART_H, decimals=2),
        mchart("app_log_trend", "line", "日志量（条/分，按级别）",
               "SELECT histogram(_timestamp) AS t, level, " + rate_sum() + " AS per_min FROM (" + logs + ") "
               "GROUP BY histogram(_timestamp), level ORDER BY t", "logback_events",
               [("per_min", "日志量")], HALF_W, CHART_H, breakdown=("level", "级别"), decimals=1),
        mchart("app_http_trend", "line", "HTTP 请求速率（次/分）",
               "SELECT histogram(_timestamp) AS t, " + rate_sum() + " AS per_min FROM (" + http + ") "
               "GROUP BY histogram(_timestamp) ORDER BY t", "http_server_requests_count",
               [("per_min", "请求数")], HALF_W, CHART_H, decimals=1),
        mchart("app_http_status_trend", "line", "HTTP 请求（按状态码，次/分）",
               "SELECT histogram(_timestamp) AS t, status, " + rate_sum() + " AS per_min FROM (" + http + ") "
               "GROUP BY histogram(_timestamp), status ORDER BY t", "http_server_requests_count",
               [("per_min", "请求数")], HALF_W, CHART_H, breakdown=("status", "状态码"), decimals=1),
        table("app_executors", "线程池",
              "SELECT name, round(avg(CASE WHEN kind = 'active' THEN value END), 0) AS active, "
              "round(avg(CASE WHEN kind = 'queued' THEN value END), 0) AS queued, "
              "round(avg(CASE WHEN kind = 'pool' THEN value END), 0) AS pool_size FROM (" + executors + ") "
              "GROUP BY name ORDER BY pool_size DESC", "executor_active", "metrics",
              [("name", "线程池"), ("active", "活跃线程"), ("queued", "排队任务"), ("pool_size", "线程数")],
              FULL_W, CHART_H),
    ]


def build_system_dashboard() -> dict:
    tabs = [
        {"tabId": "sys-overview", "name": "概览", "panels": system_overview_panels()},
        {"tabId": "sys-host", "name": "主机资源", "panels": system_host_panels()},
        {"tabId": "sys-container", "name": "容器", "panels": system_container_panels()},
        {"tabId": "sys-postgres", "name": "PostgreSQL", "panels": system_postgres_panels()},
        {"tabId": "sys-redis", "name": "Redis", "panels": system_redis_panels()},
        {"tabId": "sys-app", "name": "应用进程", "panels": system_app_panels()},
    ]
    index = 0
    for tab in tabs:
        place(tab["panels"], index)
        index += len(tab["panels"])
    return {
        "dashboardId": "",
        "title": SYSTEM_TITLE,
        "description": SYSTEM_DESCRIPTION,
        # 系统状态看的是最近几个小时；默认 6 小时，趋势图够看，查询也快
        "defaultDatetimeDuration": {"type": "relative", "relativeTimePeriod": "6h"},
        "variables": {"list": [], "showDynamicFilters": False},
        "tabs": tabs,
    }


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


def build_rag_dashboard(trace_stream: str, log_stream: str) -> dict:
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


def build_dashboards(env: dict) -> list[dict]:
    return [
        build_rag_dashboard(env.get("OO_TRACE_STREAM", "default"), env.get("OO_LOG_STREAM", "springai_rag_logs")),
        build_system_dashboard(),
    ]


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


def find_dashboard(oo: OpenObserve, title: str) -> tuple[str, str]:
    """按标题找已有仪表盘，返回 (dashboardId, hash)；没有就是两个空串。"""
    status, data = oo.call("GET", "/dashboards?folder=default")
    if status != 200 or not isinstance(data, dict):
        raise SystemExit(f"读取仪表盘列表失败：http {status} {str(data)[:200]}")
    for item in data.get("dashboards", []):
        current = item.get("v8")
        if isinstance(current, dict) and current.get("title") == title:
            return str(current.get("dashboardId", "")), str(item.get("hash", ""))
    return "", ""


def apply(oo: OpenObserve, dashboard: dict) -> str:
    dashboard_id, hash_value = find_dashboard(oo, dashboard["title"])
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
        print(f"[{dashboard['title']} / {tab['name']}]")
        for item in tab["panels"]:
            # 说明性的 markdown 面板没有查询
            if not item.get("queries"):
                print(f"  --    {item['id']} {item['title']}（无查询）")
                continue
            total += 1
            query = item["queries"][0]
            body = {"query": {"sql": query["query"], "start_time": start, "end_time": end,
                              "from": 0, "size": 1000}}
            status, data = oo.call("POST", f"/_search?type={query['fields']['stream_type']}", body)
            hits, problem, keys = [], "", set()
            if status != 200 or not isinstance(data, dict):
                problem = f"http {status} {str(data)[:200]}"
            elif data.get("code") not in (None, 200):
                problem = f"{data.get('code')} {str(data.get('error_detail') or data.get('message', ''))[:260]}"
            else:
                hits = data.get("hits") or []
                # OpenObserve 会把值为空的字段整个省掉：没有数据时聚合查询返回空行（或不返回行），不算出错；
                # 有返回列时，面板用到的列必须在其中（只要有一行带这个列就算 SQL 里有它）
                keys = set()
                for hit in hits:
                    keys.update(hit.keys())
                if not keys:
                    # 没有行，或者行里全是空值
                    hits = []
                else:
                    # 面板用到的列：值全为空的列会被省掉，所以只要求列名出现在 SQL 里
                    missing = [alias for alias in panel_aliases(item)
                               if alias not in keys and not re.search(rf"(?<![0-9A-Za-z_]){re.escape(alias)}(?![0-9A-Za-z_])", query["query"], re.IGNORECASE)]
                    if missing:
                        problem = f"面板用到的列不在 SQL 里：{missing}"
            mark = "ok    "
            if not keys:
                mark = "无数据"
                hits = []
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
    parser.add_argument("--only", action="append", default=[],
                        help="只处理标题里含这个词的仪表盘（可重复；默认全部）")
    args = parser.parse_args()

    env = load_env()
    dashboards = build_dashboards(env)
    if args.only:
        dashboards = [item for item in dashboards if any(word in item["title"] for word in args.only)]
        if not dashboards:
            raise SystemExit(f"--only 没有匹配到任何仪表盘：{args.only}")
    if args.print:
        # 直接写 UTF-8 字节：重定向到文件时不随控制台编码变
        sys.stdout.buffer.write(json.dumps(dashboards, ensure_ascii=False, indent=2).encode("utf-8") + b"\n")
        return 0
    if not args.apply and not args.check:
        parser.print_help()
        return 2

    sys.stdout.reconfigure(errors="replace")
    user, password = env.get("OO_USERNAME", ""), env.get("OO_PASSWORD", "")
    if not user or not password:
        raise SystemExit("没有 OpenObserve 账号：请在 .env 或环境变量里设置 OO_USERNAME / OO_PASSWORD")
    oo = OpenObserve(env.get("OPENOBSERVE_URL", DEFAULT_URL), user, password)
    failed = 0
    for dashboard in dashboards:
        if args.apply:
            print(apply(oo, dashboard))
        failed += check(oo, dashboard, args.hours)
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
