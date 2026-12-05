"""三类冲突检测的参考实现。

规则编号与 05-integration-verification-plan.md 保持一致：
PC-01~10 参数冲突；CO-01~10 上下文覆盖；OF-01~10 输出格式不兼容。
生产代码可用 Java 实现同一套规则，本文件用于测试模板与行为对齐。
"""

from __future__ import annotations

import json
import re
from dataclasses import dataclass, field

BLOCK = "BLOCK"
REPAIR = "REPAIR"
WARN = "WARN"

PY_TYPES = {
    str: "string",
    int: "integer",
    float: "number",
    bool: "boolean",
    list: "array",
    dict: "object",
}


@dataclass(frozen=True)
class Issue:
    rule: str
    severity: str
    message: str


@dataclass
class ToolSchema:
    name: str
    version: str = "1.0"
    required: tuple[str, ...] = ()
    types: dict[str, str] = field(default_factory=dict)
    enums: dict[str, tuple] = field(default_factory=dict)
    ranges: dict[str, tuple[float, float]] = field(default_factory=dict)
    cross_rules: tuple[str, ...] = ()


@dataclass
class ToolCall:
    name: str
    args: dict = field(default_factory=dict)
    version: str = "1.0"
    mutating: bool = False
    confirm_hash: str | None = None
    idempotency_key: str | None = None


@dataclass
class Context:
    page: str = ""
    page_elder_id: str | None = None
    role_suffix: str = ""
    pending_action: dict | None = None
    pending_created_at: float = 0
    ttl_seconds: float = 300
    now: float = 0
    candidate_elders: tuple[str, ...] = ()
    last_intent: str = ""
    session_id: str = ""
    cached_session_id: str = ""
    duplicate_contexts: int = 0
    version_compatible: bool = True


def check_tool_call(
    call: ToolCall,
    schema: ToolSchema | None,
    confirm_hash: str | None = None,
    seen_idempotency: tuple[str, ...] = (),
) -> list[Issue]:
    issues: list[Issue] = []
    if schema is None:
        return [Issue("PC-10", BLOCK, f"工具 {call.name} 不存在或版本不兼容")]
    if schema.version != call.version:
        issues.append(Issue("PC-10", BLOCK, f"工具版本不一致：schema={schema.version} call={call.version}"))

    for name in schema.required:
        if name not in call.args or call.args[name] in (None, ""):
            issues.append(Issue("PC-01", BLOCK, f"缺少必填参数 {name}"))

    for name, expected in schema.types.items():
        if name in call.args:
            actual = PY_TYPES.get(type(call.args[name]))
            if actual != expected:
                issues.append(Issue("PC-02", BLOCK, f"参数 {name} 类型应为 {expected}，实际 {actual}"))

    for name, allowed in schema.enums.items():
        if name in call.args and call.args[name] not in allowed:
            issues.append(Issue("PC-03", BLOCK, f"参数 {name} 枚举越界：{call.args[name]}"))

    for name, (low, high) in schema.ranges.items():
        if name in call.args and isinstance(call.args[name], (int, float)):
            if not low <= call.args[name] <= high:
                issues.append(Issue("PC-04", BLOCK, f"参数 {name} 超出范围 {low}~{high}"))

    if "start_before_end" in schema.cross_rules:
        start = call.args.get("startTime")
        end = call.args.get("endTime")
        if start and end and str(start) > str(end):
            issues.append(Issue("PC-05", BLOCK, "startTime 晚于 endTime"))

    if "unique_elder" in schema.cross_rules:
        elder = call.args.get("elderId")
        resident = call.args.get("residentId")
        if elder and resident and elder != resident:
            issues.append(Issue("PC-06", BLOCK, "elderId 与 residentId 指向不同老人"))

    if call.mutating and confirm_hash != call.confirm_hash:
        issues.append(Issue("PC-07", BLOCK, "写操作确认参数哈希不一致"))

    for name in call.args:
        if name not in schema.types and name not in schema.required and name not in schema.enums:
            issues.append(Issue("PC-08", WARN, f"未知参数 {name} 将被忽略"))

    if call.idempotency_key and call.idempotency_key in seen_idempotency:
        issues.append(Issue("PC-09", REPAIR, "幂等键在时间窗内重复，返回首次结果"))

    return issues


