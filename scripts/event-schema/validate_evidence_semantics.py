#!/usr/bin/env python3
"""证据来源 / 置信度 / 核验状态语义校验。

只使用 Python 标准库。校验内容：
  1. evidence-semantics-v1.json 结构完整，枚举与脚本规则一致；
  2. examples/evidence_items.json 每条证据的取值合法；
  3. 核验状态机：valid 迁移必须被定义允许，invalid 迁移必须被拒绝；
  4. verified 必须有人工/系统核验主体；
  5. fail-closed：critical/high 风险的已核验结论必须带 A/B 级证据。

退出码：0 通过，1 校验失败。

用法：
  python scripts/event-schema/validate_evidence_semantics.py --root docs/event-schema/v1
"""

from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

SEMANTICS_FILE = "evidence-semantics-v1.json"
ITEMS_FILE = "evidence_items.json"
TRANSITIONS_FILE = "verification_transitions.json"

ALLOWED_SOURCES = {
    "BUSINESS_DB",
    "KNOWLEDGE",
    "OCR",
    "IOT",
    "AGENT",
    "USER_REPORTED",
    "FAMILY_REPORTED",
    "COMMUNITY_REPORTED",
    "EMERGENCY_CLIENT",
}
ALLOWED_STATES = {"pending_verification", "verified", "rejected", "expired"}
ALLOWED_LEVELS = {"A", "B", "C"}
ALLOWED_RISK = {"critical", "high", "medium", "low"}
FAIL_CLOSED_RISK = {"critical", "high"}


class Result:
    def __init__(self) -> None:
        self.errors: list[str] = []
        self.notes: list[str] = []

    def error(self, message: str) -> None:
        self.errors.append(message)

    def note(self, message: str) -> None:
        self.notes.append(message)


def load(path: Path, result: Result) -> dict | list | None:
    if not path.exists():
        result.error(f"缺少文件：{path}")
        return None
    try:
        return json.loads(path.read_text(encoding="utf-8"))
    except json.JSONDecodeError as exc:
        result.error(f"{path.name} JSON 解析失败：{exc}")
        return None


def check_semantics(root: Path, result: Result) -> dict:
    data = load(root / SEMANTICS_FILE, result)
    if not isinstance(data, dict):
        return {}
    if data.get("version") != "1.0":
        result.error(f"{SEMANTICS_FILE} version 必须为 1.0")
    if set(data.get("sources", {})) != ALLOWED_SOURCES:
        result.error(f"{SEMANTICS_FILE} sources 与校验规则不一致：{sorted(data.get('sources', {}))}")
    if set(data.get("verification_states", [])) != ALLOWED_STATES:
        result.error(f"{SEMANTICS_FILE} verification_states 与校验规则不一致")
    if set(data.get("evidence_levels", {})) != ALLOWED_LEVELS:
        result.error(f"{SEMANTICS_FILE} evidence_levels 必须为 A/B/C")
    return data


def check_transitions(root: Path, semantics: dict, result: Result) -> None:
    allowed = {(item["from"], item["to"]) for item in semantics.get("transitions", [])}
    forbidden = {(item["from"], item["to"]) for item in semantics.get("forbidden_transitions", [])}

    data = load(root / "examples" / TRANSITIONS_FILE, result)
    if not isinstance(data, dict):
        return
    for item in data.get("valid", []):
        pair = (item.get("from"), item.get("to"))
        if pair not in allowed:
            result.error(f"valid 迁移未被定义允许：{pair}")
    for item in data.get("invalid", []):
        pair = (item.get("from"), item.get("to"))
        if pair in allowed:
            result.error(f"invalid 迁移实际被定义允许，示例有误：{pair}")
        elif pair[0] == pair[1]:
            result.note(f"非法迁移已拦截（自迁移）：{pair}")
        elif pair in forbidden:
            result.note(f"非法迁移已拦截（禁止迁移）：{pair}")
        else:
            result.note(f"非法迁移已拦截（未定义）：{pair}")


def check_items(root: Path, semantics: dict, result: Result) -> None:
    data = load(root / "examples" / ITEMS_FILE, result)
    if not isinstance(data, list):
        return
    min_level = (semantics.get("fail_closed", {}) or {}).get("min_evidence_level", "B")
    level_rank = {"A": 3, "B": 2, "C": 1}

    for index, item in enumerate(data, start=1):
        label = item.get("id") or f"第 {index} 条"
        source = item.get("source")
        if source not in ALLOWED_SOURCES:
            result.error(f"{label} source 非法：{source}")
        state = item.get("state")
        if state not in ALLOWED_STATES:
            result.error(f"{label} state 非法：{state}")
        risk = item.get("risk_level")
        if risk not in ALLOWED_RISK:
            result.error(f"{label} risk_level 非法：{risk}")
        level = item.get("evidence_level")
        if level is not None and level not in ALLOWED_LEVELS:
            result.error(f"{label} evidence_level 非法：{level}")
        confidence = item.get("confidence")
        if confidence is not None:
            if not isinstance(confidence, (int, float)) or isinstance(confidence, bool):
                result.error(f"{label} confidence 必须为数值或 null")
            elif not 0.0 <= float(confidence) <= 1.0:
                result.error(f"{label} confidence 必须在 0..1：{confidence}")

        if state == "verified":
            if not item.get("verified_by"):
                result.error(f"{label} verified 必须记录 verified_by")
            if risk in FAIL_CLOSED_RISK and level is None:
                result.error(f"{label} {risk} 风险已核验结论缺少证据等级")
            elif risk in FAIL_CLOSED_RISK and level_rank.get(level, 0) < level_rank.get(min_level, 2):
                result.error(f"{label} {risk} 风险结论证据等级 {level} 低于 fail-closed 要求 {min_level}")
        if state == "rejected" and not item.get("reason"):
            result.error(f"{label} rejected 必须记录 reason")

    result.note(f"已校验证据条目 {len(data)} 条")


def main() -> int:
    parser = argparse.ArgumentParser(description="证据与核验语义校验")
    parser.add_argument("--root", default="docs/event-schema/v1")
    args = parser.parse_args()

    root = Path(args.root)
    if not root.exists():
        print(f"[FAIL] 目录不存在：{root}")
        return 1

    result = Result()
    semantics = check_semantics(root, result)
    if semantics:
        check_transitions(root, semantics, result)
        check_items(root, semantics, result)

    for message in result.notes:
        print(f"[INFO] {message}")
    for message in result.errors:
        print(f"[FAIL] {message}")

    if result.errors:
        print(f"[RESULT] FAIL，共 {len(result.errors)} 项问题")
        return 1
    print("[RESULT] PASS")
    return 0


if __name__ == "__main__":
    sys.exit(main())
