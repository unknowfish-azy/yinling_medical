# -*- coding: utf-8 -*-
"""
方案 B 收尾：校验 4K 渲染帧的构图是否符合统一契约，并生成缩略图与 meta.json。

只做校验和清单，不重采样画面：构图由渲染时的正交相机精确控制，
这样 4K 原图可以直接复用，不需要二次处理。
"""
from __future__ import annotations

import json
import sys
from pathlib import Path

from PIL import Image

sys.path.insert(0, str(Path(__file__).resolve().parent))
from dh_spec import (BASELINE_RATIO, CANVAS, DISPLAY_NAME, FIGURE_RATIO, MASTER_FRAME, OUT_ROOT,
                     measure, write_display, write_meta, write_preview)

OUT_DIR = OUT_ROOT / "solution-b"
# 渲染器与理论构图的允许偏差（像素），超过就说明相机参数出了问题
TOLERANCE_PX = 12
# 不同模型来源的授权说明，清单里必须写清，避免误商用
LICENSES = {
    "avaturn.glb": "本地 Avaturn 示例模型；商用前请替换为已授权模型（Renderpeople 或 MPFB/CC0）",
    "mpfb.glb": "MakeHuman / MPFB 素材（CC0），可商用",
}


def main() -> None:
    path = OUT_DIR / MASTER_FRAME
    if not path.exists():
        raise SystemExit("找不到渲染帧: %s" % path)

    canvas = Image.open(path)
    if canvas.size != (CANVAS, CANVAS):
        raise SystemExit("尺寸不符: %s，应为 %d×%d" % (canvas.size, CANVAS, CANVAS))
    if canvas.mode != "RGBA":
        raise SystemExit("缺少透明通道: %s" % canvas.mode)

    meta = measure(canvas)
    figure_h = meta["margin_bottom"] - meta["margin_top"]
    expect_h = CANVAS * FIGURE_RATIO
    expect_bottom = CANVAS * BASELINE_RATIO
    problems = []
    if abs(figure_h - expect_h) > TOLERANCE_PX:
        problems.append("人物高度 %d，应为 %.0f" % (figure_h, expect_h))
    if abs(meta["margin_bottom"] - expect_bottom) > TOLERANCE_PX:
        problems.append("脚底基线 %d，应为 %.0f" % (meta["margin_bottom"], expect_bottom))
    center = (meta["margin_left"] + meta["margin_right"]) / 2
    if abs(center - CANVAS / 2) > TOLERANCE_PX:
        problems.append("水平中心 %.0f，应为 %.0f" % (center, CANVAS / 2))
    if problems:
        raise SystemExit("构图不符合统一契约：" + "；".join(problems))

    write_display(canvas, OUT_DIR / DISPLAY_NAME)
    write_preview(canvas, OUT_DIR / "preview.png")
    render_info = {}
    render_path = OUT_DIR / "render.json"
    if render_path.exists():
        render_info = json.loads(render_path.read_text(encoding="utf-8"))
    model = render_info.get("model", "")
    result = write_meta(
        OUT_DIR, "b", "Blender 4K 透明渲染", 1, 0,
        LICENSES.get(model, "本地模型，授权待确认"), "Blender 离线渲染 · %s" % (model or "未知模型"), canvas,
    )
    print(str(result))


if __name__ == "__main__":
    main()