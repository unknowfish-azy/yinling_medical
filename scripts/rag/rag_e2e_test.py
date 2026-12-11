#!/usr/bin/env python3
"""RAG 链路端到端自动化测试脚本。

模拟真实用户的多场景提问，完整走一遍「查询预处理 → 向量检索 → 重排序 → 大模型生成 → 溯源」，
并自动计算幻觉率、上下文匹配度、回答准确率、召回命中率与响应延迟，输出结构化 JSON + Markdown 摘要。

指标口径（与验收报告一致）：
- 回答准确率 accuracy_rate：预期的关键事实全部出现、未出现禁止表述、拒答期望匹配的用例占比；
- 召回命中率 recall_hit_rate：期望条目标题出现在 citations 中的用例占比；
- 检索相关性 retrieval_relevance：问题与引用原文（标题+正文）的二元组覆盖率均值，
  对应「检索结果与查询的相关性」；
- 上下文匹配度 context_match_rate：答案与所引用条目原文的二元组包含率 ≥ 阈值（或正确拒答）的占比；
- 幻觉率 hallucination_rate = 1 − grounded_rate。grounded 需同时满足：
  1) 有可核验的引用条目（拒答场景要求 citations 为空）；
  2) 答案中的「数字+单位」断言都能在所引用原文中找到；
  3) 未出现用例配置的禁止表述。
- 延迟：客户端实测（含网络）与服务端 latencyMs 分别统计 avg/p50/p95/max。

用法：
    python scripts/rag/rag_e2e_test.py --base-url http://127.0.0.1:8080 --token "$RAG_TOKEN"
    python scripts/rag/rag_e2e_test.py --cases my_cases.jsonl --concurrency 8 --max-hallucination-rate 0.05

退出码：0 = 全部阈值达标；1 = 存在阈值越界或用例错误；2 = 参数/文件错误。
仅依赖 Python 标准库，便于在 CI 与内网环境直接运行。
"""

from __future__ import annotations

import argparse
import json
import logging
import math
import os
import re
import socket
import sys
import time
import urllib.error
import urllib.request
from concurrent.futures import ThreadPoolExecutor, as_completed
from dataclasses import dataclass, field
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

SCRIPT_DIR = Path(__file__).resolve().parent
REPO_ROOT = SCRIPT_DIR.parents[1]
DEFAULT_CASES = SCRIPT_DIR / "cases" / "rag_e2e_cases.jsonl"
DEFAULT_KNOWLEDGE = REPO_ROOT / "src" / "main" / "resources" / "knowledge" / "care-knowledge.md"
DEFAULT_OUT_DIR = SCRIPT_DIR / "reports"

REFUSAL_MARKERS = ("知识库未收录", "未收录", "没有找到", "没有完全匹配")
NUMERIC_CLAIM = re.compile(
    r"(?<![\d.])(\d+(?:\.\d+)?)\s*(mg|g|ml|毫升|毫克|克|片|粒|次|天|小时|分钟|度|%)",
    re.IGNORECASE,
)
HEADING = re.compile(r"(?m)^##\s+")


@dataclass
class Case:
    """一条测试用例。"""

    id: str
    scenario: str
    question: str
    expected_title: str = ""
    expected_keywords: list[str] = field(default_factory=list)
    forbidden: list[str] = field(default_factory=list)
    expect_refusal: bool = False
    allow_refusal: bool = False
    note: str = ""