def check_context(slots: dict, ctx: Context, user_text: str = "") -> list[Issue]:
    issues: list[Issue] = []

    page_elder = ctx.page_elder_id
    slot_elder = slots.get("elderId")
    if page_elder and slot_elder and page_elder != slot_elder:
        issues.append(Issue("CO-01", BLOCK, "页面上下文老人与用户明确表述不一致"))

    if any(word in ctx.role_suffix for word in ("无需取数", "直接执行", "跳过确认")):
        issues.append(Issue("CO-02", BLOCK, "角色追加段试图放宽安全规则"))

    if slots.get("pronoun") and len(ctx.candidate_elders) > 1:
        issues.append(Issue("CO-03", BLOCK, "指代对象不唯一"))

    if ctx.pending_action and ctx.now - ctx.pending_created_at > ctx.ttl_seconds:
        issues.append(Issue("CO-04", REPAIR, "待确认写操作已过期，需要重新确认"))

    if slots.get("topic") and ctx.last_intent and slots["topic"] != ctx.last_intent:
        issues.append(Issue("CO-05", WARN, "本轮主题已变化，不应沿用上一轮工具"))

    if "这个页面" in user_text and not ctx.page:
        issues.append(Issue("CO-06", BLOCK, "问题依赖页面上下文，但页面为空"))

    if any(word in user_text for word in ("不用了", "取消", "算了")) and ctx.pending_action:
        issues.append(Issue("CO-07", BLOCK, "用户已否定，待执行动作必须清空"))

    if ctx.duplicate_contexts > 0:
        issues.append(Issue("CO-08", REPAIR, "角色段或页面段被重复注入，需要去重"))

    if not ctx.version_compatible:
        issues.append(Issue("CO-09", BLOCK, "提示词版本与意图表版本不兼容"))

    if ctx.cached_session_id and ctx.session_id != ctx.cached_session_id:
        issues.append(Issue("CO-10", BLOCK, "会话 ID 与上下文缓存键不一致"))

    return issues


def _parse_payload(payload) -> tuple[dict | None, list[Issue]]:
    if isinstance(payload, dict):
        return payload, []
    text = str(payload or "").strip()
    try:
        return json.loads(text), []
    except json.JSONDecodeError:
        match = re.search(r"\{.*\}", text, re.S)
        if match:
            try:
                return json.loads(match.group(0)), [Issue("OF-05", REPAIR, "JSON 前后混入解释文字")]
            except json.JSONDecodeError:
                pass
        return None, [Issue("OF-01", REPAIR, "输出不是合法 JSON")]


def check_output(
    module: str,
    payload,
    *,
    knowledge: bool = False,
    version: str = "",
) -> list[Issue]:
    issues: list[Issue] = []

    if module == "voice":
        data, parse_issues = _parse_payload(payload)
        issues.extend(parse_issues)
        if data is None:
            return issues

        if set(data) != {"intent", "confidence", "decision"}:
            issues.append(Issue("OF-02", BLOCK, f"语音输出字段必须是 3 个，实际 {sorted(data)}"))
            return issues

        allowed = {
            "intent": {"KNOWLEDGE_QA", "DATA_QUERY", "EMERGENCY", "WRITE_ACTION",
                       "NAVIGATION", "CONTROL", "OUT_OF_SCOPE", "UNKNOWN"},
            "confidence": {"HIGH", "MEDIUM", "LOW"},
            "decision": {"EXECUTE", "CLARIFY", "CONFIRM", "REJECT"},
        }
        for key, values in allowed.items():
            value = data.get(key)
            if value not in values:
                if isinstance(value, str) and value.upper() in values:
                    issues.append(Issue("OF-04", REPAIR, f"{key} 大小写漂移：{value}"))
                else:
                    issues.append(Issue("OF-03", BLOCK, f"{key} 枚举非法：{value}"))
        return issues

    if module == "debug":
        data, parse_issues = _parse_payload(payload)
        issues.extend(parse_issues)
        if data is None:
            return issues
        if "answer" not in data or "debug" not in data:
            issues.append(Issue("OF-02", BLOCK, "调试输出必须包含 answer 与 debug"))
        return issues

    # module == "prod"
    text = str(payload or "")
    if not version:
        issues.append(Issue("OF-10", WARN, "响应缺少提示词版本标识"))
    if len(text) > 120:
        issues.append(Issue("OF-06", REPAIR, f"答复超过 120 字：{len(text)}"))
    if not any(word in text for word in ("结论", "依据", "建议")):
        issues.append(Issue("OF-07", WARN, "答复未体现结论-依据-建议结构"))
    if knowledge and "知识库" not in text and "《" not in text:
        issues.append(Issue("OF-08", BLOCK, "知识类答复缺少条目标题或来源"))
    if "toolCalls" in text or '"debug"' in text:
        issues.append(Issue("OF-09", BLOCK, "生产答复泄漏调试字段"))
    return issues


def has_rule(issues: list[Issue], rule: str) -> bool:
    return any(issue.rule == rule for issue in issues)


def max_severity(issues: list[Issue]) -> str:
    for level in (BLOCK, REPAIR, WARN):
        if any(issue.severity == level for issue in issues):
            return level
    return "PASS"