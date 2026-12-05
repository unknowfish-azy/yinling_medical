#!/usr/bin/env python3
"""临床知识双人复核台账门禁。

用法：
    python tools/knowledge/check_review_ledger.py --stage precheck   # 格式与工程预检
    python tools/knowledge/check_review_ledger.py --stage release    # 双人复核与发布准入
    python tools/knowledge/check_review_ledger.py --stats            # 仅看统计

退出码：0=通过，1=不通过。发布流水线应以此作为阻断条件。
仅使用标准库。
"""
from __future__ import annotations

import argparse
import csv
import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
LEDGER = ROOT / "docs" / "clinical-review-ledger-2026-12-05.csv"
MANIFEST = ROOT / "docs" / "knowledge-import-manifest-2026-12-05.json"

EXPECTED_ROWS = 30
PASS_SCORE = 85.0
DECISIONS = {"approve", "revise", "reject"}
FINAL_DECISIONS = {"approved", "revised_approved", "rejected"}
RELEASE_DECISIONS = {"approved", "revised_approved"}
SHA256 = re.compile(r"^[0-9a-f]{64}$")
DATE = re.compile(r"^\d{4}-\d{2}-\d{2}$")


def load_manifest() -> list[dict]:
    with MANIFEST.open("r", encoding="utf-8") as f:
        return json.load(f)["entries"]


def load_ledger() -> list[dict]:
    with LEDGER.open("r", encoding="utf-8-sig", newline="") as f:
        return list(csv.DictReader(f))


def parse_score(value) -> float | None:
    try:
        score = float(str(value).strip())
    except (TypeError, ValueError):
        return None
    return score if 0 <= score <= 100 else None


def parse_int(value) -> int | None:
    try:
        return int(str(value).strip())
    except (TypeError, ValueError):
        return None


def check_precheck(rows: list[dict], manifest: list[dict]) -> list[str]:
    errors: list[str] = []

    if len(rows) != EXPECTED_ROWS:
        errors.append("台账行数应为 %d，实际 %d" % (EXPECTED_ROWS, len(rows)))
    if len(manifest) != EXPECTED_ROWS:
        errors.append("导入清单应为 %d 条，实际 %d" % (EXPECTED_ROWS, len(manifest)))

    manifest_by_title = {entry["title"]: entry for entry in manifest}
    seen_ids: set[str] = set()
    seen_titles: set[str] = set()
    seen_hashes: set[str] = set()

    for index, row in enumerate(rows, start=1):
        expected_id = "K%02d" % index
        row_id = (row.get("id") or "").strip()
        title = (row.get("title") or "").strip()
        sha = (row.get("content_sha256") or "").strip()

        if row_id != expected_id:
            errors.append("第 %d 行编号应为 %s，实际 %s" % (index, expected_id, row_id or "<空>"))
        if row_id in seen_ids:
            errors.append("%s 编号重复" % row_id)
        seen_ids.add(row_id)

        if not title:
            errors.append("%s 标题为空" % expected_id)
        elif title in seen_titles:
            errors.append("%s 标题重复：%s" % (expected_id, title))
        seen_titles.add(title)

        entry = manifest_by_title.get(title)
        if entry is None:
            errors.append("%s 标题不在导入清单中：%s" % (expected_id, title))
        else:
            if (row.get("category") or "").strip() != entry["category"]:
                errors.append("%s 分类与清单不一致" % expected_id)
            if (row.get("issuer") or "").strip() != entry["issuer"]:
                errors.append("%s 发布机构与清单不一致" % expected_id)
            if sha != entry["contentSha256"]:
                errors.append("%s 正文哈希与清单不一致" % expected_id)

        if not SHA256.match(sha):
            errors.append("%s content_sha256 不是合法 SHA-256" % expected_id)
        if sha in seen_hashes:
            errors.append("%s 正文哈希重复" % expected_id)
        seen_hashes.add(sha)

        if (row.get("engineering_precheck") or "").strip() != "passed":
            errors.append("%s 工程预检未通过" % expected_id)

    return errors