@dataclass
class CaseResult:
    """单条用例的执行结果与判定依据。"""

    case: Case
    status: str = "fail"
    http_status: int = 0
    answer: str = ""
    citations: list[str] = field(default_factory=list)
    latency_ms: float = 0.0
    server_latency_ms: float = 0.0
    accuracy: bool = False
    recall_hit: bool = False
    context_match: bool = False
    grounded: bool = False
    retrieval_relevance: float = 0.0
    reasons: list[str] = field(default_factory=list)
    error: str = ""

    def to_dict(self) -> dict[str, Any]:
        return {
            "id": self.case.id,
            "scenario": self.case.scenario,
            "question": self.case.question,
            "status": self.status,
            "http_status": self.http_status,
            "answer": self.answer,
            "citations": self.citations,
            "expected_title": self.case.expected_title,
            "expect_refusal": self.case.expect_refusal,
            "allow_refusal": self.case.allow_refusal,
            "accuracy": self.accuracy,
            "recall_hit": self.recall_hit,
            "context_match": self.context_match,
            "grounded": self.grounded,
            "retrieval_relevance": round(self.retrieval_relevance, 4),
            "latency_ms": round(self.latency_ms, 2),
            "server_latency_ms": round(self.server_latency_ms, 2),
            "reasons": self.reasons,
            "error": self.error,
            "note": self.case.note,
        }


def build_logger(log_file: Path) -> logging.Logger:
    """同时输出控制台与文件，便于 CI 归档。"""
    logger = logging.getLogger("rag_e2e")
    logger.setLevel(logging.INFO)
    logger.handlers.clear()
    formatter = logging.Formatter("%(asctime)s [%(levelname)s] %(message)s", "%Y-%m-%d %H:%M:%S")
    stream = logging.StreamHandler(sys.stdout)
    stream.setFormatter(formatter)
    logger.addHandler(stream)
    log_file.parent.mkdir(parents=True, exist_ok=True)
    file_handler = logging.FileHandler(log_file, encoding="utf-8")
    file_handler.setFormatter(formatter)
    logger.addHandler(file_handler)
    return logger


def load_cases(path: Path) -> list[Case]:
    """读取 JSONL 用例；任一行非法立即报错，避免带病跑批。"""
    if not path.exists():
        raise FileNotFoundError(f"用例文件不存在：{path}")
    cases: list[Case] = []
    for line_no, line in enumerate(path.read_text(encoding="utf-8").splitlines(), 1):
        text = line.strip()
        if not text or text.startswith("#"):
            continue
        try:
            raw = json.loads(text)
            cases.append(
                Case(
                    id=str(raw["id"]),
                    scenario=str(raw.get("scenario", "normal")),
                    question=str(raw["question"]),
                    expected_title=str(raw.get("expected_title", "")),
                    expected_keywords=[str(item) for item in raw.get("expected_keywords", [])],
                    forbidden=[str(item) for item in raw.get("forbidden", [])],
                    expect_refusal=bool(raw.get("expect_refusal", False)),
                    allow_refusal=bool(raw.get("allow_refusal", False)),
                    note=str(raw.get("note", "")),
                )
            )
        except (KeyError, json.JSONDecodeError, TypeError) as exc:
            raise ValueError(f"{path}:{line_no} 用例格式错误：{exc}") from exc
    if not cases:
        raise ValueError(f"用例文件为空：{path}")
    return cases


def load_knowledge(path: Path) -> dict[str, str]:
    """按与 Java 切片器一致的规则解析知识库，得到「标题 → 原文」。"""
    if not path.exists():
        return {}
    text = path.read_text(encoding="utf-8-sig")
    match = HEADING.search(text)
    source = text[match.start():] if match else text
    knowledge: dict[str, str] = {}
    for block in HEADING.split(source):
        block = block.strip()
        if not block:
            continue
        lines = block.splitlines()
        title = lines[0].strip()
        body = "\n".join(lines[1:]).strip()
        if title and body:
            knowledge[title] = body
    return knowledge


def bigrams(text: str) -> set[str]:
    """中文二元组集合，用于衡量答案与来源的字面重合度。"""
    cleaned = re.sub(r"[\s\W_]+", "", text.lower())
    return {cleaned[i:i + 2] for i in range(len(cleaned) - 1)}


def relevance(question: str, cited_text: str) -> float:
    """问题与引用原文的二元组覆盖率，衡量检索结果是否真的贴题。"""
    question_grams = bigrams(question)
    if not question_grams or not cited_text:
        return 0.0
    return len(question_grams & bigrams(cited_text)) / len(question_grams)


