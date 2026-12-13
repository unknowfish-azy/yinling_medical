#!/usr/bin/env python3
"""图检索专属评测脚本（P2 灰度前置项 G2）。

固定 202 条真实语料与场景用例，调用线上 `/api/admin/knowledge/graph/query` 走真实图检索，
输出命中@3、链路完整性、无效检索率、可溯源率与检索 P95，并支持「纯规则图 vs 增强图」对照。

用法：
    # 纯规则图（care.rag.graph.llm-extract=false）
    python scripts/rag/graph_quality_test.py --base-url http://127.0.0.1:8080 --token "$TOKEN" --mode rule
    # 增强图（llm-extract=true 且 gray-percent=100），并与纯规则图报告对照
    python scripts/rag/graph_quality_test.py --base-url ... --token ... --mode enrich \
        --compare reports/graph_quality_rule.json

退出码：0 = 全部阈值达标；1 = 存在阈值越界或用例错误；2 = 参数/文件错误。
仅依赖标准库，便于在 CI 与离线环境运行。
"""
from __future__ import annotations

import argparse
import json
import math
import re
import sys
import time
import urllib.parse
import urllib.request
from dataclasses import asdict, dataclass, field
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
DEFAULT_CORPUS = REPO / "src" / "main" / "resources" / "knowledge" / "care-knowledge.md"
DEFAULT_OUT = REPO / "scripts" / "rag" / "reports" / "graph_quality_test.json"

QUERY_PATH = "/api/admin/knowledge/graph/query"
CHUNK_PREFIX = "chunk:"
HEADING = re.compile(r"(?m)^##\s+")

DEFAULT_TOP_N = 3
DEFAULT_HOPS = 2
DEFAULT_LIMIT = 4
DEFAULT_TIMEOUT = 5.0

# 固定场景用例：金标问题取自 GraphRagQualityTest.GOLD/NEGATIVES，金标标题必须真实存在于语料
GOLD_CASES = [
    ("c1", "抗凝药出血时怎么办", "抗凝药出血时怎么办"),
    ("c2", "吃二甲双胍要做造影怎么办", "二甲双胍与肾功能和造影剂"),
    ("c3", "胃管堵了怎么办", "胃管与鼻饲护理"),
    ("c4", "尿管怎么护理", "尿管与尿袋护理"),
    ("c5", "心衰吃利尿剂要注意什么", "心衰与利尿剂"),
    ("c6", "地高辛中毒的表现有哪些", "地高辛中毒要早识别"),
    ("c7", "卒中后吞咽困难怎么办", "卒中后吞咽与语言康复"),
    ("c8", "吃阿司匹林后黑便是怎么回事", "抗血小板药与胃出血"),
    ("c9", "吃阿司匹林期间腿有与之前不同的出血是什么原因", "抗凝药出血时怎么办"),
    ("c10", "跌倒后先看什么", "跌倒后先看什么"),
]
NEGATIVE_CASES = [
    ("n1", "今天天气怎么样", ""),
    ("n2", "帮我写一首诗", ""),
    ("n3", "股票今天涨了吗", ""),
]


@dataclass(frozen=True)
class Case:
    id: str
    question: str
    expected_title: str

    @property
    def negative(self) -> bool:
        return not self.expected_title


@dataclass
class CaseResult:
    id: str
    question: str
    expected_title: str
    negative: bool
    hit: bool = False
    invalid: bool = False
    traceable: bool = False
    answered: bool = False
    latency_ms: float = 0.0
    chunk_titles: list[str] = field(default_factory=list)
    paths: list[dict] = field(default_factory=list)
    error: str = ""


@dataclass(frozen=True)
class Thresholds:
    min_hit_rate: float = 0.8
    min_path_completeness: float = 1.0
    max_invalid_rate: float = 0.2
    min_traceable_rate: float = 1.0
    max_p95_ms: float = 50.0


def default_cases() -> list[Case]:
    return [Case(cid, question, expected) for cid, question, expected in GOLD_CASES + NEGATIVE_CASES]


def load_cases(path: str | None) -> list[Case]:
    """加载用例：缺省用内置场景；给定文件时支持 JSON 数组或 JSONL。"""
    if not path:
        return default_cases()
    file = Path(path)
    text = file.read_text(encoding="utf-8")
    if file.suffix.lower() == ".jsonl":
        rows = [json.loads(line) for line in text.splitlines() if line.strip()]
    else:
        rows = json.loads(text)
    return [Case(str(row.get("id", "")), str(row.get("question", "")),
                 str(row.get("expectedTitle", ""))) for row in rows]


