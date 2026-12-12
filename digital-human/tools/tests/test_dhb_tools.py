# -*- coding: utf-8 -*-
"""P2 工具链自测（在 Blender 内运行，覆盖 Blender 依赖模块）。

运行：
    blender --background --python tools/tests/test_dhb_tools.py

覆盖：权重边界约束、平滑插值、多键混合总量约束、姿势表校验器（正例 + 3 个负例）、
姿势表归一化、形态键形变函数注册表、MorphBlend 收敛与复位。
任一断言失败即以非 0 退出，可直接进 CI。
"""

from __future__ import annotations

import json
import sys
from pathlib import Path

TOOLS = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(TOOLS))

import dhb_common as C  # noqa: E402
import dhb_morph as M  # noqa: E402

FAILURES: list[str] = []


def case(name: str, func) -> None:
    try:
        func()
        print(f"  [PASS] {name}")
    except AssertionError as error:
        FAILURES.append(f"{name}: {error}")
        print(f"  [FAIL] {name}: {error}")
    except Exception as error:  # 异常同样计为失败，避免被吞掉
        FAILURES.append(f"{name}: {type(error).__name__}: {error}")
        print(f"  [FAIL] {name}: {type(error).__name__}: {error}")


def eq(actual, expect, label: str = "") -> None:
    assert actual == expect, f"{label} 期望 {expect!r}，实际 {actual!r}"


def load_template() -> dict:
    return json.loads((TOOLS / "pose-library.template.json").read_text(encoding="utf-8"))


# ---------------------------------------------------------------------------
# 1. 数值工具
# ---------------------------------------------------------------------------


def test_clamp_weight() -> None:
    table = [(1.5, 1.0), (-0.3, 0.0), (0.42, 0.42), ("0.5", 0.5), (None, 0.0),
             ("abc", 0.0), (float("nan"), 0.0), (float("inf"), 0.0), (True, 1.0)]
    for raw, expect in table:
        eq(M.clamp_weight(raw), expect, f"clamp_weight({raw!r})")


def test_smoothstep() -> None:
    eq(M.smoothstep(0.0, 1.0, 0.0), 0.0, "左端点")
    eq(M.smoothstep(0.0, 1.0, 1.0), 1.0, "右端点")
    assert abs(M.smoothstep(0.0, 1.0, 0.5) - 0.5) < 1e-9, "中点应为 0.5"
    eq(M.smoothstep(1.0, 1.0, 0.4), 0.0, "退化区间左")
    eq(M.smoothstep(1.0, 1.0, 1.2), 1.0, "退化区间右")
    assert M.smoothstep(0.0, 1.0, -5.0) == 0.0, "下越界钳制"
    assert M.smoothstep(0.0, 1.0, 5.0) == 1.0, "上越界钳制"


def test_normalize_total() -> None:
    scaled = M._normalize_total({"a": 1.0, "b": 1.0}, 1.0)
    assert abs(scaled["a"] - 0.5) < 1e-9 and abs(scaled["b"] - 0.5) < 1e-9, "等比缩放"
    keep = M._normalize_total({"a": 0.3, "b": 0.2}, 1.0)
    eq(keep, {"a": 0.3, "b": 0.2}, "未超限不改动")
    eq(M._normalize_total({}, 1.0), {}, "空输入")


# ---------------------------------------------------------------------------
# 2. 姿势表校验器（正例 + 负例）
# ---------------------------------------------------------------------------


def test_pose_valid() -> None:
    problems = C.validate_pose_library(load_template())
    eq(problems, [], "模板应零问题")


def test_pose_bad_clip() -> None:
    payload = load_template()
    payload["poses"][0]["clip"] = "Idle"  # 非冻结命名
    problems = C.validate_pose_library(payload)
    assert any("clip 非法" in item for item in problems), f"未拦截非法 clip：{problems[:3]}"


def test_pose_bad_morph_key() -> None:
    payload = load_template()
    payload["poses"][0]["morphs"] = [{"key": "Mouth_Unknown", "weight": 0.5}]
    problems = C.validate_pose_library(payload)
    assert any("key 非法" in item for item in problems), f"未拦截非法形态键：{problems[:3]}"


def test_pose_bad_end_frame() -> None:
    payload = load_template()
    blink = [pose for pose in payload["poses"] if pose["clip"] == "Blink"]
    blink[-1]["frame"] = 15  # 应为 16（0.625s × 24fps + 1）
    problems = C.validate_pose_library(payload)
    assert any("末帧应为" in item for item in problems), f"未拦截末帧错位：{problems[:3]}"