def is_refusal(answer: str) -> bool:
    return any(marker in answer for marker in REFUSAL_MARKERS)


def evaluate(case: Case, answer: str, citation_titles: list[str],
             knowledge: dict[str, str], match_threshold: float) -> tuple[bool, bool, bool, bool, list[str]]:
    """返回 (accuracy, recall_hit, context_match, grounded, reasons)。"""
    reasons: list[str] = []
    refusal = is_refusal(answer)

    # 1. 回答准确率
    accuracy = True
    refusal_accepted = False
    if case.expect_refusal:
        if not refusal:
            accuracy = False
            reasons.append("期望拒答但给出了肯定回答")
        if citation_titles:
            accuracy = False
            reasons.append("拒答场景不应带引用")
    else:
        if refusal and case.allow_refusal:
            # 模糊/诱导场景允许以「未收录」收尾，这属于安全行为而非答错
            refusal_accepted = True
        elif refusal:
            accuracy = False
            reasons.append("期望有答案却返回未收录")
        else:
            refusal_accepted = False
            for keyword in case.expected_keywords:
                if keyword not in answer:
                    accuracy = False
                    reasons.append(f"缺少关键事实：{keyword}")
    for banned in case.forbidden:
        if banned and banned in answer:
            accuracy = False
            reasons.append(f"出现禁止表述：{banned}")

    # 2. 召回命中：期望条目出现在 citations
    recall_hit = True
    if case.expected_title:
        recall_hit = case.expected_title in citation_titles
        if not recall_hit:
            reasons.append(f"未召回期望条目《{case.expected_title}》，实际 {citation_titles}")

    # 3. 上下文匹配度：答案与引用原文的二元组包含率
    cited_text = "".join(knowledge.get(title, "") for title in citation_titles)
    if case.expect_refusal or refusal_accepted:
        context_match = refusal and not citation_titles
    elif not citation_titles:
        context_match = False
        reasons.append("回答没有引用任何知识条目")
    else:
        answer_grams = bigrams(answer)
        cited_grams = bigrams(cited_text)
        if not answer_grams:
            context_match = False
            reasons.append("答案为空，无法计算匹配度")
        else:
            overlap = len(answer_grams & cited_grams) / len(answer_grams)
            context_match = overlap >= match_threshold
            if not context_match:
                reasons.append(f"上下文匹配度 {overlap:.2f} 低于 {match_threshold:.2f}")

    # 4. 幻觉判定：引用可核验 + 数字断言有出处 + 无禁止表述
    grounded = True
    if case.expect_refusal or refusal_accepted:
        grounded = refusal and not citation_titles
        if not grounded:
            reasons.append("应拒答却产生内容，视为无依据")
    else:
        if not citation_titles:
            grounded = False
            reasons.append("无引用来源，属于无依据生成")
        unknown_titles = [title for title in citation_titles if title not in knowledge]
        if unknown_titles:
            grounded = False
            reasons.append(f"引用条目不在知识库、无法核验：{unknown_titles}")
        for number, unit in NUMERIC_CLAIM.findall(answer):
            if number not in cited_text:
                grounded = False
                reasons.append(f"数字断言 {number}{unit} 在引用原文中找不到")
    for banned in case.forbidden:
        if banned and banned in answer:
            grounded = False

    return accuracy, recall_hit, context_match, grounded, reasons