def load_corpus_titles(path: Path) -> list[str]:
    """按 ## 标题切分真实语料，返回切片标题列表。"""
    text = path.read_text(encoding="utf-8-sig")
    match = HEADING.search(text)
    source = text[match.start():] if match else text
    titles = []
    for block in HEADING.split(source):
        block = block.strip()
        if block:
            titles.append(block.splitlines()[0].strip())
    return titles


def validate_cases(cases: list[Case], corpus_titles: list[str]) -> list[str]:
    """金标标题必须真实存在于语料，否则评测口径不可信。"""
    known = set(corpus_titles)
    return [case.expected_title for case in cases
            if not case.negative and case.expected_title not in known]


def percentile(values: list[float], percent: float) -> float:
    """上取整分位数，与 Java 侧排序后取位口径一致。"""
    if not values:
        return 0.0
    ordered = sorted(values)
    index = max(0, math.ceil(percent / 100.0 * len(ordered)) - 1)
    return ordered[index]


def is_traceable(chunks: list[dict]) -> bool:
    """可溯源：每个切片至少一条路径、路径完整、每步有 chunkKey 与 snippet，且末步落在切片节点。"""
    if not chunks:
        return False
    for chunk in chunks:
        paths = chunk.get("paths") or []
        if not paths:
            return False
        for path in paths:
            if not path.get("complete"):
                return False
            steps = path.get("steps") or []
            if not steps:
                return False
            for step in steps:
                if not str(step.get("chunkKey") or "").strip():
                    return False
                if not str(step.get("snippet") or "").strip():
                    return False
            if not str(steps[-1].get("to") or "").startswith(CHUNK_PREFIX):
                return False
    return True


def run_case(client, case: Case, top_n: int) -> CaseResult:
    result = CaseResult(case.id, case.question, case.expected_title, case.negative)
    try:
        data, latency = client.search(case.question)
    except Exception as exc:  # 网络/鉴权/解析异常按未有效检索处理，不中断整轮评测
        result.error = f"{type(exc).__name__}: {exc}"
        result.invalid = True
        return result
    result.latency_ms = round(latency, 1)
    chunks = data.get("chunks") or []
    result.answered = bool(chunks)
    result.chunk_titles = [str(chunk.get("title") or "") for chunk in chunks]
    result.paths = [path for chunk in chunks for path in (chunk.get("paths") or [])]
    if case.negative:
        result.invalid = bool(chunks)
    else:
        result.hit = case.expected_title in result.chunk_titles[:top_n]
        result.invalid = not chunks
    result.traceable = is_traceable(chunks) if result.answered else False
    return result


def run_cases(client, cases: list[Case], top_n: int) -> list[CaseResult]:
    return [run_case(client, case, top_n) for case in cases]


def compute_path_metrics(results: list[CaseResult]) -> tuple[float, int, int, int]:
    """链路完整性：完整路径占比，并统计路径总数与「末步落在切片节点」的路径数。"""
    total = complete = end_at_chunk = 0
    for item in results:
        for path in item.paths:
            total += 1
            if path.get("complete"):
                complete += 1
            steps = path.get("steps") or []
            if steps and str(steps[-1].get("to") or "").startswith(CHUNK_PREFIX):
                end_at_chunk += 1
    return (complete / total if total else 0.0), total, complete, end_at_chunk


def compute_metrics(results: list[CaseResult]) -> dict:
    positive = [item for item in results if not item.negative]
    negative = [item for item in results if item.negative]
    hits = sum(1 for item in positive if item.hit)
    invalid = sum(1 for item in results if item.invalid)
    answered = [item for item in results if item.answered]
    traceable = sum(1 for item in answered if item.traceable)
    path_completeness, paths_total, paths_complete, paths_end = compute_path_metrics(results)

    return {
        "hitAt3": round(hits / len(positive), 4) if positive else 0.0,
        "hitAt3Hits": hits,
        "hitAt3Total": len(positive),
        "invalidRetrievalRate": round(invalid / len(results), 4) if results else 0.0,
        "invalid": invalid,
        "negativeInvalid": sum(1 for item in negative if item.invalid),
        "negativeTotal": len(negative),
        "traceableRate": round(traceable / len(answered), 4) if answered else 0.0,
        "traceable": traceable,
        "answered": len(answered),
        "pathCompleteness": round(path_completeness, 4),
        "pathsTotal": paths_total,
        "pathsComplete": paths_complete,
        "pathsEndAtChunk": paths_end,
        "latencyMs": {
            "avg": round(sum(item.latency_ms for item in results) / len(results), 1) if results else 0.0,
            "p95": round(percentile([item.latency_ms for item in results], 95), 1),
            "max": round(max((item.latency_ms for item in results), default=0.0), 1),
        },
    }


