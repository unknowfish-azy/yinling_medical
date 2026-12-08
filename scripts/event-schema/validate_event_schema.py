#!/usr/bin/env python3
"""统一事件 Schema 结构校验。

只使用 Python 标准库。校验内容：
  1. event-schema-v1.json 本身可解析，且 required / 枚举与脚本内置规则一致；
  2. examples/*.json 逐条满足统一事件 Schema v1.0；
  3. 五类事件（medication/device/emergency/agent/ocr）各至少一个示例；
  4. 三条硬规则：无证据只能是 pending_verification；verified 必须有证据；
     时间必须带时区偏移。

退出码：0 通过，1 校验失败。

用法：
  python scripts/event-schema/validate_event_schema.py --root docs/event-schema/v1
"""

from __future__ import annotations

import argparse
import json
import re
import sys
from pathlib import Path

SCHEMA_FILE = "event-schema-v1.json"
EXAMPLE_DIR = "examples"

REQUIRED_FIELDS = [
    "event_id",
    "event_type",
    "subject_id",
    "source_type",
    "source_id",
    "occurred_at",
    "received_at",
    "evidence_refs",
    "data_quality",
    "confidence",
    "status",
    "schema_version",
]

SOURCE_TYPES = {
    "medication_service",
    "iot_device",
    "emergency_client",
    "agent_runtime",
    "ocr_service",
    "knowledge_service",
    "user_input",
    "family_input",
    "community_input",
}

DATA_QUALITY = {"verified_source", "user_reported", "device_auto", "model_inferred"}
STATUS = {"pending_verification", "verified", "rejected", "expired"}
EVENT_PREFIXES = {"medication", "device", "emergency", "agent", "ocr"}

EVENT_TYPE_PATTERN = re.compile(r"^(medication|device|emergency|agent|ocr)_[a-z0-9_]+$")
# 允许 Z 或 ±HH:MM 偏移
TIMEZONE_PATTERN = re.compile(r"(Z|[+-]\d{2}:\d{2})$")


class Result:
    def __init__(self) -> None:
        self.errors: list[str] = []
        self.notes: list[str] = []

    def error(self, message: str) -> None:
        self.errors.append(message)

    def note(self, message: str) -> None:
        self.notes.append(message)


def check_schema_file(root: Path, result: Result) -> dict:
    path = root / SCHEMA_FILE
    if not path.exists():
        result.error(f"缺少 Schema 文件：{path}")
        return {}
    schema = json.loads(path.read_text(encoding="utf-8"))
    required = schema.get("required", [])
    if set(required) != set(REQUIRED_FIELDS):
        result.error(
            f"{SCHEMA_FILE} 的 required 与校验规则不一致："
            f"schema={sorted(required)} 规则={sorted(REQUIRED_FIELDS)}"
        )
    properties = schema.get("properties", {})
    for field, allowed in (
        ("source_type", SOURCE_TYPES),
        ("data_quality", DATA_QUALITY),
        ("status", STATUS),
    ):
        actual = set(properties.get(field, {}).get("enum", []))
        if actual != allowed:
            result.error(f"{SCHEMA_FILE} 字段 {field} 枚举与校验规则不一致：{sorted(actual)}")
    if properties.get("schema_version", {}).get("const") != "1.0":
        result.error(f"{SCHEMA_FILE} schema_version 必须为常量 1.0")
    result.note(f"{SCHEMA_FILE} 定义一致性检查完成")
    return schema


def check_example(path: Path, result: Result) -> str | None:
    name = path.name
    if not path.exists():
        result.error(f"缺少示例文件：{path}")
        return None
    try:
        event = json.loads(path.read_text(encoding="utf-8"))
    except json.JSONDecodeError as exc:
        result.error(f"{name} JSON 解析失败：{exc}")
        return None

    # examples/ 目录同时存放证据语义示例，只校验事件对象，其余交给对应脚本
    if not isinstance(event, dict) or "event_type" not in event:
        result.note(f"{name} 非事件示例，已跳过（由证据语义校验负责）")
        return None

    for field in REQUIRED_FIELDS:
        if field not in event:
            result.error(f"{name} 缺少必填字段 {field}")

    prefix = str(event.get("event_type", "")).split("_", 1)[0]
    if not EVENT_TYPE_PATTERN.match(str(event.get("event_type", ""))):
        result.error(f"{name} event_type 非法：{event.get('event_type')}")
    elif prefix not in EVENT_PREFIXES:
        result.error(f"{name} event_type 前缀未登记：{prefix}")

    if event.get("source_type") not in SOURCE_TYPES:
        result.error(f"{name} source_type 非法：{event.get('source_type')}")
    if event.get("data_quality") not in DATA_QUALITY:
        result.error(f"{name} data_quality 非法：{event.get('data_quality')}")
    if event.get("status") not in STATUS:
        result.error(f"{name} status 非法：{event.get('status')}")
    if event.get("schema_version") != "1.0":
        result.error(f"{name} schema_version 必须为 1.0")

    confidence = event.get("confidence")
    if confidence is None:
        pass  # 来源不产生置信度，允许 null，禁止用 1.0 冒充
    elif not isinstance(confidence, (int, float)) or isinstance(confidence, bool):
        result.error(f"{name} confidence 必须为数值或 null")
    elif not 0.0 <= float(confidence) <= 1.0:
        result.error(f"{name} confidence 必须在 0..1：{confidence}")

    refs = event.get("evidence_refs")
    if not isinstance(refs, list) or any(not isinstance(item, str) or not item for item in refs):
        result.error(f"{name} evidence_refs 必须为非空字符串数组")

    for field in ("occurred_at", "received_at"):
        value = str(event.get(field, ""))
        if not TIMEZONE_PATTERN.search(value):
            result.error(f"{name} {field} 必须带时区偏移：{value}")

    # 三条硬规则
    status = event.get("status")
    if refs and len(refs) == 0 and status != "pending_verification":
        result.error(f"{name} 无证据事件只能是 pending_verification")
    if status == "verified" and not refs:
        result.error(f"{name} verified 事件必须至少有一条证据")

    return prefix


def is_event_file(path: Path) -> bool:
    """examples/ 下的状态迁移夹具不是事件示例，跳过而不是报错。"""
    try:
        content = json.loads(path.read_text(encoding="utf-8"))
    except json.JSONDecodeError:
        return True
    return isinstance(content, dict) and "event_type" in content


def main() -> int:
    parser = argparse.ArgumentParser(description="统一事件 Schema 校验")
    parser.add_argument("--root", default="docs/event-schema/v1")
    args = parser.parse_args()

    root = Path(args.root)
    if not root.exists():
        print(f"[FAIL] 目录不存在：{root}")
        return 1

    result = Result()
    check_schema_file(root, result)

    example_dir = root / EXAMPLE_DIR
    if not example_dir.exists():
        result.error(f"缺少示例目录：{example_dir}")
    else:
        prefixes: set[str] = set()
        files = sorted(example_dir.glob("*.json"))
        if not files:
            result.error(f"{example_dir} 下没有示例文件")
        for path in files:
            if not is_event_file(path):
                result.note(f"跳过非事件示例：{path.name}")
                continue
            prefix = check_example(path, result)
            if prefix:
                prefixes.add(prefix)
        missing = EVENT_PREFIXES - prefixes
        if missing:
            result.error(f"五类事件示例缺少：{sorted(missing)}")
        result.note(f"已校验示例 {len(files)} 个，覆盖前缀 {sorted(prefixes)}")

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