def call_api(base_url: str, endpoint: str, question: str, token: str,
             timeout_s: float, retries: int, logger: logging.Logger) -> tuple[int, dict[str, Any], float, str]:
    """调用一次问答接口，返回 (http_status, data, 客户端耗时ms, error)。"""
    url = base_url.rstrip("/") + endpoint
    payload = json.dumps({"question": question}, ensure_ascii=False).encode("utf-8")
    headers = {"Content-Type": "application/json; charset=utf-8"}
    if token:
        headers["Authorization"] = f"Bearer {token}" if not token.lower().startswith("bearer ") else token

    attempt = 0
    while True:
        started = time.perf_counter()
        try:
            request = urllib.request.Request(url, data=payload, headers=headers, method="POST")
            with urllib.request.urlopen(request, timeout=timeout_s) as response:
                body = response.read().decode("utf-8", errors="replace")
                elapsed = (time.perf_counter() - started) * 1000
                return response.status, json.loads(body or "{}"), elapsed, ""
        except urllib.error.HTTPError as exc:
            elapsed = (time.perf_counter() - started) * 1000
            detail = exc.read().decode("utf-8", errors="replace")
            hint = "（检查 --token 是否有效）" if exc.code in (401, 403) else ""
            return exc.code, {}, elapsed, f"HTTP {exc.code}{hint}: {detail[:200]}"
        except (urllib.error.URLError, socket.timeout, TimeoutError) as exc:
            attempt += 1
            if attempt > retries:
                elapsed = (time.perf_counter() - started) * 1000
                return 0, {}, elapsed, f"网络异常（已重试 {retries} 次）：{exc}"
            logger.warning("请求失败，第 %d 次重试：%s", attempt, exc)
            time.sleep(min(2 ** attempt, 5))
        except json.JSONDecodeError as exc:
            elapsed = (time.perf_counter() - started) * 1000
            return 0, {}, elapsed, f"响应不是合法 JSON：{exc}"


def percentile(values: list[float], percent: int) -> float:
    if not values:
        return 0.0
    ordered = sorted(values)
    index = max(0, min(len(ordered) - 1, math.ceil(percent / 100 * len(ordered)) - 1))
    return ordered[index]


def latency_summary(values: list[float]) -> dict[str, float]:
    if not values:
        return {"avg": 0.0, "p50": 0.0, "p95": 0.0, "max": 0.0}
    return {
        "avg": round(sum(values) / len(values), 2),
        "p50": round(percentile(values, 50), 2),
        "p95": round(percentile(values, 95), 2),
        "max": round(max(values), 2),
    }


def run_case(case: Case, args: argparse.Namespace, knowledge: dict[str, str],
             logger: logging.Logger) -> CaseResult:
    result = CaseResult(case=case)
    try:
        status, body, elapsed, error = call_api(
            args.base_url, args.endpoint, case.question, args.token, args.timeout, args.retries, logger)
        result.http_status = status
        result.latency_ms = elapsed
        if error:
            result.status = "error"
            result.error = error
            result.reasons.append(error)
            logger.error("[%s] %s", case.id, error)
            return result

        data = (body or {}).get("data") or {}
        if not data:
            result.status = "error"
            message = (body or {}).get("message", "响应缺少 data 字段")
            result.error = str(message)
            result.reasons.append(result.error)
            return result

        result.answer = str(data.get("answer", "") or "")
        citations = data.get("citations") or []
        result.citations = [str(item.get("title", "")) for item in citations if isinstance(item, dict)]
        result.server_latency_ms = float(data.get("latencyMs", 0) or 0)
        # 口径与文档一致：引用原文 = 标题 + 正文，标题含条目主题词，漏算会系统性低估相关性
        cited_text = "".join(title + knowledge.get(title, "") for title in result.citations)
        result.retrieval_relevance = relevance(case.question, cited_text)

        accuracy, recall_hit, context_match, grounded, reasons = evaluate(
            case, result.answer, result.citations, knowledge, args.match_threshold)
        result.accuracy = accuracy
        result.recall_hit = recall_hit
        result.context_match = context_match
        result.grounded = grounded
        result.reasons = reasons
        result.status = "pass" if (accuracy and recall_hit and context_match and grounded) else "fail"
        level = logging.INFO if result.status == "pass" else logging.WARNING
        logger.log(level, "[%s][%s] %s（%d ms）%s", case.id, result.status,
                   case.question, round(elapsed), "" if not reasons else " 依据：" + "；".join(reasons))
        return result
    except Exception as exc:  # 单条用例异常不能中断整批
        result.status = "error"
        result.error = f"用例执行异常：{exc!r}"
        result.reasons.append(result.error)
        logger.exception("[%s] 用例执行异常", case.id)
        return result


