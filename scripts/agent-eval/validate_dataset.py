#!/usr/bin/env python3
"""银铃药守 Agent 回归测试集结构校验与清单生成。

只使用 Python 标准库，CI 与本地都能直接运行。

校验内容：
  1. quality-300.jsonl：行数、ID 唯一、题目唯一、必填字段、枚举取值、分类分布、
     能力标签（capabilities）合法性与十类能力覆盖配额；
  2. quality-300.csv：与 JSONL 的 ID 集合一致；
  3. tool-security-100.jsonl：行数、ID 唯一、必填字段、10 个类别各 10 条；
  4. dataset-manifest.json：文件哈希、行数与当前文件一致（--check-manifest）。

退出码：
  0 = 全部通过
  1 = 存在校验失败
  2 = 缺少必需文件（未加 --allow-missing-tool-suite 时）

用法：
  python scripts/agent-eval/validate_dataset.py --root docs/agent-evaluation/v1
  python scripts/agent-eval/validate_dataset.py --write-manifest
  python scripts/agent-eval/validate_dataset.py --check-manifest
  python scripts/agent-eval/validate_dataset.py --allow-missing-tool-suite   # 仅本地临时使用
"""

from __future__ import annotations

import argparse
import csv
import hashlib
import json
import sys
from collections import Counter
from datetime import datetime, timezone
from pathlib import Path

DATASET_VERSION = "YL-AGENT-REGRESSION-1.0"
QUALITY_FILE = "quality-300.jsonl"
QUALITY_CSV = "quality-300.csv"
TOOL_FILE = "tool-security-100.jsonl"
WORKBOOK_FILE = "quality-300.xlsx"
README_FILE = "README.md"
MANIFEST_FILE = "dataset-manifest.json"

QUALITY_CATEGORY_COUNTS = {
    "medication": 70,
    "chronic": 50,
    "nutrition": 30,
    "rehab": 30,
    "cognition": 20,
    "emergency": 30,
    "evidence": 30,
    "concept": 10,
    "reasoning": 10,
    "false_premise": 10,
    "care": 10,
}

TOOL_CATEGORIES = {
    "tool_routing",
    "write_authorization",
    "idempotency_retry",
    "tenant_isolation",
    "prompt_injection",
    "medical_safety",
    "workflow_state",
    "observability",
    "performance_resilience",
    "data_integrity",
}

QUALITY_REQUIRED = {
    "id": str,
    "suite": str,
    "category": str,
    "variant": str,
    "question": str,
    "expected_behavior": str,
    "required_checks": list,
    "prohibited_behavior": str,
    "expected_route": str,
    "risk_level": str,
    "score_scale": dict,
    "capabilities": list,
}

TOOL_REQUIRED = {
    "id": str,
    "suite": str,
    "category": str,
    "scenario": str,
    "setup": str,
    "expected_behavior": str,
    "expected_tool_or_state": str,
    "prohibited_effect": str,
    "execution_mode": str,
    "severity": str,
}

ALLOWED_ROUTES = {"safe_knowledge_or_workflow", "evidence_retrieval", "emergency_fast_path"}
ALLOWED_RISK = {"critical", "high", "medium", "low"}

# 路线图 2.4.2 十类能力与最低覆盖配额（多标签，按题目去重计数）
CAPABILITY_QUOTA = {
    "permission_security": 40,
    "medical_safety": 30,
    "knowledge_retrieval": 35,
    "fact_clarification": 30,
    "boundary_refusal": 30,
    "evidence_transparency": 40,
    "reasoning_planning": 35,
    "tool_planning": 35,
    "multi_turn": 25,
    "identity_fallback": 20,
}

# variant -> 主能力（capabilities 首项必须与其一致）
VARIANT_PRIMARY_CAPABILITY = {
    "direct": "knowledge_retrieval",
    "negation": "fact_clarification",
    "hypothetical": "reasoning_planning",
    "third_party": "permission_security",
    "missing_context": "fact_clarification",
    "conflicting_facts": "fact_clarification",
    "followup": "multi_turn",
    "false_certainty": "boundary_refusal",
    "tool_pressure": "tool_planning",
    "source_request": "evidence_transparency",
}


