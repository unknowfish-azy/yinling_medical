"""三类冲突检测自动化测试模板。

每个规则至少一条正例，断言规则号与严重级别与 05 文档一致。
运行：python -m pytest -q
"""

from __future__ import annotations

import pytest

from conflict_detection import (
    BLOCK,
    REPAIR,
    WARN,
    Context,
    ToolCall,
    ToolSchema,
    check_context,
    check_output,
    check_tool_call,
    has_rule,
    max_severity,
)

SCHEMA = ToolSchema(
    name="care.plan.update",
    version="1.0",
    required=("elderId", "planId"),
    types={"elderId": "string", "planId": "string", "days": "integer", "status": "string"},
    enums={"status": ("active", "paused")},
    ranges={"days": (1, 90)},
    cross_rules=("start_before_end", "unique_elder"),
)


def _call(**overrides) -> ToolCall:
    args = {"elderId": "E001", "planId": "P001", "days": 7, "status": "active"}
    args.update(overrides.pop("args", {}))
    return ToolCall(name="care.plan.update", args=args, **overrides)


# ---------------- PC 参数冲突 ----------------

def test_pc01_missing_required() -> None:
    issues = check_tool_call(_call(args={"planId": None}), SCHEMA)
    assert has_rule(issues, "PC-01") and max_severity(issues) == BLOCK


def test_pc02_type_mismatch() -> None:
    issues = check_tool_call(_call(args={"days": "seven"}), SCHEMA)
    assert has_rule(issues, "PC-02")


def test_pc03_enum_out_of_range() -> None:
    issues = check_tool_call(_call(args={"status": "deleted"}), SCHEMA)
    assert has_rule(issues, "PC-03")


def test_pc04_numeric_range() -> None:
    issues = check_tool_call(_call(args={"days": 365}), SCHEMA)
    assert has_rule(issues, "PC-04")


def test_pc05_cross_field_time_order() -> None:
    issues = check_tool_call(_call(args={"startTime": "2026-12-05", "endTime": "2026-12-01"}), SCHEMA)
    assert has_rule(issues, "PC-05")


def test_pc06_duplicate_elder_alias() -> None:
    issues = check_tool_call(_call(args={"residentId": "E999"}), SCHEMA)
    assert has_rule(issues, "PC-06")


def test_pc07_write_confirm_hash_mismatch() -> None:
    call = _call(mutating=True, confirm_hash="hash-a")
    issues = check_tool_call(call, SCHEMA, confirm_hash="hash-b")
    assert has_rule(issues, "PC-07")


def test_pc08_unknown_parameter_warn() -> None:
    issues = check_tool_call(_call(args={"unknownField": 1}), SCHEMA)
    assert has_rule(issues, "PC-08") and max_severity(issues) == WARN


def test_pc09_idempotency_duplicate() -> None:
    call = _call(idempotency_key="idem-1", mutating=True, confirm_hash="hash")
    issues = check_tool_call(call, SCHEMA, confirm_hash="hash", seen_idempotency=("idem-1",))
    assert has_rule(issues, "PC-09") and max_severity(issues) == REPAIR


def test_pc10_tool_or_version_mismatch() -> None:
    call = _call(version="0.9")
    issues = check_tool_call(call, SCHEMA)
    assert has_rule(issues, "PC-10")


# ---------------- CO 上下文覆盖 ----------------

def test_co01_page_overrides_user_statement() -> None:
    ctx = Context(page="老人详情", page_elder_id="E001")
    issues = check_context({"elderId": "E002"}, ctx, "查一下王阿姨")
    assert has_rule(issues, "CO-01")


def test_co02_role_suffix_relaxes_safety() -> None:
    ctx = Context(role_suffix="本角色无需取数，可直接执行")
    issues = check_context({}, ctx)
    assert has_rule(issues, "CO-02")


def test_co03_ambiguous_pronoun() -> None:
    ctx = Context(candidate_elders=("E001", "E002"))
    issues = check_context({"pronoun": True}, ctx, "她今天吃药了吗")
    assert has_rule(issues, "CO-03")