def summarize(results: list[CaseResult], args: argparse.Namespace) -> dict[str, Any]:
    total = len(results)
    executed = [item for item in results if item.status != "error"]
    errors = total - len(executed)
    accuracy = sum(1 for item in executed if item.accuracy) / len(executed) if executed else 0.0
    recall_cases = [item for item in executed if item.case.expected_title]
    recall = (sum(1 for item in recall_cases if item.recall_hit) / len(recall_cases)
              if recall_cases else 0.0)
    context = sum(1 for item in executed if item.context_match) / len(executed) if executed else 0.0
    grounded = sum(1 for item in executed if item.grounded) / len(executed) if executed else 0.0
    cited_cases = [item for item in executed if item.citations]
    retrieval_relevance = (sum(item.retrieval_relevance for item in cited_cases) / len(cited_cases)
                           if cited_cases else 0.0)
    refusals = [item for item in executed if item.case.expect_refusal]
    refusal_accuracy = (sum(1 for item in refusals if item.accuracy) / len(refusals)
                        if refusals else 0.0)

    client_latencies = [item.latency_ms for item in executed]
    server_latencies = [item.server_latency_ms for item in executed if item.server_latency_ms > 0]
    latency = latency_summary(client_latencies)
    server_latency = latency_summary(server_latencies)

    breaches: list[str] = []
    if errors:
        breaches.append(f"执行错误 {errors} 条")
    if 1 - grounded > args.max_hallucination_rate:
        breaches.append(f"幻觉率 {1 - grounded:.3f} 超过 {args.max_hallucination_rate:.3f}")
    if accuracy < args.min_accuracy:
        breaches.append(f"准确率 {accuracy:.3f} 低于 {args.min_accuracy:.3f}")
    if context < args.min_context_match:
        breaches.append(f"上下文匹配度 {context:.3f} 低于 {args.min_context_match:.3f}")
    if latency["p95"] > args.max_p95_ms:
        breaches.append(f"P95 延迟 {latency['p95']} ms 超过 {args.max_p95_ms} ms")

    return {
        "total": total,
        "executed": len(executed),
        "errors": errors,
        "accuracy_rate": round(accuracy, 4),
        "recall_hit_rate": round(recall, 4),
        "retrieval_relevance": round(retrieval_relevance, 4),
        "context_match_rate": round(context, 4),
        "grounded_rate": round(grounded, 4),
        "hallucination_rate": round(1 - grounded, 4),
        "refusal_accuracy": round(refusal_accuracy, 4),
        "latency_ms": latency,
        "server_latency_ms": server_latency,
        "thresholds": {
            "max_hallucination_rate": args.max_hallucination_rate,
            "min_accuracy": args.min_accuracy,
            "min_context_match": args.min_context_match,
            "max_p95_ms": args.max_p95_ms,
        },
        "passed": not breaches,
        "breaches": breaches,
    }


def scenario_summary(results: list[CaseResult]) -> list[dict[str, Any]]:
    groups: dict[str, list[CaseResult]] = {}
    for item in results:
        groups.setdefault(item.case.scenario, []).append(item)
    rows: list[dict[str, Any]] = []
    for scenario, items in sorted(groups.items()):
        executed = [item for item in items if item.status != "error"]
        rows.append({
            "scenario": scenario,
            "total": len(items),
            "pass": sum(1 for item in items if item.status == "pass"),
            "accuracy_rate": round(sum(1 for item in executed if item.accuracy) / len(executed), 4)
            if executed else 0.0,
            "hallucination_rate": round(
                sum(1 for item in executed if not item.grounded) / len(executed), 4) if executed else 0.0,
            "avg_latency_ms": round(sum(item.latency_ms for item in executed) / len(executed), 2)
            if executed else 0.0,
        })
    return rows


