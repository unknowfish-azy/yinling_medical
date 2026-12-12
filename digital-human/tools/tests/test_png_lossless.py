# -*- coding: utf-8 -*-
"""无损 PNG 工具自测（系统 Python 运行，仅依赖 Pillow）。

运行：
    python tools/tests/test_png_lossless.py

覆盖：PNG 属性解析、重编码像素一致性、单文件最优压缩落盘、
GLB 重打包（贴图无损替换 + 非图片视图字节不变 + 索引重映射）、GLB 合规审计。
任一断言失败即以非 0 退出。
"""

from __future__ import annotations

import io
import json
import struct
import sys
import tempfile
from pathlib import Path

from PIL import Image

TOOLS = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(TOOLS))

import png_lossless as P  # noqa: E402

FAILURES: list[str] = []


def case(name: str, func) -> None:
    try:
        func()
        print(f"  [PASS] {name}")
    except AssertionError as error:
        FAILURES.append(f"{name}: {error}")
        print(f"  [FAIL] {name}: {error}")
    except Exception as error:
        FAILURES.append(f"{name}: {type(error).__name__}: {error}")
        print(f"  [FAIL] {name}: {type(error).__name__}: {error}")


def make_png(size: int = 32) -> bytes:
    """生成可压缩的 RGBA 测试图（渐变 + 半透明边缘），模拟真实贴图。"""
    image = Image.new("RGBA", (size, size))
    pixels = image.load()
    for y in range(size):
        for x in range(size):
            pixels[x, y] = (x * 8 % 256, y * 8 % 256, (x + y) * 4 % 256, 255 if x > 2 else 128)
    buffer = io.BytesIO()
    # 故意用最低压缩级别模拟「未优化」的源文件
    image.save(buffer, format="PNG", compress_level=0)
    return buffer.getvalue()


def test_describe() -> None:
    info = P.describe(make_png(), "probe")
    assert info["bitDepth"] == 8, f"位深应为 8，实际 {info['bitDepth']}"
    assert info["colorType"] == 6, f"颜色类型应为 RGBA(6)，实际 {info['colorType']}"
    assert info["interlace"] == 0, "不应隔行"
    assert info["size"] == "32x32", f"尺寸解析错误 {info['size']}"


def test_reencode_identity() -> None:
    raw = make_png()
    best = P.reencode(raw)
    same, count = P.pixel_diff(raw, best)
    assert same, f"重编码改变像素 {count} 个"
    assert len(best) < len(raw), f"compress_level=9 应更小：{len(raw)} → {len(best)}"


def test_optimize_files() -> None:
    raw = make_png()
    with tempfile.TemporaryDirectory() as folder:
        source = Path(folder) / "in.png"
        target = Path(folder) / "out.png"
        source.write_bytes(raw)
        assert P.optimize_files(source, target) == 0, "optimize 应返回 0"
        assert target.exists(), "未写出目标文件"
        same, count = P.pixel_diff(raw, target.read_bytes())
        assert same, f"落盘文件像素不一致 {count}"


def build_glb(path: Path) -> bytes:
    """构造最小 GLB：1 张 PNG 贴图 + 1 段几何数据（用于验证非图片视图不被改动）。"""
    image = make_png()
    geometry = struct.pack("<4f", 1.0, 2.0, 3.0, 4.0)
    binary = image + b"\x00" * ((4 - len(image) % 4) % 4) + geometry
    gltf = {
        "asset": {"version": "2.0", "generator": "test"},
        "buffers": [{"byteLength": len(binary)}],
        "bufferViews": [
            {"buffer": 0, "byteOffset": 0, "byteLength": len(image)},
            {
                "buffer": 0,
                "byteOffset": len(image) + ((4 - len(image) % 4) % 4),
                "byteLength": len(geometry),
            },
        ],
        "images": [{"name": "test.png", "mimeType": "image/png", "bufferView": 0}],
        "accessors": [{"bufferView": 1, "componentType": 5126, "count": 1, "type": "SCALAR"}],
        "meshes": [{"primitives": [{"attributes": {"POSITION": 0}}]}],
    }
    P.write_glb(path, gltf, binary)
    return image


def test_glb_repack() -> None:
    with tempfile.TemporaryDirectory() as folder:
        source = Path(folder) / "in.glb"
        target = Path(folder) / "out.glb"
        original_image = build_glb(source)
        before = source.stat().st_size
        assert P.repack_glb(source, target, prune_orphan=True) == 0, "重打包应返回 0"
        gltf, binary = P.read_glb(target)
        assert target.stat().st_size < before, f"文件应更小：{before} → {target.stat().st_size}"
        assert len(gltf["bufferViews"]) == 2, "被引用的视图不应被裁剪"
        assert gltf["buffers"][0]["byteLength"] <= len(binary), "buffer.byteLength 应不大于 BIN"
        # 贴图像素一致
        view = gltf["bufferViews"][gltf["images"][0]["bufferView"]]
        start = view.get("byteOffset", 0)
        same, count = P.pixel_diff(original_image, binary[start : start + view["byteLength"]])
        assert same, f"GLB 内贴图被改动 {count} 像素"
        # 几何视图字节不变
        gview = gltf["bufferViews"][gltf["accessors"][0]["bufferView"]]
        gstart = gview.get("byteOffset", 0)
        assert binary[gstart : gstart + gview["byteLength"]] == struct.pack("<4f", 1.0, 2.0, 3.0, 4.0), "几何数据被改动"


def test_verify_glb() -> None:
    with tempfile.TemporaryDirectory() as folder:
        path = Path(folder) / "a.glb"
        build_glb(path)
        assert P.verify_glb(path) == 0, "合规 GLB 审计应通过"


def main() -> int:
    print("== 无损 PNG 工具自测 ==")
    case("PNG 属性解析", test_describe)
    case("重编码像素一致", test_reencode_identity)
    case("单文件最优压缩落盘", test_optimize_files)
    case("GLB 重打包", test_glb_repack)
    case("GLB 合规审计", test_verify_glb)
    if FAILURES:
        print(f"\nTESTS FAILED {len(FAILURES)} 项：")
        for item in FAILURES:
            print("  - " + item)
        return 1
    print("\nTESTS PASSED 5/5")
    return 0


if __name__ == "__main__":
    sys.exit(main())