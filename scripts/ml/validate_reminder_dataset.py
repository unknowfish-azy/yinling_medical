#!/usr/bin/env python3
"""提醒响应特征数据集 resp-v1 校验。

只使用 Python 标准库。校验内容：
  1. 数据集版本固定（datasetId/version 均为 resp-v1）；
  2. 标签定义完整，未确认/疑似漏服/严重漏服三类语义与主标签分离；
  3. 标签来源四级齐全且每条样本来源合法；
  4. 特征字典与样本 context 字段完全一致，字段取值范围合法；
  5. 切分方案：按老人分组切分（同一老人不跨集）、三集非空、与 splitScheme 一致；
     时间切分维度（early/late）与 cutoff 一致；
  6. 输出标签分布、标签来源分布、缺失率与切分统计。

退出码：0 通过，1 校验失败。

用法：
  python scripts/ml/validate_reminder_dataset.py
  python scripts/ml/validate_reminder_dataset.py --dataset src/main/resources/evaluation/reminder-dataset-v1.json
"""

from __future__ import annotations

import argparse
import json
import sys
from datetime import datetime
from pathlib import Path

DATASET_ID = "resp-v1"
SOURCES = {"system", "user", "family", "professional"}
SPLITS = {"train", "calibration", "test"}
TIME_WINDOWS = {"early", "late"}
SEPARATED = {"pending", "suspectedMissed", "severeMissed"}
FEATURES = {
    "planHour": ("int", 0, 23),
    "dayOfWeek": ("int", 1, 7),
    "holiday": ("bool", None, None),
    "channel": ("str", None, None),
    "delivered": ("bool", None, None),
    "responseDelayMean": ("num", 0, None),
    "responseDelayMedian": ("num", 0, None),
    "responseDelayStd": ("num", 0, None),
    "recentResponseRate": ("num", 0, 1),
    "historyWindowDays": ("int", 0, None),
    "consecutiveMissed": ("int", 0, None),
    "deviceOnlineRate": ("num", 0, 1),
    "lastOfflineMinutes": ("int", 0, None),
    "deviceOffline": ("bool", None, None),
    "deviceDataAvailable": ("bool", None, None),
    "preferredChannel": ("str", None, None),
    "channelMatched": ("bool", None, None),
    "interactionDelta": ("num", -1, 1),
}


class Result:
    def __init__(self) -> None:
        self.errors: list[str] = []
        self.notes: list[str] = []

    def error(self, message: str) -> None:
        self.errors.append(message)

    def note(self, message: str) -> None:
        self.notes.append(message)


def check_type(value, kind: str) -> bool:
    if kind == "int":
        return isinstance(value, int) and not isinstance(value, bool)
    if kind == "num":
        return isinstance(value, (int, float)) and not isinstance(value, bool)
    if kind == "bool":
        return isinstance(value, bool)
    if kind == "str":
        return isinstance(value, str) and bool(value.strip())
    return True


def validate_context(context: dict, sample_id: str, result: Result) -> None:
    if not isinstance(context, dict):
        result.error(f"{sample_id} context 必须是对象")
        return
    missing = set(FEATURES) - set(context)
    extra = set(context) - set(FEATURES)
    if missing:
        result.error(f"{sample_id} context 缺少特征：{sorted(missing)}")
    if extra:
        result.error(f"{sample_id} context 含未登记特征：{sorted(extra)}")
    for name, (kind, low, high) in FEATURES.items():
        if name not in context:
            continue
        value = context[name]
        if not check_type(value, kind):
            result.error(f"{sample_id}.{name} 类型应为 {kind}，实际 {type(value).__name__}")
            continue
        if low is not None and value < low:
            result.error(f"{sample_id}.{name}={value} 小于下限 {low}")
        if high is not None and value > high:
            result.error(f"{sample_id}.{name}={value} 大于上限 {high}")


