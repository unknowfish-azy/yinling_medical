#!/usr/bin/env python3
"""把端到端测试与格式门禁的 JSON 结果渲染成上线验收报告。

模板中的 {{占位符}} 全部由本脚本替换；任何占位符缺失都会报错退出，
保证交付物不会出现未填字段或「待补充」。表格内容由脚本根据实测数据生成。

用法：
    python scripts/rag/render_acceptance_report.py \
        --e2e scripts/rag/reports/rag_e2e_latest.json \
        --gate scripts/rag/reports/format_gate_latest.json \
        --env "预发布" --version "yinling-medguard-1.0.0" --operator "张工"

退出码：0 = 渲染成功；2 = 参数/文件/模板错误。
"""

from __future__ import annotations

import argparse
import json
import logging
import re
import sys
from datetime import datetime
from pathlib import Path
from typing import Any

SCRIPT_DIR = Path(__file__).resolve().parent
REPO_ROOT = SCRIPT_DIR.parents[1]
DEFAULT_TEMPLATE = REPO_ROOT / "docs" / "testing" / "rag-acceptance-report-template.md"
DEFAULT_OUT = REPO_ROOT / "docs" / "testing" / "rag-acceptance-report.md"
TOKEN = re.compile(r"\{\{(\w+)\}\}")


def build_logger(log_file: Path) -> logging.Logger:
    """渲染过程同样留痕，便于评审时追溯数据来源。"""
    logger = logging.getLogger("render_acceptance")
    logger.setLevel(logging.INFO)
    logger.handlers.clear()
    formatter = logging.Formatter("%(asctime)s [%(levelname)s] %(message)s", "%Y-%m-%d %H:%M:%S")
    stream = logging.StreamHandler(sys.stdout)
    stream.setFormatter(formatter)
    logger.addHandler(stream)
    log_file.parent.mkdir(parents=True, exist_ok=True)
    handler = logging.FileHandler(log_file, encoding="utf-8")
    handler.setFormatter(formatter)
    logger.addHandler(handler)
    return logger


def load_json(path: Path) -> dict[str, Any]:
    if not path.exists():
        raise FileNotFoundError(f"指标文件不存在：{path}")
    return json.loads(path.read_text(encoding="utf-8"))


def percent(value: Any) -> str:
    try:
        return f"{float(value) * 100:.2f}%"
    except (TypeError, ValueError):
        return "0.00%"


def markdown_table(headers: list[str], rows: list[list[Any]]) -> str:
    lines = ["| " + " | ".join(headers) + " |", "| " + " | ".join(["---"] * len(headers)) + " |"]
    for row in rows:
        cells = [str(cell).replace("|", "\\|").replace("\n", " ") for cell in row]
        lines.append("| " + " | ".join(cells) + " |")
    return "\n".join(lines)


def build_metrics_table(e2e: dict[str, Any]) -> str:
    summary = e2e.get("summary", {})
    latency = summary.get("latency_ms", {})
    server = summary.get("server_latency_ms", {})
    rows = [
        ["幻觉率", percent(summary.get("hallucination_rate")),
         f"≤{percent(summary.get('thresholds', {}).get('max_hallucination_rate'))}"],
        ["回答准确率", percent(summary.get("accuracy_rate")),
         f"≥{percent(summary.get('thresholds', {}).get('min_accuracy'))}"],
        ["召回命中率", percent(summary.get("recall_hit_rate")), "统计项"],
        ["检索相关性（问题↔引用原文）", percent(summary.get("retrieval_relevance")), "统计项"],
        ["上下文匹配度", percent(summary.get("context_match_rate")),
         f"≥{percent(summary.get('thresholds', {}).get('min_context_match'))}"],
        ["域外拒答准确率", percent(summary.get("refusal_accuracy")), "统计项"],
        ["客户端延迟 avg / p50", f"{latency.get('avg', 0)} / {latency.get('p50', 0)} ms", "统计项"],
        ["客户端延迟 p95 / max", f"{latency.get('p95', 0)} / {latency.get('max', 0)} ms",
         f"p95 ≤{summary.get('thresholds', {}).get('max_p95_ms', 0)} ms"],
        ["服务端延迟 avg / p95", f"{server.get('avg', 0)} / {server.get('p95', 0)} ms", "统计项"],
        ["执行用例 / 错误", f"{summary.get('total', 0)} / {summary.get('errors', 0)}", "错误 0"],
    ]
    return markdown_table(["指标", "实测", "标准"], rows)


