#!/usr/bin/env python3
"""提醒响应基线模型（LR / XGBoost 风格 GBDT）离线训练与评估。

只使用 Python 标准库，固定随机种子，结果可复现。

流程：
  1. 数据接入：从 resp-v1 数据集快照拉取样本（--source 可指向生产导出文件，须同 schema）；
  2. 格式校验：标签、来源、特征范围、切分一致性；
  3. 缺失值处理：设备不可用 / 历史不足的行为特征置缺失，仅用训练集统计量填充，避免泄漏；
  4. 特征对齐：按固定 KEYS 顺序向量化，类别渠道 one-hot；
  5. 训练：逻辑回归（标准化 + L2 梯度下降）与 GBDT（深度 2 回归树提升）；
  6. 校准：在校准集上拟合 Platt 参数；
  7. 评估：验证集调阈值、测试集独立预测，输出准确率/精确率/召回率/F1/AUC/特异度/Brier；
  8. 报告：写 reminder-baseline-report.json，含关键参数与中间结果。

用法：
  python scripts/ml/reminder_baseline.py
  python scripts/ml/reminder_baseline.py --source <生产导出.json> --out <报告路径>
退出码：0 成功，1 数据校验失败。
"""

from __future__ import annotations

import argparse
import json
import math
import random
import sys
from datetime import datetime
from pathlib import Path

DATASET_ID = "resp-v1"
SEED = 42
SOURCES = {"system", "user", "family", "professional"}
SPLITS = ("train", "calibration", "test")

# 入模特征顺序（19 维）：数值/布尔 16 维 + 渠道 one-hot 3 维。
# preferredChannel 不单独入模，其信息已由 channelMatched 表达。
KEYS = [
    "planHour", "dayOfWeek", "holiday", "delivered",
    "responseDelayMean", "responseDelayMedian", "responseDelayStd", "recentResponseRate",
    "historyWindowDays", "consecutiveMissed",
    "deviceOnlineRate", "lastOfflineMinutes", "deviceOffline", "deviceDataAvailable",
    "channelMatched", "interactionDelta",
    "channel_app", "channel_sms", "channel_call",
]
BEHAVIOR_KEYS = {"responseDelayMean", "responseDelayMedian", "responseDelayStd", "recentResponseRate"}
DEVICE_KEYS = {"deviceOnlineRate", "lastOfflineMinutes", "deviceOffline"}
MIN_HISTORY_DAYS = 7


class DataError(Exception):
    pass


# ---------------------------------------------------------------- 数据接入

def load_dataset(path: Path) -> dict:
    if not path.exists():
        raise DataError(f"数据集不存在：{path}")
    data = json.loads(path.read_text(encoding="utf-8"))
    if data.get("datasetId") != DATASET_ID or data.get("version") != DATASET_ID:
        raise DataError(f"数据集版本不是 {DATASET_ID}：{data.get('datasetId')}/{data.get('version')}")
    if not data.get("samples"):
        raise DataError("数据集样本为空")
    return data


def validate_sample(item: dict) -> None:
    sid = item.get("id")
    if item.get("label") not in (0, 1):
        raise DataError(f"{sid} 标签非法：{item.get('label')}")
    if item.get("labelSource") not in SOURCES:
        raise DataError(f"{sid} 标签来源非法：{item.get('labelSource')}")
    if item.get("split") not in SPLITS:
        raise DataError(f"{sid} 切分非法：{item.get('split')}")
    context = item.get("context")
    if not isinstance(context, dict):
        raise DataError(f"{sid} 缺少 context")
    if not (0 <= context.get("planHour", -1) <= 23):
        raise DataError(f"{sid} planHour 越界")
    if not (1 <= context.get("dayOfWeek", 0) <= 7):
        raise DataError(f"{sid} dayOfWeek 越界")
    for key in ("recentResponseRate", "deviceOnlineRate"):
        value = context.get(key)
        if not isinstance(value, (int, float)) or not 0 <= value <= 1:
            raise DataError(f"{sid} {key} 必须在 0..1")
    delta = context.get("interactionDelta")
    if not isinstance(delta, (int, float)) or not -1 <= delta <= 1:
        raise DataError(f"{sid} interactionDelta 必须在 -1..1")


