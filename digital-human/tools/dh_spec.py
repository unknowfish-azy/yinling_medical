# -*- coding: utf-8 -*-
"""
两套数字人方案的统一输出契约。

方案 A（AI 生成 + 抠像）与方案 B（Blender 渲染）都按这里的尺寸、构图、
透明通道标准产出，保证前端切换时不会出现缩放跳动或边缘差异。
"""
from __future__ import annotations

import json
from pathlib import Path

import numpy as np
from PIL import Image

# 统一画布与构图：人物高度占 86%，脚底落在 94% 高度处，水平居中
CANVAS = 4096
FIGURE_RATIO = 0.86
BASELINE_RATIO = 0.94

# 统一文件命名：序列帧 frame_0001.png、frame_0002.png ...
FRAME_TEMPLATE = "frame_%04d.png"
MASTER_FRAME = "frame_0001.png"
PREVIEW_SIZE = 1024
# 前端展示图：透明背景的 1024 缩略图（preview.png 是带深色底的检查图，不能上屏）
DISPLAY_NAME = "display_1024.png"

ROOT = Path(__file__).resolve().parents[1]
OUT_ROOT = ROOT / "out"


def measure(canvas: Image.Image) -> dict:
    """读取成品的关键指标：尺寸、通道、alpha 覆盖率、四边留白。"""
    if canvas.mode != "RGBA":
        canvas = canvas.convert("RGBA")
    a = np.asarray(canvas.getchannel("A")).astype(np.float32) / 255.0
    solid = a > 0.5
    cols = solid.max(axis=0)
    rows = solid.max(axis=1)
    return {
        "format": "PNG",
        "color_type": "RGBA8",
        "width": canvas.width,
        "height": canvas.height,
        "alpha_coverage": round(float(solid.mean()), 4),
        "margin_left": int(np.argmax(cols)),
        "margin_right": int(canvas.width - 1 - np.argmax(cols[::-1])),
        "margin_top": int(np.argmax(rows)),
        "margin_bottom": int(canvas.height - 1 - np.argmax(rows[::-1])),
    }


def write_preview(canvas: Image.Image, path: Path) -> None:
    """深色底缩略图：肉眼检查白边、杂色与透明区域（不上屏，仅工序内核对）。"""
    preview = Image.new("RGB", canvas.size, (4, 18, 15))
    preview.paste(canvas, (0, 0), canvas)
    preview.resize((PREVIEW_SIZE, PREVIEW_SIZE), Image.LANCZOS).save(path, "PNG", optimize=True)


def write_display(canvas: Image.Image, path: Path) -> None:
    """前端展示图：保留 alpha 的 1024 缩略图，深色/浅色舞台都能直接叠加。"""
    canvas.resize((PREVIEW_SIZE, PREVIEW_SIZE), Image.LANCZOS).save(path, "PNG", optimize=True)


def write_meta(out_dir: Path, solution: str, method: str, frames: int, fps: float,
               license_text: str, source: str, canvas: Image.Image) -> dict:
    """写出与方案无关的统一清单，两套方案的字段完全一致。"""
    meta = {"solution": solution, "method": method}
    meta.update(measure(canvas))
    meta.update({
        "frames": frames,
        "fps": fps,
        "figure_ratio": FIGURE_RATIO,
        "baseline_ratio": BASELINE_RATIO,
        "frame_template": FRAME_TEMPLATE,
        "master": MASTER_FRAME,
        "display": DISPLAY_NAME,
        "preview": "preview.png",
        "license": license_text,
        "source": source,
    })
    (out_dir / "meta.json").write_text(json.dumps(meta, ensure_ascii=False, indent=2), encoding="utf-8")
    return meta