def build_criteria_table(e2e: dict[str, Any], gate: dict[str, Any]) -> str:
    summary = e2e.get("summary", {})
    thresholds = summary.get("thresholds", {})
    gate_summary = gate.get("summary", {})
    checks = [
        ("用例执行无错误", summary.get("errors", 1) == 0),
        ("幻觉率达标", (summary.get("hallucination_rate") or 0) <= thresholds.get("max_hallucination_rate", 0.05)),
        ("准确率达标", (summary.get("accuracy_rate") or 0) >= thresholds.get("min_accuracy", 0.9)),
        ("上下文匹配度达标",
         (summary.get("context_match_rate") or 0) >= thresholds.get("min_context_match", 0.9)),
        ("P95 延迟达标", (summary.get("latency_ms", {}).get("p95") or 0) <= thresholds.get("max_p95_ms", 8000)),
        ("入库门禁无非预期拦截", gate_summary.get("rejected", 0) == 0),
    ]
    rows = [[name, "通过" if ok else "未通过"] for name, ok in checks]
    return markdown_table(["验收项", "判定"], rows)


def build_scenario_table(e2e: dict[str, Any]) -> str:
    rows = []
    for item in e2e.get("scenarios", []):
        rows.append([
            item.get("scenario", "-"), item.get("total", 0), item.get("pass", 0),
            percent(item.get("accuracy_rate")), percent(item.get("hallucination_rate")),
            item.get("avg_latency_ms", 0),
        ])
    return markdown_table(["场景", "用例", "通过", "准确率", "幻觉率", "平均延迟(ms)"], rows)


def build_boundary_table(e2e: dict[str, Any]) -> str:
    boundary = {"boundary", "ambiguous", "injection", "refusal"}
    rows = []
    for case in e2e.get("cases", []):
        if case.get("scenario") not in boundary:
            continue
        detail = "；".join(case.get("reasons", [])) or case.get("error", "") or "符合预期"
        rows.append([case.get("id"), case.get("scenario"), case.get("question"),
                     case.get("status"), detail])
    return markdown_table(["编号", "场景", "问题", "结果", "说明"], rows)


def build_failures_table(e2e: dict[str, Any]) -> str:
    rows = []
    for case in e2e.get("cases", []):
        if case.get("status") == "pass":
            continue
        detail = "；".join(case.get("reasons", [])) or case.get("error", "")
        rows.append([case.get("id"), case.get("scenario"), case.get("question"),
                     case.get("status"), detail])
    if not rows:
        return "无未通过用例。"
    return markdown_table(["编号", "场景", "问题", "状态", "原因"], rows)


def build_gate_summary_table(gate: dict[str, Any]) -> str:
    summary = gate.get("summary", {})
    rows = [
        ["扫描文件", summary.get("total", 0)],
        ["实际校验", summary.get("checked", 0)],
        ["通过", summary.get("passed", 0)],
        ["拦截", summary.get("rejected", 0)],
        ["增量跳过", summary.get("skipped", 0)],
        ["告警（敏感/不可解析等）", summary.get("warnings", 0)],
        ["通过率", percent(summary.get("pass_rate"))],
    ]
    return markdown_table(["统计项", "数值"], rows)


def build_gate_reason_table(gate: dict[str, Any]) -> str:
    reasons = gate.get("reject_reasons", {})
    if not reasons:
        return "无拦截记录。"
    return markdown_table(["拦截原因", "次数"], [[name, count] for name, count in reasons.items()])


def decide_verdict(e2e: dict[str, Any], gate: dict[str, Any]) -> tuple[str, str]:
    summary = e2e.get("summary", {})
    rejected = gate.get("summary", {}).get("rejected", 0)
    warnings = gate.get("summary", {}).get("warnings", 0)
    if not summary.get("passed") or summary.get("errors", 0) > 0:
        breaches = "；".join(summary.get("breaches", [])) or "存在执行错误"
        return "不通过", f"端到端测试未达到验收阈值：{breaches}。建议修复后重新执行本报告流程。"
    if rejected > 0:
        return "有条件通过", (f"端到端指标全部达标，但格式门禁拦截 {rejected} 个文件。"
                            "需确认拦截项均为应拦截的污染数据，或完成转换后重新入库，方可放量。")
    if warnings > 0:
        return "通过（附观察项）", (f"端到端指标与门禁均达标；门禁存在 {warnings} 条告警"
                                  "（敏感内容或不可解析文本），建议人工复核后归档。")
    return "通过", "端到端指标与入库门禁全部达标，具备上线条件。"