def vectorize(item: dict) -> list:
    """把 context 对齐为固定顺序的特征向量；缺失语义字段置 NaN，后续用训练集统计填充。"""
    context = item["context"]
    values = {
        "planHour": float(context["planHour"]),
        "dayOfWeek": float(context["dayOfWeek"]),
        "holiday": 1.0 if context["holiday"] else 0.0,
        "delivered": 1.0 if context["delivered"] else 0.0,
        "responseDelayMean": float(context["responseDelayMean"]),
        "responseDelayMedian": float(context["responseDelayMedian"]),
        "responseDelayStd": float(context["responseDelayStd"]),
        "recentResponseRate": float(context["recentResponseRate"]),
        "historyWindowDays": float(context["historyWindowDays"]),
        "consecutiveMissed": float(context["consecutiveMissed"]),
        "deviceOnlineRate": float(context["deviceOnlineRate"]),
        "lastOfflineMinutes": float(context["lastOfflineMinutes"]),
        "deviceOffline": 1.0 if context["deviceOffline"] else 0.0,
        "deviceDataAvailable": 1.0 if context["deviceDataAvailable"] else 0.0,
        "channelMatched": 1.0 if context["channelMatched"] else 0.0,
        "interactionDelta": float(context["interactionDelta"]),
        "channel_app": 1.0 if context.get("channel") == "app" else 0.0,
        "channel_sms": 1.0 if context.get("channel") == "sms" else 0.0,
        "channel_call": 1.0 if context.get("channel") == "call" else 0.0,
    }
    missing = []
    if not context["deviceDataAvailable"]:
        for key in DEVICE_KEYS:
            values[key] = math.nan
        missing.extend(sorted(DEVICE_KEYS))
    if context["historyWindowDays"] < MIN_HISTORY_DAYS:
        for key in BEHAVIOR_KEYS:
            values[key] = math.nan
        missing.extend(sorted(BEHAVIOR_KEYS))
    return [values[key] for key in KEYS], missing


def split_samples(data: dict) -> dict:
    groups = {key: [] for key in SPLITS}
    quality = {
        "total": 0, "dropped": 0, "deviceMissing": 0, "historyInsufficient": 0,
        "sourceCounts": {key: 0 for key in sorted(SOURCES)},
        "labelCounts": {0: 0, 1: 0},
    }
    elder_split = {}
    for item in data["samples"]:
        try:
            validate_sample(item)
        except DataError:
            quality["dropped"] += 1
            continue
        elder = item["elderId"]
        split = item["split"]
        if elder in elder_split and elder_split[elder] != split:
            raise DataError(f"老人 {elder} 跨切分：{elder_split[elder]} 与 {split}")
        elder_split[elder] = split
        vector, missing = vectorize(item)
        if any(key in DEVICE_KEYS for key in missing):
            quality["deviceMissing"] += 1
        if any(key in BEHAVIOR_KEYS for key in missing):
            quality["historyInsufficient"] += 1
        groups[split].append({
            "id": item["id"], "elderId": elder, "label": item["label"],
            "labelSource": item["labelSource"], "vector": vector,
        })
        quality["total"] += 1
        quality["sourceCounts"][item["labelSource"]] += 1
        quality["labelCounts"][item["label"]] += 1
    for key in SPLITS:
        if not groups[key]:
            raise DataError(f"切分 {key} 为空")
    return {"groups": groups, "quality": quality, "elderSplit": elder_split}


