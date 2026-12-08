#!/usr/bin/env python3
"""提醒响应规则基线数据集校验（任务 12）。

只使用 Python 标准库。校验内容：
  1. 数据集可解析，版本固定为 resp-baseline-v1；
  2. 样本结构完整：id 唯一、label ∈ {0,1}、标签来源为四级之一、context 字段齐全；
  3. 字段取值范围合法（时段 0-23、星期 1-7、比率 0-1、延迟非负）；
  4. 语义硬规则：
     - delivered=false 的样本 label 必须为 0（未送达不能判定为未响应）；
     - 标签来源必须覆盖 system/user/family/professional 四级；
     - 正负例比例均衡（0.2~0.8），避免单一类别。

退出码：0 通过，1 校验失败。

用法：
  python scripts/ml/validate_reminder_baseline.py
  python scripts/ml/validate_reminder_baseline.py --file <数据集路径>
"""

from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

EXPECTED_VERSION = "resp-baseline-v1"
LABEL_SOURCES = {"system", "user", "family", "professional"}
LEVELS = {"high", "medium", "low", "neutral"}

CONTEXT_FIELDS = {
    "planHour": int,
    "dayOfWeek": int,
    "holiday": bool,
    "channel": str,
    "delivered": bool,
    "responseDelayMean": (int, float),
    "responseDelayMedian": (int, float),
    "responseDelayStd": (int, float),
    "recentResponseRate": (int, float),
    "historyWindowDays": int,
    "consecutiveMissed": int,
    "deviceOnlineRate": (int, float),
    "lastOfflineMinutes": int,
    "deviceOffline": bool,
    "deviceDataAvailable": bool,
    "preferredChannel": str,
    "channelMatched": bool,
    "interactionDelta": (int, float),
}


class Result:
    def __init__(self) -> None:
        self.errors: list[str] = []
        self.notes: list[str] = []

    def error(self, message: str) -> None:
        self.errors.append(message)

    def note(self, message: str) -> None:
        self.notes.append(message)


def default_file() -> Path:
    return Path(__file__).resolve().parents[2] / "src" / "main" / "resources" / "evaluation" \
        / "reminder-response-baseline-set.json"


def validate_context(result: Result, sample_id: str, ctx: dict) -> None:
    for field, expected in CONTEXT_FIELDS.items():
        if field not in ctx:
            result.error(f"{sample_id}: context 缺少字段 {field}")
            continue
        value = ctx[field]
        if not isinstance(value, expected):
            result.error(f"{sample_id}: {field} 类型应为 {expected}，实际 {type(value).__name__}")
            continue
        if field == "planHour" and not 0 <= value <= 23:
            result.error(f"{sample_id}: planHour 越界 {value}")
        if field == "dayOfWeek" and not 1 <= value <= 7:
            result.error(f"{sample_id}: dayOfWeek 越界 {value}")
        if field in {"recentResponseRate", "deviceOnlineRate"} and not 0 <= value <= 1:
            result.error(f"{sample_id}: {field} 必须在 0-1 之间：{value}")
        if field in {"responseDelayMean", "responseDelayMedian", "responseDelayStd",
                     "historyWindowDays", "consecutiveMissed", "lastOfflineMinutes"} and value < 0:
            result.error(f"{sample_id}: {field} 不能为负：{value}")
        if field == "interactionDelta" and not -1 <= value <= 1:
            result.error(f"{sample_id}: interactionDelta 必须在 -1~1 之间：{value}")


def validate(file: Path) -> Result:
    result = Result()
    if not file.exists():
        result.error(f"数据集不存在：{file}")
        return result
    try:
        root = json.loads(file.read_text(encoding="utf-8"))
    except json.JSONDecodeError as exc:
        result.error(f"JSON 解析失败：{exc}")
        return result

    version = root.get("version")
    if version != EXPECTED_VERSION:
        result.error(f"数据集版本应为 {EXPECTED_VERSION}，实际 {version}")
    else:
        result.note(f"数据集版本固定：{version}")

    samples = root.get("samples")
    if not isinstance(samples, list) or not samples:
        result.error("samples 必须是非空数组")
        return result

    ids: set[str] = set()
    positives = 0
    sources: dict[str, int] = {key: 0 for key in LABEL_SOURCES}
    for index, sample in enumerate(samples):
        sample_id = sample.get("id", f"index={index}")
        if sample_id in ids:
            result.error(f"样本 id 重复：{sample_id}")
        ids.add(sample_id)

        label = sample.get("label")
        if label not in (0, 1):
            result.error(f"{sample_id}: label 只能是 0 或 1，实际 {label}")
        else:
            positives += int(label)

        source = sample.get("labelSource")
        if source not in LABEL_SOURCES:
            result.error(f"{sample_id}: 非法标签来源 {source}")
        else:
            sources[source] += 1

        ctx = sample.get("context")
        if not isinstance(ctx, dict):
            result.error(f"{sample_id}: context 必须是对象")
            continue
        validate_context(result, sample_id, ctx)

        # 语义硬规则：未送达不得判定为未响应
        if ctx.get("delivered") is False and label == 1:
            result.error(f"{sample_id}: delivered=false 但 label=1，未送达不能判定为未响应")

    total = len(samples)
    positive_rate = positives / total
    result.note(f"样本数 {total}，正例 {positives}，负例 {total - positives}，正例率 {positive_rate:.2f}")
    result.note(f"标签来源分布：{sources}")

    if not 0.2 <= positive_rate <= 0.8:
        result.error(f"正例率 {positive_rate:.2f} 超出 0.2~0.8，样本不均衡")
    missing = [key for key, count in sources.items() if count == 0]
    if missing:
        result.error(f"标签来源未覆盖四级，缺少：{missing}")

    return result


def main() -> int:
    parser = argparse.ArgumentParser(description="提醒响应规则基线数据集校验")
    parser.add_argument("--file", default=str(default_file()), help="数据集路径")
    args = parser.parse_args()

    result = validate(Path(args.file))
    for note in result.notes:
        print(f"[NOTE] {note}")
    for error in result.errors:
        print(f"[ERROR] {error}")
    if result.errors:
        print(f"[RESULT] FAIL（{len(result.errors)} 项）")
        return 1
    print("[RESULT] PASS")
    return 0


if __name__ == "__main__":
    sys.exit(main())