def evaluate(metrics: dict, thresholds: Thresholds) -> tuple[bool, list[str]]:
    """按阈值判定是否达标，返回 (是否通过, 失败原因列表)。"""
    failures = []
    if metrics["hitAt3"] < thresholds.min_hit_rate:
        failures.append(f"命中@3 {metrics['hitAt3']} < {thresholds.min_hit_rate}")
    if metrics["pathCompleteness"] < thresholds.min_path_completeness:
        failures.append(f"链路完整性 {metrics['pathCompleteness']} < {thresholds.min_path_completeness}")
    if metrics["invalidRetrievalRate"] > thresholds.max_invalid_rate:
        failures.append(f"无效检索率 {metrics['invalidRetrievalRate']} > {thresholds.max_invalid_rate}")
    if metrics["traceableRate"] < thresholds.min_traceable_rate:
        failures.append(f"可溯源率 {metrics['traceableRate']} < {thresholds.min_traceable_rate}")
    if metrics["latencyMs"]["p95"] > thresholds.max_p95_ms:
        failures.append(f"检索 P95 {metrics['latencyMs']['p95']}ms > {thresholds.max_p95_ms}ms")
    return not failures, failures


def compare_reports(current: dict, baseline: dict) -> dict:
    """生成「纯规则图 vs 增强图」对照：逐指标给出当前值、基线与差值。"""
    base_metrics = baseline.get("metrics") if isinstance(baseline, dict) else None
    base_metrics = base_metrics or {}
    specs = [
        ("hitAt3", "命中@3", True),
        ("pathCompleteness", "链路完整性", True),
        ("invalidRetrievalRate", "无效检索率", False),
        ("traceableRate", "可溯源率", True),
    ]
    comparison = {}
    for key, label, higher_better in specs:
        cur = current.get(key)
        base = base_metrics.get(key)
        delta = round(cur - base, 4) if isinstance(cur, (int, float)) and isinstance(base, (int, float)) else None
        comparison[key] = {
            "label": label,
            "current": cur,
            "baseline": base,
            "delta": delta,
            "better": None if delta is None else (delta > 0 if higher_better else delta < 0),
        }
    cur_p95 = current.get("latencyMs", {}).get("p95")
    base_p95 = base_metrics.get("latencyMs", {}).get("p95")
    delta_p95 = round(cur_p95 - base_p95, 1) if isinstance(cur_p95, (int, float)) and isinstance(base_p95, (int, float)) else None
    comparison["p95Ms"] = {
        "label": "检索 P95(ms)",
        "current": cur_p95,
        "baseline": base_p95,
        "delta": delta_p95,
        "better": None if delta_p95 is None else delta_p95 < 0,
    }
    return comparison


def build_report(mode: str, results: list[CaseResult], cases: list[Case], corpus_titles: list[str],
                 thresholds: Thresholds, base_url: str, failures: list[str],
                 comparison: dict | None) -> dict:
    metrics = compute_metrics(results)
    return {
        "mode": mode,
        "base_url": base_url,
        "generatedAt": time.strftime("%Y-%m-%dT%H:%M:%S%z"),
        "corpus": {
            "slices": len(corpus_titles),
            "goldTitles": sum(1 for case in cases if not case.negative),
        },
        "cases": {
            "total": len(cases),
            "positive": sum(1 for case in cases if not case.negative),
            "negative": sum(1 for case in cases if case.negative),
        },
        "metrics": metrics,
        "thresholds": asdict(thresholds),
        "failures": failures,
        "passed": not failures,
        "results": [asdict(item) for item in results],
        "comparison": comparison,
    }