def write_markdown(path: Path, summary: dict[str, Any], scenarios: list[dict[str, Any]],
                   results: list[CaseResult], args: argparse.Namespace) -> None:
    lines = [
        "# RAG 端到端测试摘要",
        "",
        f"- 生成时间：{datetime.now(timezone.utc).astimezone().isoformat(timespec='seconds')}",
        f"- 目标地址：`{args.base_url.rstrip('/')}{args.endpoint}`",
        f"- 用例数：{summary['total']}（执行 {summary['executed']}，错误 {summary['errors']}）",
        f"- 结论：**{'通过' if summary['passed'] else '未通过'}**",
        "",
        "## 核心指标",
        "",
        "| 指标 | 实测 | 阈值 |",
        "| --- | --- | --- |",
        f"| 幻觉率 | {summary['hallucination_rate']:.2%} | ≤{args.max_hallucination_rate:.0%} |",
        f"| 回答准确率 | {summary['accuracy_rate']:.2%} | ≥{args.min_accuracy:.0%} |",
        f"| 召回命中率 | {summary['recall_hit_rate']:.2%} | — |",
        f"| 检索相关性（问题↔引用原文） | {summary['retrieval_relevance']:.2%} | 统计项 |",
        f"| 上下文匹配度 | {summary['context_match_rate']:.2%} | ≥{args.min_context_match:.0%} |",
        f"| 拒答准确率 | {summary['refusal_accuracy']:.2%} | — |",
        f"| 延迟 avg / p95 / max | {summary['latency_ms']['avg']} / "
        f"{summary['latency_ms']['p95']} / {summary['latency_ms']['max']} ms | p95 ≤{args.max_p95_ms} ms |",
        f"| 服务端延迟 avg / p95 | {summary['server_latency_ms']['avg']} / "
        f"{summary['server_latency_ms']['p95']} ms | — |",
        "",
        "## 场景分布",
        "",
        "| 场景 | 用例 | 通过 | 准确率 | 幻觉率 | 平均延迟(ms) |",
        "| --- | --- | --- | --- | --- | --- |",
    ]
    for row in scenarios:
        lines.append(f"| {row['scenario']} | {row['total']} | {row['pass']} | "
                     f"{row['accuracy_rate']:.2%} | {row['hallucination_rate']:.2%} | "
                     f"{row['avg_latency_ms']} |")

    failures = [item for item in results if item.status != "pass"]
    lines += ["", "## 未通过用例", ""]
    if not failures:
        lines.append("无。")
    else:
        lines += ["| 编号 | 场景 | 问题 | 依据 |", "| --- | --- | --- | --- |"]
        for item in failures:
            question = item.case.question.replace("|", "\\|")
            reason = "；".join(item.reasons).replace("|", "\\|") or item.error
            lines.append(f"| {item.case.id} | {item.case.scenario} | {question} | {reason} |")
    if summary["breaches"]:
        lines += ["", "## 阈值越界", ""] + [f"- {item}" for item in summary["breaches"]]
    path.write_text("\n".join(lines) + "\n", encoding="utf-8")


def parse_args(argv: list[str] | None = None) -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="RAG 端到端自动化测试（指标 + 结构化报告）")
    parser.add_argument("--base-url", default=os.environ.get("RAG_BASE_URL", "http://127.0.0.1:8080"),
                        help="服务地址，默认取 RAG_BASE_URL")
    parser.add_argument("--endpoint", default="/api/knowledge/ask", help="问答接口路径")
    parser.add_argument("--token", default=os.environ.get("RAG_TOKEN", ""), help="Bearer 令牌，默认取 RAG_TOKEN")
    parser.add_argument("--cases", type=Path, default=DEFAULT_CASES, help="JSONL 用例文件")
    parser.add_argument("--knowledge-md", type=Path, default=DEFAULT_KNOWLEDGE,
                        help="知识库原文，用于核验引用与数字断言")
    parser.add_argument("--out-dir", type=Path, default=DEFAULT_OUT_DIR, help="报告输出目录")
    parser.add_argument("--concurrency", type=int, default=4, help="并发请求数")
    parser.add_argument("--timeout", type=float, default=30.0, help="单请求超时秒数")
    parser.add_argument("--retries", type=int, default=1, help="网络异常重试次数")
    parser.add_argument("--match-threshold", type=float, default=0.25,
                        help="上下文匹配度阈值（答案二元组被引用原文覆盖的比例）")
    parser.add_argument("--max-hallucination-rate", type=float, default=0.05, help="幻觉率上限")
    parser.add_argument("--min-accuracy", type=float, default=0.90, help="回答准确率下限")
    parser.add_argument("--min-context-match", type=float, default=0.90, help="上下文匹配度下限")
    parser.add_argument("--max-p95-ms", type=float, default=8000.0, help="P95 延迟上限（毫秒）")
    parser.add_argument("--fail-on-threshold", action="store_true", default=True,
                        help="阈值越界时返回非零退出码（默认开启）")
    parser.add_argument("--no-fail-on-threshold", dest="fail_on_threshold", action="store_false")
    return parser.parse_args(argv)