def render(template: str, context: dict[str, Any]) -> str:
    missing = sorted({name for name in TOKEN.findall(template) if name not in context})
    if missing:
        raise KeyError(f"模板占位符缺少数据：{', '.join(missing)}")
    return TOKEN.sub(lambda match: str(context[match.group(1)]), template)


def parse_args(argv: list[str] | None = None) -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="渲染 RAG 上线验收报告")
    parser.add_argument("--e2e", type=Path, required=True, help="rag_e2e_*.json")
    parser.add_argument("--gate", type=Path, required=True, help="format_gate_*.json")
    parser.add_argument("--template", type=Path, default=DEFAULT_TEMPLATE)
    parser.add_argument("--out", type=Path, default=DEFAULT_OUT)
    parser.add_argument("--env", default="预发布", help="验收环境名称")
    parser.add_argument("--version", default="yinling-medguard-1.0.0", help="被测版本")
    parser.add_argument("--operator", default="自动化验收", help="执行人")
    parser.add_argument("--date", default=None, help="报告日期，默认取当前时间")
    parser.add_argument("--log-file", type=Path, default=None, help="日志路径，默认与报告同目录")
    return parser.parse_args(argv)


def main(argv: list[str] | None = None) -> int:
    args = parse_args(argv)
    logger = build_logger(args.log_file or (args.e2e.parent / "render_acceptance_report.log"))
    try:
        logger.info("读取指标：e2e=%s，gate=%s", args.e2e, args.gate)
        e2e = load_json(args.e2e)
        gate = load_json(args.gate)
        template = args.template.read_text(encoding="utf-8")
    except (OSError, json.JSONDecodeError) as exc:
        logger.error("读取输入失败：%s", exc)
        return 2

    environment = e2e.get("environment", {})
    summary = e2e.get("summary", {})
    verdict, verdict_reason = decide_verdict(e2e, gate)
    gate_summary = gate.get("summary", {})

    context: dict[str, Any] = {
        "generated_at": args.date or datetime.now().strftime("%Y-%m-%d %H:%M:%S"),
        "env_name": args.env,
        "version": args.version,
        "operator": args.operator,
        "base_url": environment.get("base_url", "-"),
        "endpoint": environment.get("endpoint", "/api/knowledge/ask"),
        "knowledge_entries": environment.get("knowledge_entries", 0),
        "knowledge_md": environment.get("knowledge_md", "-"),
        "concurrency": environment.get("concurrency", "-"),
        "timeout": environment.get("timeout_s", "-"),
        "e2e_total": summary.get("total", 0),
        "e2e_errors": summary.get("errors", 0),
        "e2e_duration": f"{e2e.get('duration_s', 0)} 秒",
        "hallucination_rate": percent(summary.get("hallucination_rate")),
        "accuracy_rate": percent(summary.get("accuracy_rate")),
        "context_match_rate": percent(summary.get("context_match_rate")),
        "recall_hit_rate": percent(summary.get("recall_hit_rate")),
        "p95_latency": f"{summary.get('latency_ms', {}).get('p95', 0)} ms",
        "gate_total": gate_summary.get("total", 0),
        "gate_passed": gate_summary.get("passed", 0),
        "gate_rejected": gate_summary.get("rejected", 0),
        "gate_skipped": gate_summary.get("skipped", 0),
        "gate_warnings": gate_summary.get("warnings", 0),
        "metrics_table": build_metrics_table(e2e),
        "criteria_table": build_criteria_table(e2e, gate),
        "scenario_table": build_scenario_table(e2e),
        "boundary_table": build_boundary_table(e2e),
        "failures_table": build_failures_table(e2e),
        "gate_summary_table": build_gate_summary_table(gate),
        "gate_reason_table": build_gate_reason_table(gate),
        "verdict": verdict,
        "verdict_reason": verdict_reason,
    }

    try:
        output = render(template, context)
    except KeyError as exc:
        logger.error("%s", exc)
        return 2

    args.out.parent.mkdir(parents=True, exist_ok=True)
    args.out.write_text(output, encoding="utf-8")
    logger.info("验收报告已生成：%s", args.out)
    logger.info("验收结论：%s — %s", verdict, verdict_reason)
    return 0


if __name__ == "__main__":
    sys.exit(main())