def check_release(rows: list[dict], manifest: list[dict]) -> list[str]:
    errors = check_precheck(rows, manifest)

    for row in rows:
        row_id = (row.get("id") or "").strip() or "<未知>"
        a_name = (row.get("reviewer_a_name") or "").strip()
        b_name = (row.get("reviewer_b_name") or "").strip()
        a_decision = (row.get("reviewer_a_decision") or "").strip()
        b_decision = (row.get("reviewer_b_decision") or "").strip()

        if not a_name or not b_name:
            errors.append("%s 缺少双人复核签字" % row_id)
        elif a_name == b_name:
            errors.append("%s 复核员 A/B 不能为同一人" % row_id)

        for role, name, license_no, date, decision, score in (
            ("A", a_name, row.get("reviewer_a_license"), row.get("reviewer_a_date"),
             a_decision, row.get("reviewer_a_score")),
            ("B", b_name, row.get("reviewer_b_license"), row.get("reviewer_b_date"),
             b_decision, row.get("reviewer_b_score")),
        ):
            if not (license_no or "").strip():
                errors.append("%s 复核员 %s 缺少执业资质编号" % (row_id, role))
            if not DATE.match((date or "").strip()):
                errors.append("%s 复核员 %s 日期缺失或格式错误" % (row_id, role))
            if decision not in DECISIONS:
                errors.append("%s 复核员 %s 结论缺失或非法：%s" % (row_id, role, decision or "<空>"))
            if parse_score(score) is None:
                errors.append("%s 复核员 %s 质量评分缺失或不在 0-100" % (row_id, role))

        if a_decision in DECISIONS and b_decision in DECISIONS and a_decision != b_decision:
            if (row.get("arbitration_required") or "").strip() != "yes":
                errors.append("%s 存在复核分歧但未标记仲裁" % row_id)

        if (row.get("discrepancy") or "").strip() in {"minor", "major"}:
            if (row.get("arbitration_required") or "").strip() != "yes":
                errors.append("%s 有分歧但 arbitration_required 不是 yes" % row_id)

        if (row.get("arbitration_required") or "").strip() == "yes":
            if not (row.get("arbitrator_name") or "").strip():
                errors.append("%s 标记仲裁但缺少仲裁人" % row_id)
            if not DATE.match((row.get("arbitration_date") or "").strip()):
                errors.append("%s 标记仲裁但仲裁日期缺失或格式错误" % row_id)
            if not (row.get("arbitration_basis") or "").strip():
                errors.append("%s 标记仲裁但缺少仲裁依据" % row_id)

        final_score = parse_score(row.get("final_score"))
        if final_score is None:
            errors.append("%s 最终质量评分缺失或不在 0-100" % row_id)
        elif final_score < PASS_SCORE:
            errors.append("%s 最终质量评分 %.1f 低于 %.0f" % (row_id, final_score, PASS_SCORE))

        rework_count = parse_int(row.get("rework_count"))
        if rework_count is None or not 0 <= rework_count <= 2:
            errors.append("%s 返工次数缺失或超过 2 次" % row_id)

        final_decision = (row.get("final_decision") or "").strip()
        if final_decision not in FINAL_DECISIONS:
            errors.append("%s 缺少最终结论" % row_id)
        elif final_decision not in RELEASE_DECISIONS:
            errors.append("%s 最终结论为 %s，需从知识库移除后方可发布" % (row_id, final_decision))

        if not SHA256.match((row.get("final_content_sha256") or "").strip()):
            errors.append("%s final_content_sha256 缺失或非法" % row_id)

        if not (row.get("archive_ref") or "").strip():
            errors.append("%s 缺少归档路径" % row_id)

        if (row.get("status") or "").strip() != "closed":
            errors.append("%s 状态未闭环" % row_id)

    return errors


def print_stats(rows: list[dict]) -> None:
    total = len(rows)
    precheck_passed = sum(1 for row in rows if (row.get("engineering_precheck") or "").strip() == "passed")
    a_signed = sum(1 for row in rows if (row.get("reviewer_a_name") or "").strip())
    b_signed = sum(1 for row in rows if (row.get("reviewer_b_name") or "").strip())
    closed = sum(1 for row in rows if (row.get("status") or "").strip() == "closed")
    approved = sum(1 for row in rows
                   if (row.get("final_decision") or "").strip() in RELEASE_DECISIONS)
    scores = [score for score in (parse_score(row.get("final_score")) for row in rows)
              if score is not None]
    average = sum(scores) / len(scores) if scores else 0.0
    print("台账总数：%d" % total)
    print("工程预检通过：%d" % precheck_passed)
    print("复核员 A 已签：%d" % a_signed)
    print("复核员 B 已签：%d" % b_signed)
    print("已终审通过：%d" % approved)
    print("已闭环：%d" % closed)
    print("已评分条目：%d，平均分：%.1f" % (len(scores), average))
    print("待复核：%d" % sum(1 for row in rows if not (row.get("reviewer_a_name") or "").strip()
                              or not (row.get("reviewer_b_name") or "").strip()))


def main() -> int:
    parser = argparse.ArgumentParser(description="临床知识双人复核台账门禁")
    parser.add_argument("--stage", choices=["precheck", "release"], help="校验阶段")
    parser.add_argument("--stats", action="store_true", help="仅输出统计")
    args = parser.parse_args()

    if not LEDGER.is_file():
        print("[FAIL] 台账不存在：%s" % LEDGER)
        return 1
    if not MANIFEST.is_file():
        print("[FAIL] 导入清单不存在：%s" % MANIFEST)
        return 1

    rows = load_ledger()
    manifest = load_manifest()

    if args.stats or not args.stage:
        print_stats(rows)
        if not args.stage:
            return 0

    errors = check_precheck(rows, manifest) if args.stage == "precheck" \
        else check_release(rows, manifest)

    if errors:
        print("[FAIL] %s 校验未通过，共 %d 项：" % (args.stage, len(errors)))
        for error in errors[:50]:
            print("  - " + error)
        if len(errors) > 50:
            print("  ... 其余 %d 项省略" % (len(errors) - 50))
        return 1

    print("[PASS] %s 校验通过：%d 条全部符合要求" % (args.stage, len(rows)))
    return 0


if __name__ == "__main__":
    sys.exit(main())