def fill_missing(groups: dict) -> dict:
    """仅用训练集统计量填充缺失，避免测试集信息泄漏。"""
    train = groups["train"]
    stats = {}
    for index, key in enumerate(KEYS):
        values = [row["vector"][index] for row in train if not math.isnan(row["vector"][index])]
        stats[key] = sum(values) / len(values) if values else 0.0
    filled = 0
    for rows in groups.values():
        for row in rows:
            for index, key in enumerate(KEYS):
                if math.isnan(row["vector"][index]):
                    row["vector"][index] = stats[key]
                    filled += 1
    return {"means": stats, "filledCells": filled}


# ---------------------------------------------------------------- 指标

def sigmoid(z: float) -> float:
    if z >= 0:
        return 1 / (1 + math.exp(-z))
    exp = math.exp(z)
    return exp / (1 + exp)


def auc(labels: list, scores: list) -> float:
    pairs = sorted(zip(scores, labels))
    rank_sum = 0.0
    rank = 1
    i = 0
    n_pos = sum(labels)
    n_neg = len(labels) - n_pos
    if n_pos == 0 or n_neg == 0:
        return float("nan")
    while i < len(pairs):
        j = i
        while j + 1 < len(pairs) and pairs[j + 1][0] == pairs[i][0]:
            j += 1
        avg_rank = (rank + rank + (j - i)) / 2
        for k in range(i, j + 1):
            if pairs[k][1] == 1:
                rank_sum += avg_rank
        rank += j - i + 1
        i = j + 1
    return (rank_sum - n_pos * (n_pos + 1) / 2) / (n_pos * n_neg)


def metrics(labels: list, scores: list, threshold: float) -> dict:
    tp = fp = tn = fn = 0
    for label, score in zip(labels, scores):
        if score >= threshold:
            if label == 1:
                tp += 1
            else:
                fp += 1
        else:
            if label == 1:
                fn += 1
            else:
                tn += 1
    total = tp + fp + tn + fn
    accuracy = (tp + tn) / total if total else 0.0
    precision = tp / (tp + fp) if tp + fp else 0.0
    recall = tp / (tp + fn) if tp + fn else 0.0
    f1 = 2 * precision * recall / (precision + recall) if precision + recall else 0.0
    specificity = tn / (tn + fp) if tn + fp else 0.0
    brier = sum((score - label) ** 2 for label, score in zip(labels, scores)) / total if total else 0.0
    return {
        "threshold": round(threshold, 4), "accuracy": round(accuracy, 4),
        "precision": round(precision, 4), "recall": round(recall, 4),
        "f1": round(f1, 4), "specificity": round(specificity, 4),
        "auc": round(auc(labels, scores), 4), "brier": round(brier, 4),
        "tp": tp, "fp": fp, "tn": tn, "fn": fn,
    }


def best_threshold(labels: list, scores: list) -> tuple:
    best_f1, best_t = -1.0, 0.5
    for index in range(1, 100):
        threshold = index / 100
        value = metrics(labels, scores, threshold)["f1"]
        if value > best_f1:
            best_f1, best_t = value, threshold
    return best_t, best_f1


# ---------------------------------------------------------------- 逻辑回归

def standardize(rows: list, means: list = None, stds: list = None) -> tuple:
    size = len(rows[0]["vector"])
    if means is None or stds is None:
        means = [0.0] * size
        stds = [0.0] * size
        for index in range(size):
            values = [row["vector"][index] for row in rows]
            mean = sum(values) / len(values)
            var = sum((value - mean) ** 2 for value in values) / len(values)
            means[index] = mean
            stds[index] = math.sqrt(var) if var > 1e-12 else 1.0
    for row in rows:
        row["vector"] = [(value - means[i]) / stds[i] for i, value in enumerate(row["vector"])]
    return means, stds


