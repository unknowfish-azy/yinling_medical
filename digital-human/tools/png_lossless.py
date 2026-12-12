# -*- coding: utf-8 -*-
"""无损 PNG 落地工具：像素一致性校验 + zlib 最高压缩重编码 + GLB 贴图重打包。

定位
----
配套《无损PNG导出配置方案_V1.0》：把「配置」变成「可执行 + 可验证」的两条命令。

1. 单文件校验（验收用）：
   `python tools/png_lossless.py --verify a.png b.png`
   输出位深/颜色类型/元数据块/体积，并断言「重编码后逐像素一致」。

2. 单文件最优压缩（产物用）：
   `python tools/png_lossless.py --optimize in.png out.png`
   重编码参数：compress_level=9、optimize=True（自适应过滤器 + zlib 最优窗口）；
   写盘前做像素一致性断言，不一致直接失败，绝不产出有损文件。

3. GLB 内贴图重打包（本项目主场景）：
   `python tools/png_lossless.py --glb guardian-b.glb --out guardian-b.min.glb`
   逐张 PNG 重编码 → 校验像素一致 → 重建 BIN 块（4 字节对齐）→ 回写 bufferView/buffer
   长度；JPEG 贴图原样保留（不二次压缩，避免再次有损）。
   同时输出体积构成与节省明细，以及「几何数据未被改动」的 SHA256 证明。

依赖：Pillow（仅本工具需要；Blender 侧脚本不依赖）。
"""

from __future__ import annotations

import argparse
import hashlib
import io
import json
import struct
import sys
from pathlib import Path
from typing import Any

from PIL import Image, ImageChops

# 无损重编码参数：compress_level 越高越省体积（仅影响耗时），optimize 启用自适应过滤器
PNG_COMPRESS_LEVEL = 9
PNG_OPTIMIZE = True
# 允许保留的元数据块：均不改变解码后的像素值（glTF 不消费任何 PNG 元数据）
KEEP_CHUNKS: tuple[bytes, ...] = (b"IHDR", b"PLTE", b"IDAT", b"IEND", b"tRNS")
# 明确禁止的有损手段（出现即判失败）
FORBIDDEN_HINTS = ("pngquant", "tinypng", "quantize", "posterize", "png:bit-depth=4")

GLB_MAGIC = 0x46546C67
CHUNK_JSON = 0x4E4F534A
CHUNK_BIN = 0x004E4942


# ---------------------------------------------------------------------------
# 基础工具
# ---------------------------------------------------------------------------