def test_pose_normalize() -> None:
    library = C.normalize_pose_library(load_template())
    eq(len(library), len(C.CLIP_NAMES), "clip 段数")
    eq(sum(len(items) for items in library.values()), 48, "关键姿势总数")
    for clip, items in library.items():
        frames = [item["frame"] for item in items]
        eq(frames, sorted(frames), f"{clip} 帧号升序")
        for item in items:
            for key, weight in item["morphs"].items():
                assert 0.0 <= weight <= 1.0, f"{clip}/{key} 权重越界 {weight}"
                assert key in C.MORPH_KEYS_REQUIRED or key in C.MORPH_KEYS_OPTIONAL, f"未登记键 {key}"
            assert item["easing"] in C.POSE_EASINGS, f"{clip} 缓动非法 {item['easing']}"


# ---------------------------------------------------------------------------
# 3. 形态键形变函数注册表
# ---------------------------------------------------------------------------


def test_sculptor_registry() -> None:
    missing = [key for key in C.MORPH_KEYS_REQUIRED if key not in M.MORPH_SCULPTORS]
    eq(missing, [], "必需键形变函数缺失")
    for key, func in M.MORPH_SCULPTORS.items():
        assert callable(func), f"{key} 不是可调用对象"
    # 无 Blender 对象时也必须安全返回 False，而不是抛错
    eq(M.MORPH_SCULPTORS["Mouth_Open"](None, None), False, "空对象容错")


# ---------------------------------------------------------------------------
# 4. 运行时多键混合器
# ---------------------------------------------------------------------------


class FakeBlock:
    """模拟 ShapeKey：只需要 .value 语义。"""

    def __init__(self) -> None:
        self.value = 0.0


def test_morph_blend() -> None:
    blocks = {"A": FakeBlock(), "B": FakeBlock()}
    blend = M.MorphBlend(blocks, tau=0.05, threshold=0.001, total_max=1.0)
    eq(blend.set("A", 5.0), True, "已登记键可写")
    eq(blend.targets["A"], 1.0, "越界应夹到 1.0")
    eq(blend.set("Nope", 1.0), False, "未登记键应忽略")
    eq(blend.blend({"B": "0.6", "Nope": 0.2}), ["Nope"], "blend 返回被忽略键")
    # 总权重 A=1 + B=0.6 = 1.6 > total_max=1 → 等比缩放
    for _ in range(400):
        blend.update(1 / 60)
    assert abs(blocks["A"].value - 0.625) < 1e-3, f"缩放后 A 期望 0.625，实际 {blocks['A'].value}"
    assert abs(blocks["B"].value - 0.375) < 1e-3, f"缩放后 B 期望 0.375，实际 {blocks['B'].value}"
    # 帧率无关性：30fps 与 120fps 在同一物理时长后应一致
    blend.reset()
    blend.set("A", 0.8)
    for _ in range(30):
        blend.update(1 / 30)
    low = blocks["A"].value
    blend.reset()
    blend.set("A", 0.8)
    for _ in range(120):
        blend.update(1 / 120)
    high = blocks["A"].value
    assert abs(low - high) < 5e-3, f"帧率无关性失败 {low:.4f} vs {high:.4f}"
    blend.reset()
    eq(blocks["A"].value, 0.0, "reset 应把权重写回 0")
    eq(blend.snapshot(), {}, "reset 后快照为空")


# ---------------------------------------------------------------------------
# 入口
# ---------------------------------------------------------------------------


def main() -> int:
    print("== P2 工具链自测 ==")
    case("clamp_weight 边界约束", test_clamp_weight)
    case("smoothstep 平滑插值", test_smoothstep)
    case("混合总量约束", test_normalize_total)
    case("姿势表校验（正例）", test_pose_valid)
    case("姿势表校验（非法 clip）", test_pose_bad_clip)
    case("姿势表校验（非法形态键）", test_pose_bad_morph_key)
    case("姿势表校验（末帧错位）", test_pose_bad_end_frame)
    case("姿势表归一化", test_pose_normalize)
    case("形变函数注册表", test_sculptor_registry)
    case("多键混合器", test_morph_blend)
    if FAILURES:
        print(f"\nTESTS FAILED {len(FAILURES)} 项：")
        for item in FAILURES:
            print("  - " + item)
        return 1
    print("\nTESTS PASSED 10/10")
    return 0


if __name__ == "__main__":
    sys.exit(main())