def train_lr(rows: list, epochs: int, learning_rate: float, l2: float) -> dict:
    size = len(rows[0]["vector"])
    weights = [0.0] * size
    bias = 0.0
    loss_curve = []
    for epoch in range(1, epochs + 1):
        grad_w = [0.0] * size
        grad_b = 0.0
        loss = 0.0
        for row in rows:
            z = bias + sum(w * x for w, x in zip(weights, row["vector"]))
            p = sigmoid(z)
            error = p - row["label"]
            loss += -(row["label"] * math.log(max(p, 1e-12)) + (1 - row["label"]) * math.log(max(1 - p, 1e-12)))
            for i in range(size):
                grad_w[i] += error * row["vector"][i]
            grad_b += error
        count = len(rows)
        for i in range(size):
            weights[i] -= learning_rate * (grad_w[i] / count + l2 * weights[i])
        bias -= learning_rate * grad_b / count
        if epoch % 25 == 0 or epoch == 1:
            loss_curve.append({"epoch": epoch, "loss": round(loss / count, 6)})
    return {"weights": weights, "bias": bias, "lossCurve": loss_curve}


def platt_calibrate(rows: list, score_fn) -> dict:
    """在校准集上拟合 p = sigmoid(a * raw + b)。"""
    a, b = 1.0, 0.0
    lr = 0.2
    for _ in range(200):
        ga = gb = 0.0
        for row in rows:
            raw = score_fn(row)
            p = sigmoid(a * raw + b)
            error = p - row["label"]
            ga += error * raw
            gb += error
        count = len(rows)
        a -= lr * ga / count
        b -= lr * gb / count
    return {"a": round(a, 6), "b": round(b, 6)}


def evaluate_model(train_rows, calibration_rows, test_rows, score_fn, calibrator=True) -> dict:
    cal_scores = [score_fn(row) for row in calibration_rows]
    cal_labels = [row["label"] for row in calibration_rows]
    threshold, _ = best_threshold(cal_labels, cal_scores)
    params = platt_calibrate(calibration_rows, score_fn) if calibrator else {"a": 1.0, "b": 0.0}

    def final(row):
        return sigmoid(params["a"] * score_fn(row) + params["b"])

    test_scores = [final(row) for row in test_rows]
    test_labels = [row["label"] for row in test_rows]
    val_metrics = metrics(cal_labels, [final(row) for row in calibration_rows], threshold)
    test_metrics = metrics(test_labels, test_scores, threshold)
    return {
        "threshold": threshold,
        "calibration": params,
        "validation": val_metrics,
        "test": test_metrics,
        "testScores": {row["id"]: round(score, 4) for row, score in zip(test_rows, test_scores)},
    }


# ---------------------------------------------------------------- GBDT

def build_tree(rows: list, targets: list, depth: int, candidates: int) -> dict:
    size = len(rows[0]["vector"])
    best = None
    base_loss = sum((t - sum(targets) / len(targets)) ** 2 for t in targets)
    for index in range(size):
        values = sorted({row["vector"][index] for row in rows})
        if len(values) < 2:
            continue
        splits = [values[int(k * (len(values) - 1) / (candidates - 1))] for k in range(candidates)]
        for split in splits:
            left = [k for k, row in enumerate(rows) if row["vector"][index] <= split]
            right = [k for k, row in enumerate(rows) if row["vector"][index] > split]
            if not left or not right:
                continue
            left_mean = sum(targets[k] for k in left) / len(left)
            right_mean = sum(targets[k] for k in right) / len(right)
            loss = sum((targets[k] - left_mean) ** 2 for k in left) + sum(
                (targets[k] - right_mean) ** 2 for k in right)
            if best is None or loss < best["loss"]:
                best = {"loss": loss, "feature": index, "threshold": split,
                        "left": left_mean, "right": right_mean}
    if best is None or depth <= 0 or base_loss - best["loss"] < 1e-9:
        mean = sum(targets) / len(targets)
        return {"leaf": mean}
    left_rows = [rows[k] for k in range(len(rows)) if rows[k]["vector"][best["feature"]] <= best["threshold"]]
    right_rows = [rows[k] for k in range(len(rows)) if rows[k]["vector"][best["feature"]] > best["threshold"]]
    left_targets = [targets[k] for k in range(len(targets)) if rows[k]["vector"][best["feature"]] <= best["threshold"]]
    right_targets = [targets[k] for k in range(len(targets)) if rows[k]["vector"][best["feature"]] > best["threshold"]]
    return {
        "feature": best["feature"], "threshold": best["threshold"],
        "left": build_tree(left_rows, left_targets, depth - 1, candidates),
        "right": build_tree(right_rows, right_targets, depth - 1, candidates),
    }


