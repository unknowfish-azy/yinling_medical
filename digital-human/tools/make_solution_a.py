# -*- coding: utf-8 -*-
"""
方案 A：把 AI 生成的白底数字人做成透明背景 4K PNG。

处理链路：白底抠像 -> 白块清理 -> 羽化 -> 白边去污 -> 统一构图 -> 输出 4096×4096 RGBA。
输出规格由 dh_spec 定义，与方案 B 完全一致，切换时不会出现尺寸或透明通道差异。
"""
from __future__ import annotations

import sys
from pathlib import Path

import numpy as np
from PIL import Image
from scipy import ndimage

sys.path.insert(0, str(Path(__file__).resolve().parent))
from dh_spec import (BASELINE_RATIO, CANVAS, DISPLAY_NAME, FIGURE_RATIO, MASTER_FRAME, ROOT,
                     write_display, write_meta, write_preview)

SRC = ROOT / "raw" / "ai-source-stylized.jpg"
OUT_DIR = ROOT / "out" / "solution-a"


def matte_white_background(rgb: np.ndarray) -> np.ndarray:
    """从四边泛洪出背景区域；用「足够亮 + 低饱和」判定白底，保住脸部高光。"""
    low = rgb.min(axis=2).astype(np.int16)
    chroma = (rgb.max(axis=2).astype(np.int16) - low)
    # 种子：四边上真正的白，或接近白的浅灰
    border_white = (low > 218) & (chroma < 14)
    seed = np.zeros(low.shape, dtype=bool)
    seed[0, :] = border_white[0, :]
    seed[-1, :] = border_white[-1, :]
    seed[:, 0] = border_white[:, 0]
    seed[:, -1] = border_white[:, -1]
    # 可穿透：白底、人物与地面之间的浅灰过渡、脚下柔和投影；皮肤/衣服饱和度更高，不会被吃掉。
    # 投影是 AI 打的冷光，偏蓝灰（B 比 R 高 20 上下），所以额外放行「亮 + 偏冷」的灰。
    blue = rgb[..., 2].astype(np.int16)
    passable = ((low > 110) & (chroma < 18)) | ((low > 90) & (chroma < 45) & (blue >= rgb[..., 0]))
    background = ndimage.binary_propagation(seed, mask=passable)
    # 背景外扩 2px，把贴边的白边和淡淡的光晕一并吃掉
    background = ndimage.binary_dilation(background, iterations=2)

    # 被人物包住、泛洪到不了的白块（腿间、手臂内侧、鞋间地面反光），按连通域单独清掉。
    # 判据是「纯白且内部没有任何深色图案」：这样能删掉残留白块，又能保住胸前徽标里的 logo。
    character = ~background
    blue = rgb[..., 2].astype(np.int16)
    # 纯白残留 + 冷光投影（浅灰偏蓝）都算「该清掉的白」；内部有深色图案的（徽标 logo）后面会保住
    white = ((low > 205) & (chroma < 14)) | ((low > 90) & (chroma < 45) & (blue >= rgb[..., 0]))
    labels, count = ndimage.label(white)
    for index, slice_ in enumerate(ndimage.find_objects(labels), start=1):
        if slice_ is None:
            continue
        comp = labels[slice_] == index
        area = int(comp.sum())
        if not 120 < area < 2_000_000:
            continue
        filled = ndimage.binary_fill_holes(comp)
        hole = filled & ~comp
        detail = int((hole & (low[slice_] < 190)).sum())
        if detail == 0:
            character[slice_] = character[slice_] & ~comp

    # 再收 1px：抠像边界常留一圈半透明的白，向内收一点再羽化，边缘就没有亮边了
    character = ndimage.binary_erosion(character, iterations=1)
    return character.astype(np.float32)


def refine_alpha(alpha: np.ndarray) -> np.ndarray:
    """轻微羽化，保留抗锯齿，同时避免边缘发硬。"""
    blurred = ndimage.gaussian_filter(alpha, sigma=1.0)
    return np.clip((blurred - 0.25) / 0.55, 0.0, 1.0)


def decontaminate_white(rgb: np.ndarray, alpha: np.ndarray) -> np.ndarray:
    """半透明边缘去白边：按 alpha 反混合，抵消白背景的光渗。"""
    a = np.clip(alpha, 0.05, 1.0)[..., None]
    out = (rgb.astype(np.float32) - (1.0 - a) * 255.0) / a
    return np.clip(out, 0, 255).astype(np.uint8)


def compose_canvas(rgba: Image.Image) -> Image.Image:
    """按统一构图放进 4096 画布：高度 86%、脚底 94%、水平居中。"""
    bbox = rgba.getchannel("A").point(lambda v: 255 if v > 24 else 0).getbbox()
    figure = rgba.crop(bbox)
    target_h = int(CANVAS * FIGURE_RATIO)
    scale = target_h / figure.height
    target_w = max(1, int(round(figure.width * scale)))
    if target_w > CANVAS:
        scale = CANVAS / figure.width
        target_w = CANVAS
        target_h = max(1, int(round(figure.height * scale)))
    figure = figure.resize((target_w, target_h), Image.LANCZOS)

    canvas = Image.new("RGBA", (CANVAS, CANVAS), (0, 0, 0, 0))
    x = (CANVAS - target_w) // 2
    y = int(CANVAS * BASELINE_RATIO) - target_h
    canvas.alpha_composite(figure, (x, max(0, y)))
    return canvas


def main() -> None:
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    src = Image.open(SRC).convert("RGB")
    rgb = np.asarray(src)

    alpha = refine_alpha(matte_white_background(rgb))
    rgb_clean = decontaminate_white(rgb, alpha)
    rgba = Image.fromarray(np.dstack([rgb_clean, (alpha * 255).astype(np.uint8)]), "RGBA")
    # 不做锐化：在 alpha 边界上锐化会拉出一圈亮边，源图与画布尺寸接近，直接合成即可
    canvas = compose_canvas(rgba)
    canvas.save(OUT_DIR / MASTER_FRAME, "PNG", optimize=True)
    write_display(canvas, OUT_DIR / DISPLAY_NAME)
    write_preview(canvas, OUT_DIR / "preview.png")

    meta = write_meta(
        OUT_DIR, "a", "AI 文生图 + 白底抠像", 1, 0,
        "AI 生成，可商用", "本地 AI 文生图", canvas,
    )
    print(str(meta))


if __name__ == "__main__":
    main()