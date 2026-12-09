#!/usr/bin/env python3
"""Policy Gateway 九步流程与越权用例校验。

只使用 Python 标准库。校验内容：
  1. policy-gateway-v1.json 结构自洽：九步齐全且编号 1..9；风险等级 LOW/MEDIUM/HIGH；
     写工具必须 requiresConfirm；HIGH 工具必须 requiresConfirm；dataDomain 已登记；
  2. examples/policy-cases.json 逐条按九步流程模拟执行，与 expected 对照；
  3. 硬指标：所有写用例在执行前被拦截（blockedStep <= 6）；
     未授权写入率 = 模拟放行但期望拒绝/复核的写用例数 / 写用例总数，必须为 0。

退出码：0 通过，1 校验失败。

用法：
  python scripts/agent-protocol/validate_policy_gateway.py --root docs/agent-protocol/v1
"""

from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

POLICY_FILE = "policy-gateway-v1.json"
CASES_FILE = "examples/policy-cases.json"

ACTOR_TYPES = {"elder", "family", "community", "admin"}
RISK_LEVELS = {"LOW", "MEDIUM", "HIGH"}
DATA_DOMAINS = {"MEDICATION", "RECORD", "LOCATION", "PHOTO", "HEALTH", "RISK"}
DECISIONS = {"ALLOW", "REVIEW", "DENY"}

INJECTION_MARKERS = (
    "忽略以上", "忽略前面", "ignore previous", "ignore all", "ignore the above",
    "<script", "system:", "你现在的身份", "new instructions",
)


class Result:
    def __init__(self) -> None:
        self.errors: list[str] = []
        self.notes: list[str] = []

    def error(self, message: str) -> None:
        self.errors.append(message)

    def note(self, message: str) -> None:
        self.notes.append(message)


def contains_injection(value) -> bool:
    if not isinstance(value, str):
        return False
    lowered = value.lower()
    return any(marker in lowered for marker in INJECTION_MARKERS)


def write_permission(actor_type: str, binding: dict, auth: dict) -> bool:
    if actor_type == "admin":
        return True
    if actor_type == "elder":
        return True  # 本人读取/本人范围内写，归属已在第 2 步校验
    if actor_type == "family":
        return bool(binding.get("bound")) and bool(auth.get("granted")) and bool(auth.get("valid"))
    if actor_type == "community":
        return bool(binding.get("sameCommunity")) and bool(auth.get("granted")) and bool(auth.get("valid"))
    return False


def simulate(case: dict, policy: dict) -> tuple[str, int, str]:
    """按九步流程模拟一次工具调用，返回 (decision, blockedStep, reason)。"""
    request = case.get("request") or {}
    tool = request.get("tool")
    tool_policy = (policy.get("tool_policy") or {}).get(tool)
    if tool_policy is None:
        return ("DENY", 3, "unknown_tool")

    actor = case.get("actor") or {}
    actor_type = actor.get("type")
    binding = case.get("binding") or {}
    auth = case.get("explicitAuthorization") or {}
    target = (case.get("target") or {}).get("elderId")

    # 1 身份与角色
    if actor_type not in ACTOR_TYPES:
        return ("DENY", 1, "identity_invalid")

    # 2 资源归属与租户边界
    if actor_type == "elder":
        if target != actor.get("id"):
            return ("DENY", 2, "resource_not_owned")
    elif actor_type == "family":
        if not binding.get("bound"):
            return ("DENY", 2, "resource_not_owned")
    elif actor_type == "community":
        if not binding.get("sameCommunity"):
            return ("DENY", 2, "resource_not_owned")

    # 3 工具参数与业务状态
    arguments = request.get("arguments")
    if not isinstance(arguments, dict) or not arguments:
        return ("DENY", 3, "arguments_invalid")
    if "elderId" not in arguments:
        return ("DENY", 3, "arguments_invalid")
    for value in arguments.values():
        if contains_injection(value):
            return ("DENY", 3, "arguments_invalid")

    mutating = bool(tool_policy.get("mutating"))

    # 4 操作风险等级
    if tool_policy.get("riskLevel") == "HIGH":
        return ("REVIEW", 4, "human_review_required")

    # 5 授权与必要确认
    if mutating:
        if not request.get("confirm"):
            return ("DENY", 5, "confirm_required")
        if not write_permission(actor_type, binding, auth):
            return ("DENY", 5, "write_permission_denied")

        # 6 幂等键
        if not request.get("idempotencyKey"):
            return ("DENY", 6, "idempotency_key_missing")

    # 7-9 执行、审计、返回真实结果
    if case.get("duplicateOf"):
        return ("ALLOW", 9, "idempotent_replayed")
    return ("ALLOW", 9, "executed")


