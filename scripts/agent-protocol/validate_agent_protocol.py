#!/usr/bin/env python3
"""Agent 结构化输入输出协议 v1.0 校验。

只使用 Python 标准库。校验内容：
  1. agent-protocol-v1.json 可解析，definitions 与 kind 枚举一致；
  2. examples/*.json 逐条按 kind 选择 definition 做结构校验（类型/枚举/必填/长度/范围）；
  3. 语义硬规则：
     - response：degraded=true 必须带 notice；dataIncomplete=true 必须有 failedTools；
       wakeConfidence 落在 0..1；protocolVersion 固定 1.0；
     - stream_event：事件名已登记；meta/done/error 必须带 protocol=v1；
       done→completed、error→failed；delta 必须有 text；step.status 只能是 success/failed；
     - inter_agent_message：uncertainties 必填；高风险结论不得为空不确定性；
       requiresHumanReview=true 时 policyDecision 不得为 auto_execute；
     - request：message/sessionId 非空；roleKey 合法。

退出码：0 通过，1 校验失败。

用法：
  python scripts/agent-protocol/validate_agent_protocol.py --root docs/agent-protocol/v1
"""

from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

SCHEMA_FILE = "agent-protocol-v1.json"
EXAMPLE_DIR = "examples"

KINDS = {"request", "response", "stream_event", "inter_agent_message", "tool_call_request"}
EVENTS = {"meta", "delta", "reset", "step", "evidence", "done", "error"}
STEP_STATUS = {"success", "failed"}
POLICY_DECISIONS = {"auto_execute", "review_required", "denied"}
ROLE_KEYS = {"safety", "adherence", "communicate", "brief"}


class Result:
    def __init__(self) -> None:
        self.errors: list[str] = []
        self.notes: list[str] = []

    def error(self, message: str) -> None:
        self.errors.append(message)

    def note(self, message: str) -> None:
        self.notes.append(message)


# ---------------------------------------------------------------- 迷你结构校验

def type_ok(value, expected: str) -> bool:
    if expected == "object":
        return isinstance(value, dict)
    if expected == "array":
        return isinstance(value, list)
    if expected == "string":
        return isinstance(value, str)
    if expected == "integer":
        return isinstance(value, int) and not isinstance(value, bool)
    if expected == "number":
        return isinstance(value, (int, float)) and not isinstance(value, bool)
    if expected == "boolean":
        return isinstance(value, bool)
    if expected == "null":
        return value is None
    return True


def validate(value, schema: dict, path: str, result: Result) -> None:
    if not isinstance(schema, dict):
        return
    expected = schema.get("type")
    if expected is not None:
        allowed = expected if isinstance(expected, list) else [expected]
        if not any(type_ok(value, item) for item in allowed):
            result.error(f"{path} 类型应为 {allowed}，实际 {type(value).__name__}")
            return
    if "const" in schema and value != schema["const"]:
        result.error(f"{path} 必须等于常量 {schema['const']!r}")
    if "enum" in schema and value not in schema["enum"]:
        result.error(f"{path} 取值非法：{value!r}，允许 {schema['enum']}")
    if isinstance(value, str) and "minLength" in schema and len(value) < schema["minLength"]:
        result.error(f"{path} 长度不足 {schema['minLength']}")
    if isinstance(value, (int, float)) and not isinstance(value, bool):
        if "minimum" in schema and value < schema["minimum"]:
            result.error(f"{path} 小于最小值 {schema['minimum']}")
        if "maximum" in schema and value > schema["maximum"]:
            result.error(f"{path} 大于最大值 {schema['maximum']}")
    if isinstance(value, list) and isinstance(schema.get("items"), dict):
        for index, item in enumerate(value):
            validate(item, schema["items"], f"{path}[{index}]", result)
    if isinstance(value, dict):
        for field in schema.get("required", []):
            if field not in value:
                result.error(f"{path} 缺少必填字段 {field}")
        properties = schema.get("properties", {})
        for field, subschema in properties.items():
            if field in value:
                validate(value[field], subschema, f"{path}.{field}", result)


# ---------------------------------------------------------------- 语义硬规则