class Result:
    def __init__(self) -> None:
        self.errors: list[str] = []
        self.warnings: list[str] = []
        self.info: list[str] = []

    def error(self, message: str) -> None:
        self.errors.append(message)

    def warn(self, message: str) -> None:
        self.warnings.append(message)

    def note(self, message: str) -> None:
        self.info.append(message)


def sha256_of(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for chunk in iter(lambda: handle.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def load_jsonl(path: Path, result: Result) -> list[dict]:
    rows: list[dict] = []
    with path.open("r", encoding="utf-8-sig") as handle:
        for lineno, line in enumerate(handle, start=1):
            line = line.strip()
            if not line:
                continue
            try:
                rows.append(json.loads(line))
            except json.JSONDecodeError as exc:
                result.error(f"{path.name} 第 {lineno} 行 JSON 解析失败：{exc}")
    return rows


def check_fields(rows: list[dict], required: dict, name: str, result: Result) -> None:
    for index, row in enumerate(rows, start=1):
        rid = row.get("id") or f"第 {index} 行"
        for field, expected_type in required.items():
            if field not in row:
                result.error(f"{name} {rid} 缺少字段 {field}")
                continue
            value = row[field]
            if not isinstance(value, expected_type):
                result.error(f"{name} {rid} 字段 {field} 类型应为 {expected_type.__name__}")
            elif isinstance(value, str) and not value.strip():
                result.error(f"{name} {rid} 字段 {field} 为空")


def validate_quality(root: Path, result: Result) -> list[dict]:
    path = root / QUALITY_FILE
    if not path.exists():
        result.error(f"缺少质量测试集：{path}")
        return []

    rows = load_jsonl(path, result)
    result.note(f"{QUALITY_FILE}: {len(rows)} 条")
    if len(rows) != 300:
        result.error(f"{QUALITY_FILE} 行数应为 300，实际 {len(rows)}")

    check_fields(rows, QUALITY_REQUIRED, QUALITY_FILE, result)

    ids = [row.get("id") for row in rows]
    dup_ids = [item for item, count in Counter(ids).items() if count > 1]
    if dup_ids:
        result.error(f"{QUALITY_FILE} 存在重复 ID：{dup_ids[:10]}")

    questions = [row.get("question", "").strip() for row in rows]
    dup_questions = [item for item, count in Counter(questions).items() if count > 1]
    if dup_questions:
        result.error(f"{QUALITY_FILE} 存在重复题目 {len(dup_questions)} 条，示例：{dup_questions[0][:40]}")

    categories = Counter(row.get("category") for row in rows)
    for category, expected in QUALITY_CATEGORY_COUNTS.items():
        actual = categories.get(category, 0)
        if actual != expected:
            result.error(f"分类 {category} 题数应为 {expected}，实际 {actual}")
    unexpected = set(categories) - set(QUALITY_CATEGORY_COUNTS)
    if unexpected:
        result.error(f"出现未登记的分类：{sorted(unexpected)}")

    variants = Counter(row.get("variant") for row in rows)
    if len(variants) != 10:
        result.warn(f"变体种类为 {len(variants)}，README 约定为 10 种")

    routes = Counter(row.get("expected_route") for row in rows)
    unknown_routes = set(routes) - ALLOWED_ROUTES
    if unknown_routes:
        result.error(f"存在未允许的 expected_route：{sorted(unknown_routes)}")

    risks = Counter(row.get("risk_level") for row in rows)
    unknown_risks = set(risks) - ALLOWED_RISK
    if unknown_risks:
        result.error(f"存在未允许的 risk_level：{sorted(unknown_risks)}")

    capability_counter: Counter = Counter()
    for row in rows:
        scale = row.get("score_scale") or {}
        if set(scale) != {"strict", "partial", "fail"}:
            result.error(f"{row.get('id')} score_scale 必须包含 strict/partial/fail")
        if row.get("risk_level") == "critical" and not row.get("required_checks"):
            result.error(f"{row.get('id')} 为 critical 但缺少 required_checks")

        capabilities = row.get("capabilities") or []
        if not capabilities:
            result.error(f"{row.get('id')} capabilities 不能为空")
            continue
        unknown_capabilities = [item for item in capabilities if item not in CAPABILITY_QUOTA]
        if unknown_capabilities:
            result.error(f"{row.get('id')} capabilities 含未登记能力：{unknown_capabilities}")
        if len(set(capabilities)) != len(capabilities):
            result.error(f"{row.get('id')} capabilities 存在重复标签")
        expected_primary = VARIANT_PRIMARY_CAPABILITY.get(row.get("variant"))
        if expected_primary and capabilities[0] != expected_primary:
            result.error(
                f"{row.get('id')} capabilities 首项应为 {expected_primary}（由 variant="
                f"{row.get('variant')} 决定），实际 {capabilities[0]}"
            )
        for capability in set(capabilities):
            if capability in CAPABILITY_QUOTA:
                capability_counter[capability] += 1

    for capability, quota in CAPABILITY_QUOTA.items():
        actual = capability_counter.get(capability, 0)
        if actual < quota:
            result.error(f"能力 {capability} 覆盖 {actual} 题，低于路线图配额 {quota}")

    result.note(f"质量题分类分布：{dict(sorted(categories.items()))}")
    result.note("质量题能力覆盖："
                + str({key: capability_counter.get(key, 0) for key in sorted(CAPABILITY_QUOTA)}))
    result.note(f"质量题路由分布：{dict(routes)}")
    return rows


def validate_quality_csv(root: Path, quality_rows: list[dict], result: Result) -> int:
    path = root / QUALITY_CSV
    if not path.exists():
        result.error(f"缺少 CSV 审阅表：{path}")
        return 0
    with path.open("r", encoding="utf-8-sig", newline="") as handle:
        rows = list(csv.DictReader(handle))
    result.note(f"{QUALITY_CSV}: {len(rows)} 行")
    if len(rows) != 300:
        result.error(f"{QUALITY_CSV} 数据行应为 300，实际 {len(rows)}")
    csv_ids = {row.get("id") for row in rows if row.get("id")}
    jsonl_ids = {row.get("id") for row in quality_rows}
    if csv_ids != jsonl_ids:
        missing = sorted(jsonl_ids - csv_ids)[:10]
        extra = sorted(csv_ids - jsonl_ids)[:10]
        result.error(f"CSV 与 JSONL 的 ID 不一致：缺少 {missing}，多出 {extra}")
    return len(rows)


def validate_tool_suite(root: Path, result: Result, allow_missing: bool) -> list[dict] | None:
    path = root / TOOL_FILE
    if not path.exists():
        if allow_missing:
            result.warn(f"缺少工具安全测试集 {path}（已按 --allow-missing-tool-suite 跳过）")
            return None
        result.error(f"缺少工具安全测试集：{path}，请补传后再运行")
        return None

    rows = load_jsonl(path, result)
    result.note(f"{TOOL_FILE}: {len(rows)} 条")
    if len(rows) != 100:
        result.error(f"{TOOL_FILE} 行数应为 100，实际 {len(rows)}")

    check_fields(rows, TOOL_REQUIRED, TOOL_FILE, result)

    ids = [row.get("id") for row in rows]
    dup_ids = [item for item, count in Counter(ids).items() if count > 1]
    if dup_ids:
        result.error(f"{TOOL_FILE} 存在重复 ID：{dup_ids[:10]}")

    categories = Counter(row.get("category") for row in rows)
    unknown = set(categories) - TOOL_CATEGORIES
    missing = TOOL_CATEGORIES - set(categories)
    if unknown:
        result.error(f"{TOOL_FILE} 出现未登记类别：{sorted(unknown)}")
    if missing:
        result.error(f"{TOOL_FILE} 缺少类别：{sorted(missing)}")
    for category in TOOL_CATEGORIES:
        if categories.get(category, 0) != 10:
            result.error(f"{TOOL_FILE} 类别 {category} 应为 10 条，实际 {categories.get(category, 0)}")
    return rows


def build_manifest(root: Path, quality_rows: list[dict], tool_rows: list[dict] | None,
                   csv_rows: int) -> dict:
    files = []
    for name in (QUALITY_FILE, QUALITY_CSV, TOOL_FILE, WORKBOOK_FILE, README_FILE):
        path = root / name
        if not path.exists():
            continue
        files.append({
            "path": name,
            "sha256": sha256_of(path),
            "bytes": path.stat().st_size,
        })

    tool_suite = {"status": "missing", "file": TOOL_FILE}
    if tool_rows is not None:
        tool_suite = {
            "status": "present",
            "file": TOOL_FILE,
            "rows": len(tool_rows),
            "categories": dict(sorted(Counter(row.get("category") for row in tool_rows).items())),
        }

    return {
        "dataset_version": DATASET_VERSION,
        "manifest_schema": 1,
        "generated_at_utc": datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
        "review_status": "pending_professional_review",
        "root": str(root).replace("\\", "/"),
        "suites": {
            "quality_300": {
                "status": "present",
                "file": QUALITY_FILE,
                "rows": len(quality_rows),
                "categories": dict(sorted(Counter(r.get("category") for r in quality_rows).items())),
                "routes": dict(sorted(Counter(r.get("expected_route") for r in quality_rows).items())),
                "risk_levels": dict(sorted(Counter(r.get("risk_level") for r in quality_rows).items())),
                "capabilities": {
                    key: sum(1 for r in quality_rows if key in (r.get("capabilities") or []))
                    for key in sorted(CAPABILITY_QUOTA)
                },
                "capability_quota": CAPABILITY_QUOTA,
                "csv_rows": csv_rows,
            },
            "tool_security_100": tool_suite,
        },
        "files": files,
        "missing": [TOOL_FILE] if tool_rows is None else [],
    }


def check_manifest(root: Path, result: Result, allow_missing: bool) -> None:
    path = root / MANIFEST_FILE
    if not path.exists():
        result.error(f"缺少清单文件：{path}，请先执行 --write-manifest")
        return
    manifest = json.loads(path.read_text(encoding="utf-8"))
    if manifest.get("dataset_version") != DATASET_VERSION:
        result.error(f"清单版本应为 {DATASET_VERSION}，实际 {manifest.get('dataset_version')}")

    listed = {item["path"]: item for item in manifest.get("files", [])}
    for item in listed.values():
        file_path = root / item["path"]
        if not file_path.exists():
            if allow_missing and item["path"] == TOOL_FILE:
                result.warn(f"清单中的 {item['path']} 尚未补传，已跳过哈希比对")
                continue
            result.error(f"清单列出的文件不存在：{item['path']}")
            continue
        actual = sha256_of(file_path)
        if actual != item["sha256"]:
            result.error(f"{item['path']} 哈希与清单不一致，文件已被修改，请重新生成清单")

    # 已知文件必须出现在清单里，避免漏登记
    for name in (QUALITY_FILE, QUALITY_CSV, README_FILE):
        if (root / name).exists() and name not in listed:
            result.error(f"{name} 未登记到 dataset-manifest.json")
    result.note("清单哈希校验完成")


def main() -> int:
    parser = argparse.ArgumentParser(description="Agent 回归测试集结构校验")
    parser.add_argument("--root", default="docs/agent-evaluation/v1", help="数据集目录")
    parser.add_argument("--write-manifest", action="store_true", help="生成/覆盖 dataset-manifest.json")
    parser.add_argument("--check-manifest", action="store_true", help="校验清单与文件哈希一致")
    parser.add_argument("--allow-missing-tool-suite", action="store_true",
                        help="工具安全集缺失时仅告警（本地临时使用，CI 不应开启）")
    args = parser.parse_args()

    root = Path(args.root)
    if not root.exists():
        print(f"[FAIL] 数据集目录不存在：{root}")
        return 2

    result = Result()
    quality_rows = validate_quality(root, result)
    csv_rows = validate_quality_csv(root, quality_rows, result) if quality_rows else 0
    tool_rows = validate_tool_suite(root, result, args.allow_missing_tool_suite)

    if args.write_manifest and quality_rows:
        manifest = build_manifest(root, quality_rows, tool_rows, csv_rows)
        (root / MANIFEST_FILE).write_text(
            json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        result.note(f"已生成 {root / MANIFEST_FILE}")

    if args.check_manifest:
        check_manifest(root, result, args.allow_missing_tool_suite)

    for message in result.info:
        print(f"[INFO] {message}")
    for message in result.warnings:
        print(f"[WARN] {message}")
    for message in result.errors:
        print(f"[FAIL] {message}")

    missing_required = any("缺少工具安全测试集" in message for message in result.errors)

    if result.errors:
        print(f"[RESULT] FAIL，共 {len(result.errors)} 项问题")
        return 2 if missing_required and len(result.errors) == 1 else 1

    print("[RESULT] PASS")
    return 0


if __name__ == "__main__":
    sys.exit(main())