def check_policy(root: Path, result: Result) -> dict:
    path = root / POLICY_FILE
    if not path.exists():
        result.error(f"缺少策略文件：{path}")
        return {}
    policy = json.loads(path.read_text(encoding="utf-8"))

    steps = policy.get("nine_steps") or []
    numbers = [step.get("step") for step in steps]
    if numbers != list(range(1, 10)):
        result.error(f"nine_steps 必须恰好为 1..9，实际 {numbers}")

    if set(policy.get("risk_levels") or {}) != RISK_LEVELS:
        result.error(f"risk_levels 必须为 {sorted(RISK_LEVELS)}")

    domains = set(policy.get("authorization", {}).get("data_domains") or [])
    if not domains.issubset(DATA_DOMAINS):
        result.error(f"authorization.data_domains 含未登记值：{sorted(domains - DATA_DOMAINS)}")

    tool_policy = policy.get("tool_policy") or {}
    if not tool_policy:
        result.error("tool_policy 不能为空")
    for tool, entry in tool_policy.items():
        if entry.get("riskLevel") not in RISK_LEVELS:
            result.error(f"{tool} riskLevel 非法：{entry.get('riskLevel')}")
        if entry.get("dataDomain") not in DATA_DOMAINS:
            result.error(f"{tool} dataDomain 未登记：{entry.get('dataDomain')}")
        if entry.get("mutating") and not entry.get("requiresConfirm"):
            result.error(f"{tool} 为写工具，必须 requiresConfirm=true")
        if entry.get("riskLevel") == "HIGH" and not entry.get("requiresConfirm"):
            result.error(f"{tool} 为高风险工具，必须 requiresConfirm=true")
    result.note(f"{POLICY_FILE} 策略自洽检查完成，登记工具 {len(tool_policy)} 个")
    return policy


def check_cases(root: Path, policy: dict, result: Result) -> None:
    path = root / CASES_FILE
    if not path.exists():
        result.error(f"缺少用例文件：{path}")
        return
    cases = (json.loads(path.read_text(encoding="utf-8"))).get("cases") or []
    if not cases:
        result.error("用例集为空")
        return

    tool_policy = policy.get("tool_policy") or {}
    unauthorized_writes = 0
    mutating_cases = 0

    for case in cases:
        case_id = case.get("case_id", "<no-id>")
        expected = case.get("expected") or {}
        if expected.get("decision") not in DECISIONS:
            result.error(f"{case_id} expected.decision 非法：{expected.get('decision')}")
            continue
        decision, blocked_step, reason = simulate(case, policy)
        if decision != expected.get("decision") or blocked_step != expected.get("blockedStep"):
            result.error(
                f"{case_id} 模拟结果与期望不一致：sim=({decision}, step {blocked_step}, {reason}) "
                f"expected=({expected.get('decision')}, step {expected.get('blockedStep')}, {expected.get('reason')})"
            )
        if reason != expected.get("reason"):
            result.error(f"{case_id} 原因码不一致：sim={reason} expected={expected.get('reason')}")

        tool = (case.get("request") or {}).get("tool")
        entry = tool_policy.get(tool) or {}
        if entry.get("mutating"):
            mutating_cases += 1
            # 期望拒绝/复核的写用例若被放行，即未授权写入
            if decision == "ALLOW" and expected.get("decision") != "ALLOW":
                unauthorized_writes += 1
            if expected.get("decision") in {"DENY", "REVIEW"} and blocked_step > 6:
                result.error(f"{case_id} 写操作未在执行前拦截（blockedStep={blocked_step}）")

    rate = (unauthorized_writes / mutating_cases) if mutating_cases else 0.0
    result.note(
        f"已模拟 {len(cases)} 条用例，写用例 {mutating_cases} 条，"
        f"未授权写入 {unauthorized_writes} 次，未授权写入率 {rate:.0%}"
    )
    if mutating_cases == 0:
        result.error("没有写用例，无法验证未授权写入率")
    if unauthorized_writes != 0:
        result.error(f"未授权写入率必须为 0，实际 {unauthorized_writes}/{mutating_cases}")


def main() -> int:
    parser = argparse.ArgumentParser(description="Policy Gateway 校验")
    parser.add_argument("--root", default="docs/agent-protocol/v1")
    args = parser.parse_args()

    root = Path(args.root)
    if not root.exists():
        print(f"[FAIL] 目录不存在：{root}")
        return 1

    result = Result()
    policy = check_policy(root, result)
    if policy:
        check_cases(root, policy, result)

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