def tree_predict(tree: dict, vector: list) -> float:
    node = tree
    while "leaf" not in node:
        node = node["left"] if vector[node["feature"]] <= node["threshold"] else node["right"]
    return node["leaf"]


def train_gbdt(rows: list, rounds: int, learning_rate: float, depth: int, candidates: int) -> dict:
    positive_rate = sum(row["label"] for row in rows) / len(rows)
    bias = math.log(positive_rate / (1 - positive_rate)) if 0 < positive_rate < 1 else 0.0
    trees = []
    loss_curve = []
    for round_index in range(1, rounds + 1):
        predictions = [sigmoid(bias + learning_rate * sum(tree_predict(t, row["vector"]) for t in trees))
                       for row in rows]
        residuals = [row["label"] - p for row, p in zip(rows, predictions)]
        tree = build_tree(rows, residuals, depth, candidates)
        trees.append(tree)
        loss = sum((row["label"] - sigmoid(bias + learning_rate * sum(
            tree_predict(t, row["vector"]) for t in trees))) ** 2 for row in rows) / len(rows)
        if round_index % 10 == 0 or round_index == 1:
            loss_curve.append({"round": round_index, "loss": round(loss, 6)})
    return {"bias": bias, "trees": trees, "lossCurve": loss_curve, "learningRate": learning_rate}


# ---------------------------------------------------------------- 主流程

