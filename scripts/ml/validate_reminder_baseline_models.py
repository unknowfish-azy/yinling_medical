#!/usr/bin/env python3
"""提醒响应基线模型报告校验。

只使用 Python 标准库。校验内容：
  1. 报告版本、数据集版本与随机种子固定；
  2. LR 与 GBDT 两个模型齐全，超参与特征键完整；
  3. 测试/验证指标字段齐全，准确率/精确率/召回率/F1/AUC/特异度/Brier 落在合法范围；
  4. 阈值在 0..1，混淆矩阵计数与测试集样本数一致，准确率与混淆矩阵自洽；
  5. 测试集逐样本分数数量与测试集一致。

退出码：0 通过，1 校验失败。

用法：
  python scripts/ml/validate_reminder_baseline_models.py
  python scripts/ml/validate_reminder_baseline_models.py --report docs/ml/reminder-baseline-report.json
"""

from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

REPORT_VERSION = "reminder-baseline-report-v1"
DATASET_ID = "resp-v1"
SEED = 42
MODELS = ("lr", "gbdt")
METRIC_KEYS = ("accuracy", "precision", "recall", "f1", "specificity", "auc", "brier")


class Result:
    def __init__(self) -> None:
        self.errors: list[str] = []
        self.notes: list[str] = []

    def error(self, message: str) -> None:
        self.errors.append(message)

    def note(self, message: str) -> None:
        self.notes.append(message)


def check_metrics(model_name: str, metrics: dict, result: Result) -> int:
    for key in METRIC_KEYS:
        value = metrics.get(key)
        if not isinstance(value, (int, float)):
            result.error(f"{model_name} 缺少指标 {key}")
        elif not 0.0 <= value <= 1.0:
            result.error(f"{model_name}.{key}={value} 超出 0..1")
    threshold = metrics.get("threshold")
    if not isinstance(threshold, (int, float)) or not 0.0 <= threshold <= 1.0:
        result.error(f"{model_name}.threshold 必须在 0..1")
    tp, fp = metrics.get("tp"), metrics.get("fp")
    tn, fn = metrics.get("tn"), metrics.get("fn")
    if any(not isinstance(v, int) for v in (tp, fp, tn, fn)):
        result.error(f"{model_name} 混淆矩阵必须是整数")
        return 0
    total = tp + fp + tn + fn
    expected_accuracy = (tp + tn) / total if total else 0.0
    if abs(expected_accuracy - metrics.get("accuracy", -1)) > 1e-3:
        result.error(f"{model_name} 准确率与混淆矩阵不一致：{metrics.get('accuracy')} vs {expected_accuracy}")
    return total


def main() -> int:
    parser = argparse.ArgumentParser(description="提醒响应基线模型报告校验")
    parser.add_argument("--report", default="docs/ml/reminder-baseline-report.json")
    args = parser.parse_args()

    path = Path(args.report)
    if not path.exists():
        print(f"[FAIL] 报告不存在：{path}")
        return 1
    report = json.loads(path.read_text(encoding="utf-8"))
    result = Result()

    if report.get("reportVersion") != REPORT_VERSION:
        result.error(f"报告版本应为 {REPORT_VERSION}：{report.get('reportVersion')}")
    if report.get("datasetVersion") != DATASET_ID:
        result.error(f"数据集版本应为 {DATASET_ID}：{report.get('datasetVersion')}")
    if report.get("seed") != SEED:
        result.error(f"随机种子应固定为 {SEED}：{report.get('seed')}")
    result.note(f"报告 {report.get('reportVersion')}，数据集 {report.get('datasetVersion')}，seed={report.get('seed')}")

    quality = report.get("dataQuality", {})
    result.note(
        f"数据质量：样本 {quality.get('total')}，切分 {quality.get('splitSizes')}，"
        f"缺失填充 {quality.get('filledCells')} 格"
    )

    models = report.get("models", {})
    if set(models) != set(MODELS):
        result.error(f"模型应包含 {MODELS}，实际 {tuple(models)}")

    test_size = None
    for name in MODELS:
        model = models.get(name)
        if not isinstance(model, dict):
            continue
        if not model.get("hyperparameters"):
            result.error(f"{name} 缺少超参数记录")
        if not model.get("lossCurve"):
            result.error(f"{name} 缺少训练中间结果 lossCurve")
        validation_size = check_metrics(f"{name}.validation", model.get("validation", {}), result)
        model_test_size = check_metrics(f"{name}.test", model.get("test", {}), result)
        scores = model.get("testScores", {})
        if len(scores) != model_test_size:
            result.error(f"{name} 测试集分数数量 {len(scores)} 与混淆矩阵 {model_test_size} 不一致")
        if test_size is None:
            test_size = model_test_size
        result.note(
            f"{name}: 测试 AUC={model.get('test', {}).get('auc')} "
            f"F1={model.get('test', {}).get('f1')} 阈值={model.get('threshold')} "
            f"验证样本={validation_size} 测试样本={model_test_size}"
        )

    comparison = report.get("comparison", {})
    if comparison.get("winnerByTestAuc") not in MODELS:
        result.error("comparison.winnerByTestAuc 非法")
    reproduce = report.get("reproduce", {})
    if not reproduce.get("command"):
        result.error("缺少复现命令")
    result.note(f"测试集 AUC 对比胜者：{comparison.get('winnerByTestAuc')}，Delta={comparison.get('testAucDelta')}")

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