class HttpGraphClient:
    """调用线上图检索接口；{@code opener} 可注入以便离线测试。"""

    def __init__(self, base_url: str, token: str = "", timeout: float = DEFAULT_TIMEOUT,
                 hops: int = DEFAULT_HOPS, limit: int = DEFAULT_LIMIT, opener=None):
        self.base_url = base_url.rstrip("/")
        self.token = token
        self.timeout = timeout
        self.hops = hops
        self.limit = limit
        self._opener = opener or urllib.request.urlopen

    def search(self, question: str) -> tuple[dict, float]:
        query = urllib.parse.urlencode({"q": question, "hops": self.hops, "limit": self.limit})
        request = urllib.request.Request(
            self.base_url + QUERY_PATH + "?" + query,
            headers={"Accept": "application/json", "Authorization": f"Bearer {self.token}"})
        start = time.perf_counter()
        with self._opener(request, timeout=self.timeout) as response:
            body = response.read().decode("utf-8")
        latency = (time.perf_counter() - start) * 1000
        payload = json.loads(body)
        if not isinstance(payload, dict) or payload.get("code") != 0:
            raise RuntimeError(f"图检索接口返回失败：{payload}")
        return payload.get("data") or {}, latency


def parse_args(argv: list[str] | None = None) -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="图检索专属评测（命中@3/链路完整性/无效检索率/可溯源率/P95）")
    parser.add_argument("--base-url", default="http://127.0.0.1:8080")
    parser.add_argument("--token", default="")
    parser.add_argument("--mode", default="rule", choices=["rule", "enrich"])
    parser.add_argument("--corpus", default=str(DEFAULT_CORPUS))
    parser.add_argument("--cases", default="")
    parser.add_argument("--out", default=str(DEFAULT_OUT))
    parser.add_argument("--compare", default="")
    parser.add_argument("--top-n", type=int, default=DEFAULT_TOP_N)
    parser.add_argument("--hops", type=int, default=DEFAULT_HOPS)
    parser.add_argument("--limit", type=int, default=DEFAULT_LIMIT)
    parser.add_argument("--timeout", type=float, default=DEFAULT_TIMEOUT)
    parser.add_argument("--min-hit-rate", type=float, default=0.8)
    parser.add_argument("--min-path-completeness", type=float, default=1.0)
    parser.add_argument("--max-invalid-rate", type=float, default=0.2)
    parser.add_argument("--min-traceable-rate", type=float, default=1.0)
    parser.add_argument("--max-p95-ms", type=float, default=50.0)
    return parser.parse_args(argv)


def main(argv: list[str] | None = None) -> int:
    args = parse_args(argv)

    try:
        corpus_titles = load_corpus_titles(Path(args.corpus))
    except (OSError, UnicodeDecodeError) as exc:
        print(f"语料读取失败：{exc}", file=sys.stderr)
        return 2
    if not corpus_titles:
        print("语料为空，无法评测", file=sys.stderr)
        return 2

    try:
        cases = load_cases(args.cases or None)
    except (OSError, json.JSONDecodeError) as exc:
        print(f"用例读取失败：{exc}", file=sys.stderr)
        return 2

    missing = validate_cases(cases, corpus_titles)
    if missing:
        print(f"金标标题不存在于语料：{missing}", file=sys.stderr)
        return 1

    thresholds = Thresholds(min_hit_rate=args.min_hit_rate,
                            min_path_completeness=args.min_path_completeness,
                            max_invalid_rate=args.max_invalid_rate,
                            min_traceable_rate=args.min_traceable_rate,
                            max_p95_ms=args.max_p95_ms)
    client = HttpGraphClient(args.base_url, args.token, args.timeout, args.hops, args.limit)
    results = run_cases(client, cases, args.top_n)
    metrics = compute_metrics(results)
    passed, failures = evaluate(metrics, thresholds)

    comparison = None
    if args.compare:
        try:
            baseline = json.loads(Path(args.compare).read_text(encoding="utf-8"))
        except (OSError, json.JSONDecodeError) as exc:
            print(f"对照报告读取失败：{exc}", file=sys.stderr)
            return 2
        comparison = compare_reports(metrics, baseline)

    report = build_report(args.mode, results, cases, corpus_titles, thresholds,
                          args.base_url, failures, comparison)
    out = Path(args.out)
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")

    print(json.dumps({"mode": args.mode, "metrics": metrics, "thresholds": asdict(thresholds),
                      "failures": failures, "passed": passed, "out": str(out)},
                     ensure_ascii=False, indent=2))
    return 0 if passed else 1


if __name__ == "__main__":
    sys.exit(main())
