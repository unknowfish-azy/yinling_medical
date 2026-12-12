# -*- coding: utf-8 -*-
"""
两套方案的统一校验：格式、尺寸、透明通道、构图必须完全一致，切换时不能有视觉差异。

用法：python tools/verify_solutions.py
任一指标越界即以非 0 退出，方便接进 CI。
"""
from __future__ import annotations

import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from dh_spec import OUT_ROOT

SOLUTIONS = {"a": "AI 生成", "b": "Blender 渲染"}
# 允许的偏差：构图 12px，alpha 覆盖率 0.05（体型不同，覆盖率不可能完全相等）
TOLERANCE_PX = 12
TOLERANCE_COVERAGE = 0.05


def load(solution: str) -> dict:
    path = OUT_ROOT / ("solution-%s" % solution) / "meta.json"
    if not path.exists():
        raise SystemExit("缺少清单: %s" % path)
    return json.loads(path.read_text(encoding="utf-8"))


def main() -> None:
    metas = {key: load(key) for key in SOLUTIONS}
    base = metas["a"]
    problems = []

    for key, meta in metas.items():
        for field in ("format", "color_type", "width", "height", "frames", "figure_ratio", "baseline_ratio"):
            if meta.get(field) != base.get(field):
                problems.append("%s 的 %s=%s，与方案 A 的 %s 不一致" % (key, field, meta.get(field), base.get(field)))
        if abs(meta["margin_top"] - base["margin_top"]) > TOLERANCE_PX:
            problems.append("%s 顶部留白 %d，与方案 A 的 %d 偏差过大" % (key, meta["margin_top"], base["margin_top"]))
        if abs(meta["margin_bottom"] - base["margin_bottom"]) > TOLERANCE_PX:
            problems.append("%s 脚底基线 %d，与方案 A 的 %d 偏差过大" % (key, meta["margin_bottom"], base["margin_bottom"]))

    for key, meta in metas.items():
        if abs(meta["alpha_coverage"] - base["alpha_coverage"]) > TOLERANCE_COVERAGE:
            problems.append("%s 的 alpha 覆盖率 %.4f 偏离方案 A 的 %.4f 过多"
                            % (key, meta["alpha_coverage"], base["alpha_coverage"]))

    print("%-4s %-14s %-10s %-9s %-7s %-9s %s" % ("方案", "来源", "尺寸", "通道", "覆盖率", "人物高度", "脚底基线"))
    for key, meta in metas.items():
        print("%-6s %-14s %-10s %-9s %-8.4f %-9d %d" % (
            key, SOLUTIONS[key], "%dx%d" % (meta["width"], meta["height"]), meta["color_type"],
            meta["alpha_coverage"], meta["margin_bottom"] - meta["margin_top"], meta["margin_bottom"]))

    if problems:
        print("\n不一致项：")
        for item in problems:
            print(" - " + item)
        raise SystemExit(1)
    print("\n两套方案输出规格一致，可无差异切换。")


if __name__ == "__main__":
    main()