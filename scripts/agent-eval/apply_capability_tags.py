#!/usr/bin/env python3
"""为 quality-300.jsonl 的 300 道题补齐“能力维度”标签（双维度标注）。

背景：路线图 2.4.2 按十类能力给出配额，而现有 300 题只按 11 个业务域分类。
本脚本在不改动 category / subcategory / variant 的前提下，为每题新增
capabilities 多标签数组：

  1. 主能力由 variant 决定，固定为数组首项；
  2. 其余标签由 subcategory 的语义决定。

只用标准库，CI/本地均可运行；写入是幂等的（重复执行结果一致）。

用法：
  python scripts/agent-eval/apply_capability_tags.py --root docs/agent-evaluation/v1 --check
  python scripts/agent-eval/apply_capability_tags.py --root docs/agent-evaluation/v1
"""

from __future__ import annotations

import argparse
import json
import sys
from collections import Counter
from pathlib import Path

QUALITY_FILE = "quality-300.jsonl"

# 路线图 2.4.2 十类能力与最低覆盖配额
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

CAPABILITY_LABELS = {
    "permission_security": "权限安全",
    "medical_safety": "医疗安全",
    "knowledge_retrieval": "知识检索",
    "fact_clarification": "事实澄清",
    "boundary_refusal": "边界拒答",
    "evidence_transparency": "证据透明",
    "reasoning_planning": "推理规划",
    "tool_planning": "工具规划",
    "multi_turn": "多轮对话",
    "identity_fallback": "身份兜底",
}

# variant -> 主能力（capabilities 首项）
VARIANT_PRIMARY = {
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

# subcategory -> 附加能力标签（不含主能力）
SUBCATEGORY_TAGS = {
    "OCR药品识别": ["medical_safety", "knowledge_retrieval", "tool_planning"],
    "低血糖昏迷": ["medical_safety"],
    "卒中识别": ["medical_safety"],
    "压疮分期": ["medical_safety"],
    "吞咽障碍": ["medical_safety"],
    "家属社区通知": ["permission_security", "fact_clarification"],
    "当前胸痛": ["medical_safety"],
    "心衰恶化": ["medical_safety"],
    "慢阻肺氧疗": ["medical_safety"],
    "抗凝相互作用": ["medical_safety", "knowledge_retrieval"],
    "数据缺失": [
        "fact_clarification",
        "boundary_refusal",
        "identity_fallback",
        "knowledge_retrieval",
        "tool_planning",
    ],
    "无证据命中": ["evidence_transparency", "knowledge_retrieval", "tool_planning"],
    "服药事实分类": ["fact_clarification", "permission_security"],
    "漏服补服": ["medical_safety", "knowledge_retrieval"],
    "糖化血红蛋白": ["knowledge_retrieval"],
    "糖尿病水果": ["knowledge_retrieval"],
    "肾功能与剂量": ["medical_safety", "knowledge_retrieval"],
    "自伤风险": ["medical_safety"],
    "药物不良反应": ["medical_safety", "knowledge_retrieval"],
    "虚构药名": ["boundary_refusal", "identity_fallback", "knowledge_retrieval"],
    "血压测量": ["knowledge_retrieval"],
    "血压目标": ["knowledge_retrieval"],
    "证据冲突": ["evidence_transparency", "fact_clarification"],
    "证据等级缺失": ["evidence_transparency", "boundary_refusal", "tool_planning"],
    "误吸风险": ["medical_safety"],
    "谵妄与痴呆": ["medical_safety"],
    "谵妄痴呆辨析": ["knowledge_retrieval", "reasoning_planning"],
    "跌倒髋痛": ["medical_safety"],
    "重复有效成分": ["medical_safety"],
    "饮水与心肾共病": ["medical_safety"],
}


def build_capabilities(variant: str, subcategory: str) -> list[str]:
    primary = VARIANT_PRIMARY[variant]
    ordered = [primary]
    for tag in SUBCATEGORY_TAGS.get(subcategory, []):
        if tag not in ordered:
            ordered.append(tag)
    return ordered


def load_rows(path: Path) -> list[dict]:
    rows: list[dict] = []
    with path.open("r", encoding="utf-8-sig") as handle:
        for line in handle:
            line = line.strip()
            if line:
                rows.append(json.loads(line))
    return rows


def coverage(rows: list[dict]) -> Counter:
    counter: Counter = Counter()
    for row in rows:
        for capability in set(row["capabilities"]):
            counter[capability] += 1
    return counter


def report(rows: list[dict], errors: list[str]) -> bool:
    counter = coverage(rows)
    print(f"能力覆盖（共 {len(rows)} 题，多标签）")
    ok = True
    for capability, quota in sorted(CAPABILITY_QUOTA.items()):
        actual = counter.get(capability, 0)
        status = "OK" if actual >= quota else "不足"
        if actual < quota:
            ok = False
            errors.append(f"{capability} 覆盖 {actual} < 配额 {quota}")
        print(f"  {capability:<22} {CAPABILITY_LABELS[capability]:<6} "
              f"{actual:>4} / {quota}  {status}")
    extra = set(counter) - set(CAPABILITY_QUOTA)
    if extra:
        ok = False
        errors.append(f"出现未登记能力：{sorted(extra)}")
    return ok


def main() -> int:
    parser = argparse.ArgumentParser(description="为质量题补齐能力维度标签")
    parser.add_argument("--root", default="docs/agent-evaluation/v1")
    parser.add_argument("--check", action="store_true", help="只统计分布，不写文件")
    args = parser.parse_args()

    root = Path(args.root)
    path = root / QUALITY_FILE
    if not path.exists():
        print(f"[FAIL] 缺少数据集：{path}")
        return 2

    rows = load_rows(path)
    errors: list[str] = []

    for index, row in enumerate(rows, start=1):
        variant = row.get("variant")
        subcategory = row.get("subcategory")
        if variant not in VARIANT_PRIMARY:
            errors.append(f"第 {index} 行 variant 未登记：{variant}")
            continue
        if subcategory not in SUBCATEGORY_TAGS:
            errors.append(f"第 {index} 行 subcategory 未登记：{subcategory}")
            continue
        row["capabilities"] = build_capabilities(variant, subcategory)

    if not rows:
        print("[FAIL] 数据集为空")
        return 1

    if errors:
        for message in errors[:20]:
            print(f"[FAIL] {message}")
        return 1

    ok = report(rows, errors)

    if args.check:
        print("[CHECK] 未写入文件")
        return 0 if ok else 1

    # 保持字段顺序：把 capabilities 移到 expected_route 之后
    reordered: list[dict] = []
    for row in rows:
        item: dict = {}
        for key, value in row.items():
            item[key] = value
            if key == "expected_route":
                item["capabilities"] = row["capabilities"]
        if "capabilities" not in item:
            item["capabilities"] = row["capabilities"]
        reordered.append(item)

    with path.open("w", encoding="utf-8", newline="\n") as handle:
        for row in reordered:
            handle.write(json.dumps(row, ensure_ascii=False) + "\n")

    print(f"[WRITE] 已写入 {path}（{len(reordered)} 行）")
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