def run(source: Path, out: Path, generated_at: str) -> int:
    data = load_dataset(source)
    splits = split_samples(data)
    groups = splits["groups"]
    fill = fill_missing(groups)
    quality = splits["quality"]
    quality["filledCells"] = fill["filledCells"]
    quality["splitSizes"] = {key: len(groups[key]) for key in SPLITS}

    # LR 使用标准化特征；GBDT 使用原始尺度特征，这里复用同一向量（树对尺度不敏感）。
    train_rows = groups["train"]
    calibration_rows = groups["calibration"]
    test_rows = groups["test"]
    means, stds = standardize(train_rows)
    standardize(calibration_rows, means, stds)
    standardize(test_rows, means, stds)
    lr = train_lr(train_rows, epochs=300, learning_rate=0.1, l2=0.01)

    def lr_raw(row):
        return lr["bias"] + sum(w * x for w, x in zip(lr["weights"], row["vector"]))

    lr_result = evaluate_model(train_rows, calibration_rows, test_rows, lr_raw)
    importance = sorted(
        ({"key": key, "weight": round(w, 6), "importance": round(abs(w), 6)} for key, w in zip(KEYS, lr["weights"])),
        key=lambda item: item["importance"], reverse=True,
    )
    for index, item in enumerate(importance):
        item["rank"] = index + 1
    lr_report = {
        "algorithm": "logistic_regression",
        "hyperparameters": {"epochs": 300, "learningRate": 0.1, "l2": 0.01, "seed": SEED},
        "featureMeans": {key: round(value, 6) for key, value in zip(KEYS, means)},
        "featureStds": {key: round(value, 6) for key, value in zip(KEYS, stds)},
        "bias": round(lr["bias"], 6),
        "weights": {key: round(value, 6) for key, value in zip(KEYS, lr["weights"])},
        "lossCurve": lr["lossCurve"],
        "topFeatures": importance[:5],
        "threshold": lr_result["threshold"],
        "calibration": lr_result["calibration"],
        "validation": lr_result["validation"],
        "test": lr_result["test"],
        "testScores": lr_result["testScores"],
    }

    gbdt = train_gbdt(groups["train"], rounds=60, learning_rate=0.1, depth=2, candidates=12)

    def gbdt_raw(row):
        return gbdt["bias"] + gbdt["learningRate"] * sum(
            tree_predict(tree, row["vector"]) for tree in gbdt["trees"])

    gbdt_result = evaluate_model(groups["train"], calibration_rows, test_rows, gbdt_raw)
    gbdt_report = {
        "algorithm": "gbdt_depth2",
        "hyperparameters": {"rounds": 60, "learningRate": 0.1, "depth": 2,
                            "candidateSplits": 12, "seed": SEED},
        "bias": round(gbdt["bias"], 6),
        "trees": len(gbdt["trees"]),
        "lossCurve": gbdt["lossCurve"],
        "threshold": gbdt_result["threshold"],
        "calibration": gbdt_result["calibration"],
        "validation": gbdt_result["validation"],
        "test": gbdt_result["test"],
        "testScores": gbdt_result["testScores"],
    }

    comparison = {
        "winnerByTestAuc": "lr" if lr_report["test"]["auc"] >= gbdt_report["test"]["auc"] else "gbdt",
        "testAucDelta": round(lr_report["test"]["auc"] - gbdt_report["test"]["auc"], 4),
        "testF1Delta": round(lr_report["test"]["f1"] - gbdt_report["test"]["f1"], 4),
        "note": "测试集样本量小，指标仅用于流程验证，不代表生产泛化能力。",
    }

    report = {
        "reportVersion": "reminder-baseline-report-v1",
        "datasetVersion": DATASET_ID,
        "generatedAt": generated_at,
        "seed": SEED,
        "dataSource": str(source),
        "dataQuality": quality,
        "featureKeys": KEYS,
        "missingHandling": {"strategy": "训练集均值填充", "trainMeans": fill["means"]},
        "models": {"lr": lr_report, "gbdt": gbdt_report},
        "comparison": comparison,
        "reproduce": {
            "command": "python scripts/ml/reminder_baseline.py",
            "dataset": str(source),
            "seed": SEED,
        },
    }
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")

    print(f"[INFO] 数据集 {DATASET_ID}，样本 {quality['total']}，切分 {quality['splitSizes']}")
    print(f"[INFO] 缺失填充 {quality['filledCells']} 个单元格（训练集均值）")
    print(f"[INFO] 报告已写入 {out}")
    print()
    print("| 模型 | 准确率 | 精确率 | 召回率 | F1 | AUC | 特异度 | Brier |")
    print("|---|---|---|---|---|---|---|---|")
    for name, model in (("LR", lr_report), ("GBDT", gbdt_report)):
        m = model["test"]
        print(f"| {name} | {m['accuracy']:.4f} | {m['precision']:.4f} | {m['recall']:.4f} "
              f"| {m['f1']:.4f} | {m['auc']:.4f} | {m['specificity']:.4f} | {m['brier']:.4f} |")
    print()
    print(f"[RESULT] PASS，测试集 AUC 对比：LR {lr_report['test']['auc']:.4f} / GBDT {gbdt_report['test']['auc']:.4f}")
    return 0


def main() -> int:
    parser = argparse.ArgumentParser(description="提醒响应基线模型训练与评估")
    parser.add_argument("--source", default="src/main/resources/evaluation/reminder-dataset-v1.json")
    parser.add_argument("--out", default="docs/ml/reminder-baseline-report.json")
    parser.add_argument("--generated-at", default="2026-12-08")
    args = parser.parse_args()
    try:
        return run(Path(args.source), Path(args.out), args.generated_at)
    except DataError as exc:
        print(f"[FAIL] {exc}")
        return 1


if __name__ == "__main__":
    sys.exit(main())