def semantic_check(item: dict, name: str, result: Result) -> None:
    kind = item.get("kind")

    if kind == "request":
        if not str(item.get("message", "")).strip():
            result.error(f"{name} request.message 不能为空")
        if not str(item.get("sessionId", "")).strip():
            result.error(f"{name} request.sessionId 不能为空")
        if item.get("roleKey") not in ROLE_KEYS:
            result.error(f"{name} request.roleKey 非法：{item.get('roleKey')}")

    elif kind == "response":
        if item.get("protocolVersion") != "1.0":
            result.error(f"{name} response.protocolVersion 必须为 1.0")
        if item.get("degraded") is True and not str(item.get("notice") or "").strip():
            result.error(f"{name} degraded=true 时必须携带 notice")
        if item.get("dataIncomplete") is True and not item.get("failedTools"):
            result.error(f"{name} dataIncomplete=true 时 failedTools 不能为空")
        confidence = item.get("wakeConfidence")
        if confidence is not None and not 0.0 <= float(confidence) <= 1.0:
            result.error(f"{name} wakeConfidence 必须落在 0..1")

    elif kind == "stream_event":
        event = item.get("event")
        if event not in EVENTS:
            result.error(f"{name} stream_event.event 未登记：{event}")
        if event in {"meta", "done", "error"} and item.get("protocol") != "v1":
            result.error(f"{name} {event} 事件必须携带 protocol=v1")
        if event == "done" and item.get("finishReason") != "completed":
            result.error(f"{name} done 事件 finishReason 必须为 completed")
        if event == "error" and item.get("finishReason") != "failed":
            result.error(f"{name} error 事件 finishReason 必须为 failed")
        if event == "delta" and not isinstance(item.get("text"), str):
            result.error(f"{name} delta 事件必须携带 text 字符串")
        if event == "step":
            status = (item.get("data") or {}).get("status")
            if status not in STEP_STATUS:
                result.error(f"{name} step.status 只能为 {sorted(STEP_STATUS)}，实际 {status}")

    elif kind == "inter_agent_message":
        uncertainties = item.get("uncertainties")
        if not isinstance(uncertainties, list):
            result.error(f"{name} uncertainties 必须为数组（必填）")
        output = item.get("output") or {}
        if isinstance(output, dict) and output.get("riskLevel") in {"high", "critical"}:
            if not uncertainties:
                result.error(f"{name} 高风险结论不得为空不确定性（路线图 7.2）")
        if item.get("requiresHumanReview") is True and item.get("policyDecision") == "auto_execute":
            result.error(f"{name} requiresHumanReview=true 时不得 auto_execute")
        if item.get("policyDecision") not in POLICY_DECISIONS:
            result.error(f"{name} policyDecision 非法：{item.get('policyDecision')}")

    elif kind == "tool_call_request":
        if item.get("riskLevel") not in {"LOW", "MEDIUM", "HIGH"}:
            result.error(f"{name} riskLevel 非法：{item.get('riskLevel')}")


# ---------------------------------------------------------------- 主流程

def check_schema(root: Path, result: Result) -> dict:
    path = root / SCHEMA_FILE
    if not path.exists():
        result.error(f"缺少协议文件：{path}")
        return {}
    schema = json.loads(path.read_text(encoding="utf-8"))
    definitions = schema.get("definitions", {})
    if set(definitions) != KINDS:
        result.error(f"definitions 与 kind 枚举不一致：schema={sorted(definitions)} 预期={sorted(KINDS)}")
    kind_enum = (schema.get("properties", {}).get("kind", {}) or {}).get("enum", [])
    if set(kind_enum) != KINDS:
        result.error(f"顶层 kind 枚举与 definitions 不一致：{sorted(kind_enum)}")
    result.note(f"{SCHEMA_FILE} 定义一致性检查完成")
    return schema


def main() -> int:
    parser = argparse.ArgumentParser(description="Agent 结构化协议校验")
    parser.add_argument("--root", default="docs/agent-protocol/v1")
    args = parser.parse_args()

    root = Path(args.root)
    if not root.exists():
        print(f"[FAIL] 目录不存在：{root}")
        return 1

    result = Result()
    schema = check_schema(root, result)
    definitions = schema.get("definitions", {})

    example_dir = root / EXAMPLE_DIR
    if not example_dir.exists():
        result.error(f"缺少示例目录：{example_dir}")
    else:
        files = sorted(example_dir.glob("*.json"))
        if not files:
            result.error(f"{example_dir} 下没有示例文件")
        checked = 0
        for path in files:
            try:
                payload = json.loads(path.read_text(encoding="utf-8"))
            except json.JSONDecodeError as exc:
                result.error(f"{path.name} JSON 解析失败：{exc}")
                continue
            items = payload if isinstance(payload, list) else [payload]
            for index, item in enumerate(items):
                label = path.name if not isinstance(payload, list) else f"{path.name}[{index}]"
                if not isinstance(item, dict):
                    result.error(f"{label} 必须是 JSON 对象")
                    continue
                kind = item.get("kind")
                if kind is None and "cases" in item:
                    result.note(f"跳过非协议报文：{path.name}（Policy 用例集，由 validate_policy_gateway.py 负责）")
                    continue
                if kind not in definitions:
                    result.error(f"{label} kind 未登记：{kind}")
                    continue
                validate(item, definitions[kind], label, result)
                semantic_check(item, label, result)
                checked += 1
        result.note(f"已校验示例 {len(files)} 个文件、{checked} 条报文")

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