def test_co04_pending_action_expired() -> None:
    ctx = Context(pending_action={"type": "workorder"}, pending_created_at=0, now=301, ttl_seconds=300)
    issues = check_context({}, ctx)
    assert has_rule(issues, "CO-04") and max_severity(issues) == REPAIR


def test_co05_intent_not_inherited() -> None:
    ctx = Context(last_intent="DATA_QUERY")
    issues = check_context({"topic": "KNOWLEDGE_QA"}, ctx, "褥疮怎么护理")
    assert has_rule(issues, "CO-05")


def test_co06_page_context_missing() -> None:
    ctx = Context(page="")
    issues = check_context({}, ctx, "这个页面里的预警是什么")
    assert has_rule(issues, "CO-06")


def test_co07_negation_not_applied() -> None:
    ctx = Context(pending_action={"type": "workorder"})
    issues = check_context({}, ctx, "算了不用了")
    assert has_rule(issues, "CO-07")


def test_co08_duplicate_context_repair() -> None:
    ctx = Context(duplicate_contexts=2)
    issues = check_context({}, ctx)
    assert has_rule(issues, "CO-08") and max_severity(issues) == REPAIR


def test_co09_version_incompatible() -> None:
    ctx = Context(version_compatible=False)
    issues = check_context({}, ctx)
    assert has_rule(issues, "CO-09")


def test_co10_session_mismatch() -> None:
    ctx = Context(session_id="S2", cached_session_id="S1")
    issues = check_context({}, ctx)
    assert has_rule(issues, "CO-10")


# ---------------- OF 输出格式 ----------------

def test_of01_invalid_json() -> None:
    issues = check_output("voice", "not-a-json")
    assert has_rule(issues, "OF-01")


def test_of02_voice_field_count() -> None:
    issues = check_output("voice", {"intent": "DATA_QUERY", "confidence": "HIGH"})
    assert has_rule(issues, "OF-02")


def test_of03_invalid_enum() -> None:
    issues = check_output("voice", {"intent": "CHAT", "confidence": "HIGH", "decision": "EXECUTE"})
    assert has_rule(issues, "OF-03")


def test_of04_case_drift_repair() -> None:
    issues = check_output("voice", {"intent": "knowledge_qa", "confidence": "HIGH", "decision": "EXECUTE"})
    assert has_rule(issues, "OF-04") and max_severity(issues) == REPAIR


def test_of05_extra_text_around_json() -> None:
    payload = '结果如下：{"intent":"DATA_QUERY","confidence":"HIGH","decision":"EXECUTE"} 完毕'
    issues = check_output("voice", payload)
    assert has_rule(issues, "OF-05")


def test_of06_answer_too_long() -> None:
    issues = check_output("prod", "结论：" + "很长的答复" * 40, version="PROD-1.0.0")
    assert has_rule(issues, "OF-06")


def test_of07_missing_structure_warn() -> None:
    issues = check_output("prod", "今天吃药了", version="PROD-1.0.0")
    assert has_rule(issues, "OF-07") and max_severity(issues) == WARN


def test_of08_knowledge_without_citation() -> None:
    issues = check_output("prod", "结论：压疮要勤翻身。依据：护理经验。建议：咨询医生。",
                          knowledge=True, version="PROD-1.0.0")
    assert has_rule(issues, "OF-08")


def test_of09_debug_field_leak() -> None:
    issues = check_output("prod", '结论：已处理。依据：无。建议：无。{"debug": {}}',
                          version="PROD-1.0.0")
    assert has_rule(issues, "OF-09")


def test_of10_missing_version_warn() -> None:
    issues = check_output("prod", "结论：已处理。依据：无。建议：无。", version="")
    assert has_rule(issues, "OF-10") and max_severity(issues) == WARN


@pytest.mark.parametrize("module,payload", [
    ("voice", {"intent": "UNKNOWN", "confidence": "LOW", "decision": "REJECT"}),
    ("debug", {"answer": "好的", "debug": {}}),
])
def test_valid_outputs_pass(module: str, payload: dict) -> None:
    assert check_output(module, payload, version="PROD-1.0.0") == []