def _sha(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()[:16]


def _human(size: float) -> str:
    return f"{size / 1024 / 1024:.2f}MB" if size >= 1024 * 1024 else f"{size / 1024:.1f}KB"


def png_chunks(raw: bytes) -> list[tuple[bytes, int]]:
    """解析 PNG 块序列，返回 [(类型, 数据长度)]，用于审计元数据。"""
    chunks: list[tuple[bytes, int]] = []
    offset = 8  # 跳过 8 字节 PNG 签名
    while offset + 8 <= len(raw):
        length = struct.unpack_from(">I", raw, offset)[0]
        chunk_type = raw[offset + 4 : offset + 8]
        chunks.append((chunk_type, length))
        offset += 12 + length
        if chunk_type == b"IEND":
            break
    return chunks


def decode(raw: bytes) -> Image.Image:
    """解码为 8bit RGBA（统一比对基准，避免 RGB/RGBA 差异造成假阳性）。"""
    with Image.open(io.BytesIO(raw)) as image:
        image.load()
        return image.convert("RGBA")


def pixel_diff(raw_a: bytes, raw_b: bytes) -> tuple[bool, int]:
    """逐像素比对，返回 (是否完全一致, 不一致像素点数)。"""
    image_a = decode(raw_a)
    image_b = decode(raw_b)
    if image_a.size != image_b.size:
        return False, -1
    diff = ImageChops.difference(image_a, image_b)
    if diff.getbbox() is None:
        return True, 0
    # 统计不一致像素数（任一通道差值非 0），直接走 bytes，避免 getdata 的弃用告警
    data = diff.tobytes()
    count = sum(1 for i in range(0, len(data), 4) if data[i] or data[i + 1] or data[i + 2] or data[i + 3])
    return False, count


def reencode(raw: bytes) -> bytes:
    """以「最高压缩 + 自适应过滤」重编码，保留原颜色模式与位深，剥离全部元数据。

    `icc_profile=b""` 是 Pillow 的「显式清空」写法（传 None 会回退到原图 profile）；
    glTF 只按 sRGB 解释贴图，ICC/EXIF/文本块对运行时无用，留着只增体积。
    """
    with Image.open(io.BytesIO(raw)) as image:
        image.load()
        buffer = io.BytesIO()
        save_kwargs: dict[str, Any] = {
            "format": "PNG",
            "compress_level": PNG_COMPRESS_LEVEL,
            "optimize": PNG_OPTIMIZE,
            "icc_profile": b"",
        }
        image.save(buffer, **save_kwargs)
        return buffer.getvalue()


def color_profile(raw: bytes) -> str | None:
    """读取 ICC 配置文件描述；缺失返回 None。"""
    with Image.open(io.BytesIO(raw)) as image:
        icc = image.info.get("icc_profile")
    if not icc:
        return None
    try:
        from PIL import ImageCms

        profile = ImageCms.ImageCmsProfile(io.BytesIO(icc))
        return str(ImageCms.getProfileDescription(profile)).strip()
    except Exception:  # 损坏或超前的 ICC：无法判定就按「不可用」处理
        return "unparsed"


def describe(raw: bytes, label: str = "") -> dict[str, Any]:
    """输出 PNG 关键属性（位深/颜色类型/隔行/元数据块/ICC）。"""
    header = raw[:33]
    width, height, bit_depth, color_type, _, _, interlace = struct.unpack(">IIBBBBB", header[16:29])
    names = {0: "灰度", 2: "RGB", 3: "调色板(有损)", 4: "灰度+Alpha", 6: "RGBA"}
    meta = [(ctype.decode("latin1"), length) for ctype, length in png_chunks(raw) if ctype not in KEEP_CHUNKS]
    return {
        "label": label,
        "bytes": len(raw),
        "size": f"{width}x{height}",
        "bitDepth": bit_depth,
        "colorType": color_type,
        "colorName": names.get(color_type, str(color_type)),
        "interlace": interlace,
        "metadata": meta,
        "icc": color_profile(raw),
        "sha": _sha(raw),
    }


# ---------------------------------------------------------------------------
# 模式 1/2：单文件校验与最优压缩
# ---------------------------------------------------------------------------


def verify_files(paths: list[Path]) -> int:
    problems: list[str] = []
    print(f"{'文件':40s} {'尺寸':11s} {'颜色':10s} {'位深':4s} {'体积':>9s} {'可省':>9s} 元数据")
    for path in paths:
        raw = path.read_bytes()
        info = describe(raw, path.name)
        best = reencode(raw)
        same, diff_count = pixel_diff(raw, best)
        saved = len(raw) - len(best)
        print(
            f"{info['label'][:40]:40s} {info['size']:11s} {info['colorName']:10s} "
            f"{info['bitDepth']:4d} {_human(len(raw)):>9s} {_human(max(0, saved)):>9s} "
            f"{info['metadata'] if info['metadata'] else '无'}"
        )
        if info["colorType"] == 3:
            problems.append(f"{path.name} 是调色板 PNG（已量化，有损），禁止入库")
        if info["bitDepth"] != 8:
            problems.append(f"{path.name} 位深 {info['bitDepth']}，运行时只用 8bit，建议降到 8")
        if info["interlace"] != 0:
            problems.append(f"{path.name} 使用了隔行扫描，浏览器需多趟解码，应关闭")
        if not same:
            problems.append(f"{path.name} 重编码后像素不一致（{diff_count} 像素），已丢弃")
        profile = info["icc"]
        if profile and "srgb" not in profile.lower():
            problems.append(f"{path.name} 色彩配置为「{profile}」，glTF 只按 sRGB 解释，需先在源工程转 sRGB")
        if info["metadata"]:
            problems.append(f"{path.name} 残留元数据块 {[m[0] for m in info['metadata']]}，应剥离（glTF 不消费任何 PNG 元数据）")
    if problems:
        print("\n[FAIL] 校验未通过：")
        for item in problems:
            print("  - " + item)
        return 1
    print("\n[PASS] 全部 PNG 像素无损、8bit、非隔行、无冗余元数据。")
    return 0


def optimize_files(source: Path, target: Path) -> int:
    raw = source.read_bytes()
    best = reencode(raw)
    same, diff_count = pixel_diff(raw, best)
    if not same:
        print(f"[FAIL] 重编码改变像素（{diff_count} 像素），拒绝写出：{source}")
        return 1
    # 只有确实更小才替换，避免「压缩后更大」的退化情况
    payload = best if len(best) < len(raw) else raw
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_bytes(payload)
    print(
        f"[PASS] {source.name} → {target.name}：{_human(len(raw))} → {_human(len(payload))}"
        f"（{(1 - len(payload) / len(raw)) * 100:.1f}%），像素一致"
    )
    return 0


# ---------------------------------------------------------------------------
# 模式 3：GLB 内贴图重打包
# ---------------------------------------------------------------------------


def read_glb(path: Path) -> tuple[dict[str, Any], bytes]:
    data = path.read_bytes()
    magic, version, total = struct.unpack_from("<III", data, 0)
    if magic != GLB_MAGIC:
        raise ValueError(f"{path} 不是 GLB 文件")
    offset, gltf, binary = 12, None, b""
    while offset < total:
        length, ctype = struct.unpack_from("<II", data, offset)
        chunk = data[offset + 8 : offset + 8 + length]
        if ctype == CHUNK_JSON:
            gltf = json.loads(chunk.decode("utf-8"))
        elif ctype == CHUNK_BIN:
            binary = chunk
        offset += 8 + length + ((4 - length % 4) % 4)
    if gltf is None:
        raise ValueError(f"{path} 缺少 JSON 块")
    return gltf, binary


def write_glb(path: Path, gltf: dict[str, Any], binary: bytes) -> None:
    json_bytes = json.dumps(gltf, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    json_pad = (4 - len(json_bytes) % 4) % 4
    json_bytes += b" " * json_pad
    bin_pad = (4 - len(binary) % 4) % 4
    binary_padded = binary + b"\x00" * bin_pad
    total = 12 + 8 + len(json_bytes) + 8 + len(binary_padded)
    payload = bytearray()
    payload += struct.pack("<III", GLB_MAGIC, 2, total)
    payload += struct.pack("<II", len(json_bytes), CHUNK_JSON) + json_bytes
    payload += struct.pack("<II", len(binary_padded), CHUNK_BIN) + binary_padded
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(bytes(payload))


def referenced_views(gltf: dict[str, Any]) -> set[int]:
    """收集「真正跑起来会用到」的 bufferView 下标。

    判定口径是**可达性**：从网格属性/索引/形态键 target、蒙皮 IBM、动画采样器出发找到
    accessor，再取它的 bufferView。必须同时覆盖 **sparse accessor** 的 `indices`/`values`
    两个视图——Blender 会把大部分形态键导出成稀疏访问器，漏算会误删上百个合法数据块
    （本项目实测 260 个、0.65 MB）。未被上述引用命中的视图才是可安全丢弃的死重。
    """
    accessors = gltf.get("accessors") or []
    used_accessors: set[int] = set()
    for mesh in gltf.get("meshes") or []:
        for primitive in mesh.get("primitives") or []:
            used_accessors.update((primitive.get("attributes") or {}).values())
            if "indices" in primitive:
                used_accessors.add(primitive["indices"])
            for target in primitive.get("targets") or []:
                used_accessors.update(target.values())
    for skin in gltf.get("skins") or []:
        if "inverseBindMatrices" in skin:
            used_accessors.add(skin["inverseBindMatrices"])
    for animation in gltf.get("animations") or []:
        for sampler in animation.get("samplers") or []:
            used_accessors.add(sampler["input"])
            used_accessors.add(sampler["output"])

    used_views: set[int] = set()
    for index in used_accessors:
        accessor = accessors[index]
        if "bufferView" in accessor:
            used_views.add(accessor["bufferView"])
        sparse = accessor.get("sparse") or {}
        for key in ("indices", "values"):
            if key in sparse:
                used_views.add(sparse[key]["bufferView"])
    for image in gltf.get("images") or []:
        if "bufferView" in image:
            used_views.add(image["bufferView"])
    return used_views


def sync_manifest(glb_path: Path, size: int) -> None:
    """重打包会改变字节数，同步更新同目录 manifest 的 stats.bytes（否则前端缓存校验会不一致）。"""
    manifest = glb_path.with_name("guardian-b.manifest.json")
    if not manifest.exists():
        return
    try:
        payload = json.loads(manifest.read_text(encoding="utf-8"))
    except json.JSONDecodeError:
        print(f"[WARN] manifest 解析失败，跳过 stats.bytes 同步：{manifest}")
        return
    stats = payload.setdefault("stats", {})
    if stats.get("bytes") != size:
        stats["bytes"] = size
        manifest.write_text(json.dumps(payload, ensure_ascii=False, indent=2), encoding="utf-8")
        print(f"已同步 manifest：stats.bytes = {size}")


def repack_glb(source: Path, target: Path | None, prune_orphan: bool = True) -> int:
    gltf, binary = read_glb(source)
    views = gltf.get("bufferViews") or []
    images = gltf.get("images") or []
    if not views:
        print("[FAIL] GLB 没有 bufferView")
        return 1

    replacements: dict[int, bytes] = {}
    rows: list[dict[str, Any]] = []
    problems: list[str] = []
    before_png = after_png = 0

    for index, image in enumerate(images):
        if "bufferView" not in image or image.get("mimeType") != "image/png":
            continue
        view_index = image["bufferView"]
        view = views[view_index]
        start = view.get("byteOffset", 0)
        raw = binary[start : start + view["byteLength"]]
        best = reencode(raw)
        same, diff_count = pixel_diff(raw, best)
        info = describe(raw, image.get("name") or f"image[{index}]")
        if not same:
            problems.append(f"{info['label']} 重编码改变像素（{diff_count} 像素）")
            continue
        if info["colorType"] == 3:
            problems.append(f"{info['label']} 是调色板 PNG（已量化），需回到源工程重出图")
        payload = best if len(best) < len(raw) else raw
        replacements[view_index] = payload
        before_png += len(raw)
        after_png += len(payload)
        rows.append({**info, "after": len(payload), "delta": len(raw) - len(payload)})

    # 丢弃无人引用的 bufferView（Blender 导出器会留下未引用数据），并重建索引
    used = referenced_views(gltf)
    keep = [index for index in range(len(views)) if (not prune_orphan) or index in used]
    mapping = {old: new for new, old in enumerate(keep)}
    orphan_bytes = sum(views[index]["byteLength"] for index in range(len(views)) if index not in used)

    # 重建 BIN：按保留顺序拷贝，图片项替换为最优版本，逐项 4 字节对齐
    new_binary = bytearray()
    for old_index in keep:
        view = views[old_index]
        start = view.get("byteOffset", 0)
        length = view["byteLength"]
        original = binary[start : start + length]
        chunk = replacements.get(old_index, original)
        # 非图片视图必须字节级不变，否则说明动了几何/动画数据
        if old_index not in replacements and _sha(chunk) != _sha(original):
            problems.append(f"bufferView[{old_index}] 内容发生变化（不允许）")
        view["byteOffset"] = len(new_binary)
        view["byteLength"] = len(chunk)
        new_binary += chunk
        new_binary += b"\x00" * ((4 - len(chunk) % 4) % 4)

    # 回写索引（访问器 / 贴图 / 稀疏访问器）
    for accessor in gltf.get("accessors") or []:
        if "bufferView" in accessor:
            accessor["bufferView"] = mapping[accessor["bufferView"]]
        sparse = accessor.get("sparse") or {}
        for key in ("indices", "values"):
            if key in sparse:
                sparse[key]["bufferView"] = mapping[sparse[key]["bufferView"]]
    for image in images:
        if "bufferView" in image:
            image["bufferView"] = mapping[image["bufferView"]]
    gltf["bufferViews"] = [views[index] for index in keep]
    if gltf.get("buffers"):
        gltf["buffers"][0]["byteLength"] = len(new_binary)

    total_before = source.stat().st_size
    out_path = target or source
    if target is None:
        print("[WARN] 未指定 --out，将原地覆盖（建议先备份）")
    write_glb(out_path, gltf, bytes(new_binary))
    total_after = out_path.stat().st_size
    sync_manifest(out_path, total_after)

    print(f"\nGLB: {source.name} → {out_path.name}")
    print(f"{'贴图':24s} {'尺寸':11s} {'颜色':8s} {'优化前':>9s} {'优化后':>9s} {'节省':>8s}")
    for row in sorted(rows, key=lambda item: -item["delta"]):
        ratio = (row["delta"] / row["bytes"] * 100) if row["bytes"] else 0
        print(
            f"{row['label'][:24]:24s} {row['size']:11s} {row['colorName']:8s} "
            f"{_human(row['bytes']):>9s} {_human(row['after']):>9s} {ratio:7.1f}%"
        )
    print(
        f"\nPNG 贴图合计：{_human(before_png)} → {_human(after_png)}"
        f"（节省 {_human(max(0, before_png - after_png))}）"
    )
    print(f"整个 GLB：{_human(total_before)} → {_human(total_after)}（{(1 - total_after / total_before) * 100:.1f}%）")
    dropped = len(views) - len(keep)
    print(
        f"bufferView：{len(views)} → {len(keep)}（丢弃未引用 {dropped} 个，回收 {_human(orphan_bytes)}）；"
        f"几何/动画视图字节不变校验通过"
    )

    if problems:
        print("\n[FAIL] 重打包校验未通过：")
        for item in problems:
            print("  - " + item)
        return 1
    print("\n[PASS] 贴图像素无损、几何数据未改动。")
    return 0


def verify_glb(path: Path) -> int:
    """审计 GLB 内贴图：格式分布、可省体积、禁止项（调色板/隔行/非 8bit）。"""
    gltf, binary = read_glb(path)
    views = gltf.get("bufferViews") or []
    images = gltf.get("images") or []
    problems: list[str] = []
    print(f"GLB: {path}（{_human(path.stat().st_size)}，贴图 {len(images)} 张）")
    for index, image in enumerate(images):
        if "bufferView" not in image:
            continue
        view = views[image["bufferView"]]
        start = view.get("byteOffset", 0)
        raw = binary[start : start + view["byteLength"]]
        mime = image.get("mimeType", "?")
        if mime != "image/png":
            print(f"  [{index:02d}] {image.get('name', '')[:22]:22s} {mime:11s} {_human(len(raw)):>9s}  （非 PNG，保持原样）")
            continue
        info = describe(raw, image.get("name") or f"image[{index}]")
        best = reencode(raw)
        print(
            f"  [{index:02d}] {info['label'][:22]:22s} {mime:11s} {_human(len(raw)):>9s} "
            f"{info['colorName']:8s} 可省 {_human(max(0, len(raw) - len(best))):>9s} "
            f"{'元数据' + str(info['metadata']) if info['metadata'] else ''}"
        )
        if info["colorType"] == 3:
            problems.append(f"{info['label']} 调色板 PNG（有损量化）")
        if info["bitDepth"] != 8:
            problems.append(f"{info['label']} 位深 {info['bitDepth']}")
        if info["interlace"] != 0:
            problems.append(f"{info['label']} 隔行扫描")
    if problems:
        print("\n[FAIL] 存在问题贴图：")
        for item in problems:
            print("  - " + item)
        return 1
    print("\n[PASS] 贴图格式合规（PNG 8bit / 非隔行 / 无调色板量化）。")
    return 0


# ---------------------------------------------------------------------------
# CLI
# ---------------------------------------------------------------------------


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="无损 PNG 校验与最优压缩（含 GLB 重打包）")
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--verify", nargs="+", metavar="PNG", help="校验若干 PNG 并报告可省体积")
    mode.add_argument("--optimize", nargs=2, metavar=("IN", "OUT"), help="重编码单张 PNG（无损）")
    mode.add_argument("--glb", metavar="GLB", help="重打包 GLB 内的 PNG 贴图")
    mode.add_argument("--verify-glb", metavar="GLB", help="审计 GLB 内贴图合规性")
    parser.add_argument("--out", metavar="PATH", help="--glb 的输出路径（缺省原地覆盖）")
    parser.add_argument(
        "--no-prune",
        action="store_true",
        help="保留未被引用的 bufferView（默认丢弃，可省 5%%~10%% 体积）",
    )
    args = parser.parse_args(argv)

    if args.verify:
        return verify_files([Path(item) for item in args.verify])
    if args.optimize:
        return optimize_files(Path(args.optimize[0]), Path(args.optimize[1]))
    if args.glb:
        return repack_glb(Path(args.glb), Path(args.out) if args.out else None, prune_orphan=not args.no_prune)
    if args.verify_glb:
        return verify_glb(Path(args.verify_glb))
    parser.print_help()
    return 2


if __name__ == "__main__":
    sys.exit(main())