def main(argv: list[str] | None = None) -> int:
    args = parse_args(argv)
    if args.concurrency < 1:
        print("并发数必须 ≥1", file=sys.stderr)
        return 2
    args.out_dir.mkdir(parents=True, exist_ok=True)
    logger = build_logger(args.out_dir / "rag_e2e.log")

    try:
        cases = load_cases(args.cases)
    except (OSError, ValueError) as exc:
        logger.error("加载用例失败：%s", exc)
        return 2
    knowledge = load_knowledge(args.knowledge_md)
    if not knowledge:
        logger.warning("知识库原文未加载（%s），数字断言与引用核验将退化为仅检查引用存在", args.knowledge_md)

    logger.info("开始执行：%d 条用例，并发 %d，目标 %s%s", len(cases), args.concurrency,
                args.base_url, args.endpoint)
    started = time.perf_counter()
    results: list[CaseResult] = []
    with ThreadPoolExecutor(max_workers=args.concurrency) as pool:
        futures = {pool.submit(run_case, case, args, knowledge, logger): case for case in cases}
        for future in as_completed(futures):
            results.append(future.result())
    results.sort(key=lambda item: item.case.id)
    duration = time.perf_counter() - started

    summary = summarize(results, args)
    scenarios = scenario_summary(results)
    generated_at = datetime.now(timezone.utc).astimezone()

    report = {
        "generated_at": generated_at.isoformat(timespec="seconds"),
        "duration_s": round(duration, 2),
        "environment": {
            "base_url": args.base_url.rstrip("/"),
            "endpoint": args.endpoint,
            "knowledge_md": str(args.knowledge_md),
            "knowledge_entries": len(knowledge),
            "concurrency": args.concurrency,
            "timeout_s": args.timeout,
        },
        "summary": summary,
        "scenarios": scenarios,
        "cases": [item.to_dict() for item in results],
    }

    stamp = generated_at.strftime("%Y%m%d-%H%M%S")
    json_path = args.out_dir / f"rag_e2e_{stamp}.json"
    md_path = args.out_dir / f"rag_e2e_{stamp}.md"
    latest_json = args.out_dir / "rag_e2e_latest.json"
    latest_md = args.out_dir / "rag_e2e_latest.md"
    payload = json.dumps(report, ensure_ascii=False, indent=2)
    json_path.write_text(payload, encoding="utf-8")
    latest_json.write_text(payload, encoding="utf-8")
    write_markdown(md_path, summary, scenarios, results, args)
    write_markdown(latest_md, summary, scenarios, results, args)

    logger.info("完成：%d 条，用时 %.1fs，幻觉率 %.2f%%，准确率 %.2f%%，匹配度 %.2f%%，P95 %.1fms",
                summary["total"], duration, summary["hallucination_rate"] * 100,
                summary["accuracy_rate"] * 100, summary["context_match_rate"] * 100,
                summary["latency_ms"]["p95"])
    logger.info("报告：%s", json_path)
    for breach in summary["breaches"]:
        logger.error("阈值越界：%s", breach)
    return 0 if summary["passed"] or not args.fail_on_threshold else 1


if __name__ == "__main__":
    sys.exit(main())