def main() -> int:
    parser = argparse.ArgumentParser(description="提醒响应数据集 resp-v1 校验")
    parser.add_argument(
        "--dataset",
        default="src/main/resources/evaluation/reminder-dataset-v1.json",
        help="数据集快照路径",
    )
    args = parser.parse_args()

    path = Path(args.dataset)
    if not path.exists():
        print(f"[FAIL] 数据集不存在：{path}")
        return 1
    data = json.loads(path.read_text(encoding="utf-8"))
    result = Result()

    # 1. 版本固定
    if data.get("datasetId") != DATASET_ID or data.get("version") != DATASET_ID:
        result.error(f"数据集版本未固定为 {DATASET_ID}：{data.get('datasetId')}/{data.get('version')}")
    result.note(f"数据集版本：{data.get('version')}，冻结日期 {data.get('frozenAt')}")

    # 2. 标签定义
    label_def = data.get("labelDefinition", {})
    separated = label_def.get("separatedFields", {})
    if set(separated) != SEPARATED:
        result.error(f"标签分离字段应为 {sorted(SEPARATED)}，实际 {sorted(separated)}")
    if not str(label_def.get("target", "")).strip():
        result.error("缺少标签目标定义")
    if label_def.get("positive", {}).get("value") != 1 or label_def.get("negative", {}).get("value") != 0:
        result.error("正/负例取值必须为 1/0")
    result.note("标签语义：正例=未响应提醒，负例=已响应；未确认/疑似漏服/严重漏服单独分离")

    # 3. 标签来源分级
    sources = {item.get("key"): item for item in data.get("labelSources", [])}
    if set(sources) != SOURCES:
        result.error(f"标签来源应为 {sorted(SOURCES)}，实际 {sorted(sources)}")
    for key, item in sources.items():
        if not str(item.get("meaning", "")).strip():
            result.error(f"标签来源 {key} 缺少含义说明")
        if not isinstance(item.get("qualityLevel"), int):
            result.error(f"标签来源 {key} 缺少质量等级")
    result.note(f"标签来源四级：{sorted(sources)}")

    # 4/5/6. 样本
    samples = data.get("samples", [])
    if not samples:
        result.error("样本集为空")
    ids = set()
    elder_split: dict[int, str] = {}
    split_counts = {key: 0 for key in SPLITS}
    label_counts = {0: 0, 1: 0}
    source_counts = {key: 0 for key in SOURCES}
    window_counts = {key: 0 for key in TIME_WINDOWS}
    unavailable_device = 0
    insufficient_history = 0
    cutoff = data.get("splitScheme", {}).get("timeSplit", {}).get("cutoff")
    cutoff_dt = datetime.fromisoformat(cutoff) if cutoff else None

    for item in samples:
        sid = item.get("id")
        if not sid:
            result.error("存在缺少 id 的样本")
            continue
        if sid in ids:
            result.error(f"样本 id 重复：{sid}")
        ids.add(sid)
        if item.get("label") not in (0, 1):
            result.error(f"{sid} label 非法：{item.get('label')}")
        else:
            label_counts[item["label"]] += 1
        if item.get("labelSource") not in SOURCES:
            result.error(f"{sid} labelSource 非法：{item.get('labelSource')}")
        else:
            source_counts[item["labelSource"]] += 1
        split = item.get("split")
        if split not in SPLITS:
            result.error(f"{sid} split 非法：{split}")
        else:
            split_counts[split] += 1
            elder = item.get("elderId")
            if elder in elder_split and elder_split[elder] != split:
                result.error(f"老人 {elder} 跨切分：{elder_split[elder]} 与 {split}")
            elder_split[elder] = split
        window = item.get("timeWindow")
        if window not in TIME_WINDOWS:
            result.error(f"{sid} timeWindow 非法：{window}")
        else:
            window_counts[window] += 1
        if cutoff_dt is not None:
            try:
                dt = datetime.fromisoformat(item.get("time"))
            except (TypeError, ValueError):
                result.error(f"{sid} time 无法解析：{item.get('time')}")
                continue
            expected = "late" if dt >= cutoff_dt else "early"
            if window != expected:
                result.error(f"{sid} timeWindow={window} 与 cutoff 计算结果 {expected} 不一致")
        context = item.get("context")
        validate_context(context, sid, result)
        if isinstance(context, dict):
            if context.get("deviceDataAvailable") is False:
                unavailable_device += 1
            if context.get("historyWindowDays", 0) < 7:
                insufficient_history += 1

    for key, count in split_counts.items():
        if count == 0:
            result.error(f"切分 {key} 为空")
    scheme_splits = data.get("splitScheme", {}).get("splits", {})
    for key in SPLITS:
        declared = scheme_splits.get(key, {}).get("elders", [])
        actual = sorted(e for e, s in elder_split.items() if s == key)
        if sorted(declared) != actual:
            result.error(f"{key} 老人清单与方案不一致：方案 {sorted(declared)} 实际 {actual}")

    result.note(f"样本 {len(samples)} 条，老人 {len(elder_split)} 位，切分 {split_counts}")
    result.note(f"标签分布 正例={label_counts[1]} 负例={label_counts[0]}")
    result.note(f"标签来源分布 {source_counts}")
    result.note(f"时间窗分布 {window_counts}（cutoff={cutoff}）")
    result.note(
        f"数据质量：设备数据不可用 {unavailable_device} 条，"
        f"历史窗口不足7天 {insufficient_history} 条"
    )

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
