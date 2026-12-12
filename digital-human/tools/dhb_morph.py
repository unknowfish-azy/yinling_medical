"""P2 形态键形变库：多键权重混合 + 平滑插值 + 边界约束 + ARKit 派生。

设计目标（对应 P2 交付物 1）
--------------------------
1. **可直接集成**：导出 `MORPH_SCULPTORS`（与 `42_anim_avaturn.py` 约定的
   `(obj, shape_key_block) -> bool` 签名一致）与 `MorphBlend`（运行时多键混合器）。
2. **优先复用已有形变**：avaturn 资产自带 187 个 ARKit 表情通道
   （`mouthOpen / jawOpen / mouthSmileLeft / eyeBlinkLeft / browDownLeft / viseme_* …`），
   因此 12 个运行时键不重新雕刻，而是按 `ARKIT_RECIPES` 做**加权混合派生**：
   `key = Basis + Σ(w_i × (ARKit_i − Basis))`，结果与专业表情资产一致且可复现。
3. **几何无关兜底**：资产没有 ARKit 通道时，退回「头部包围盒 + 区域椭球遮罩」的程序化形变，
   换发型/微调模型都无需改代码。
4. **性能**：基础坐标、源键增量、区域遮罩均按对象缓存；单次形变走
   `foreach_get/foreach_set` 批量读写（numpy 路径），面部网格毫秒级完成；
   同一形态键重复调用不会重算遮罩。
5. **健壮**：无形态键、网格为空、对象非网格、键缺失、数据块被释放等异常一律只记日志并返回
   False，绝不把整条导出流程带崩。

坐标约定：avaturn 资产导入 Blender 后面朝 -Y、头顶 +Z、人物左手边 +X
（`blender_render_b.py` 实测）。所有程序化位移以「头部高度 H」为比例，与模型绝对尺寸解耦。

运行时对齐：`animationController.setExpression()/setMouthOpen()/setBlink()` 写的是
`mesh.morphTargetInfluences`，与 Blender 形态键 `value` 语义一致（0~1 线性叠加）；
`MorphBlend` 即该语义的 Blender 侧等价实现，供离线渲染预览与自动化验收复用。
"""

from __future__ import annotations

import math
from dataclasses import dataclass
from typing import Any, Callable, Mapping

import bpy  # noqa: F401  （仅在 Blender 内可导入，py_compile 不受影响）
from mathutils import Vector

try:  # Blender 自带 numpy；缺失时退回纯 Python，功能一致、速度约慢 10 倍
    import numpy as np
except Exception:  # pragma: no cover - 仅在极简环境触发
    np = None

LOG = __import__("logging").getLogger("dhb.morph")

# ---------------------------------------------------------------------------
# 0. 常量与配方表
# ---------------------------------------------------------------------------

# 权重硬边界：形态键权重必须落在 [0,1]，越界一律夹取（负权重会把网格拉反）
WEIGHT_MIN = 0.0
WEIGHT_MAX = 1.0
# 多键混合总权重上限：多个表情叠加超过该值则等比缩放，避免「脸被拉爆」
BLEND_TOTAL_MAX = 2.0
# 判定「源键是否有形变」的阈值（米制，1e-6 ≈ 1 微米）
DELTA_EPSILON = 1e-6

# [对接点 B-MORPH-3] 运行时必需键 ← ARKit 源键的混合配方（权重之和可 >1，按增量叠加）
# 依据：ARKit 52 blendshape 标准语义与 animationController.EXPRESSION_MORPH 的表意对齐
ARKIT_RECIPES: dict[str, tuple[tuple[str, float], ...]] = {
    # 口型：张合由 mouthOpen 主导，jawOpen 补下颌下沉
    "Mouth_Open": (("mouthOpen", 1.0), ("jawOpen", 0.35)),
    "Jaw_Open": (("jawOpen", 1.0),),
    # 横向展开 + 轻微上扬，对应「咧嘴说话」
    "Mouth_Wide": (
        ("mouthStretchLeft", 0.5),
        ("mouthStretchRight", 0.5),
        ("mouthSmileLeft", 0.25),
        ("mouthSmileRight", 0.25),
    ),
    # 圆唇：funnel 为主、pucker 收拢
    "Mouth_O": (("mouthFunnel", 0.8), ("mouthPucker", 0.35)),
    "Mouth_Close": (("mouthClose", 1.0), ("mouthRollLower", 0.2)),
    # 微笑：嘴角 + 颧骨上提（与 Cheek_Raise 分层，避免重复抬升）
    "Smile": (
        ("mouthSmileLeft", 0.6),
        ("mouthSmileRight", 0.6),
        ("cheekSquintLeft", 0.3),
        ("cheekSquintRight", 0.3),
    ),
    "Cheek_Raise": (
        ("cheekSquintLeft", 0.5),
        ("cheekSquintRight", 0.5),
        ("cheekPuff", 0.15),
    ),
    # 眨眼：左右眼睑各 0.5 + eyesClosed 兜底（部分网格只有 eyesClosed）
    "Blink_Both": (("eyeBlinkLeft", 0.5), ("eyeBlinkRight", 0.5), ("eyesClosed", 0.3)),
    "Blink_L": (("eyeBlinkLeft", 1.0),),
    "Blink_R": (("eyeBlinkRight", 1.0),),
    "Brow_Raise_L": (("browOuterUpLeft", 0.7), ("browInnerUp", 0.4)),
    "Brow_Raise_R": (("browOuterUpRight", 0.7), ("browInnerUp", 0.4)),
    "Brow_Frown": (("browDownLeft", 0.5), ("browDownRight", 0.5)),
}

# 可选增强键（未进必需清单，但资产若支持则一并派生，便于 wink / 视线控制）
ARKIT_RECIPES_OPTIONAL: dict[str, tuple[tuple[str, float], ...]] = {
    "Eye_Look_In": (("eyeLookInLeft", 0.5), ("eyeLookInRight", 0.5)),
    "Eye_Look_Out": (("eyeLookOutLeft", 0.5), ("eyeLookOutRight", 0.5)),
}

# 程序化兜底配方：key → [(区域名, 方向, 幅度比例)]，幅度单位为「头部高度 H」
# 方向分量含义：x 左右（+X 为人物左侧）、y 前后（-Y 为朝前）、z 上下
PROCEDURAL_PARAMS: dict[str, tuple[tuple[str, tuple[float, float, float], float], ...]] = {
    "Mouth_Open": (("mouth", (0.0, 0.15, -1.0), 0.050),),
    "Jaw_Open": (("jaw", (0.0, 0.10, -1.0), 0.060),),
    "Mouth_Wide": (("mouth", (1.0, 0.0, 0.0), 0.040),),
    "Mouth_O": (("mouth", (-1.0, -0.55, 0.0), 0.030),),
    "Mouth_Close": (("mouth", (0.0, 0.0, 0.60), 0.020),),
    "Smile": (("mouth_corner", (1.0, 0.0, 0.90), 0.040),),
    "Cheek_Raise": (("cheek", (0.0, 0.0, 1.0), 0.030),),
    "Blink_Both": (("eye_both", (0.0, 0.20, -1.0), 0.022),),
    "Blink_L": (("eye_left", (0.0, 0.20, -1.0), 0.022),),
    "Blink_R": (("eye_right", (0.0, 0.20, -1.0), 0.022),),
    "Brow_Raise_L": (("brow_left", (0.0, -0.30, 1.0), 0.030),),
    "Brow_Raise_R": (("brow_right", (0.0, -0.30, 1.0), 0.030),),
    "Brow_Frown": (("brow_both", (-1.0, -0.20, -1.0), 0.024),),
}


# ---------------------------------------------------------------------------
# 1. 数值工具（边界约束 / 平滑插值）
# ---------------------------------------------------------------------------


def clamp_weight(value: Any) -> float:
    """边界约束：非数值 / NaN / ±inf / 越界统一收敛到 [0,1]。

    参数
    ----
    value: 任意输入（JS 侧可能是 number / string / undefined，这里统一兜住）。

    返回
    ----
    float，落在 [WEIGHT_MIN, WEIGHT_MAX]。
    """
    try:
        numeric = float(value)
    except (TypeError, ValueError):
        return 0.0
    if math.isnan(numeric) or math.isinf(numeric):
        return 0.0
    return max(WEIGHT_MIN, min(WEIGHT_MAX, numeric))


def smoothstep(edge0: float, edge1: float, value: float) -> float:
    """三次平滑插值：用于区域衰减与帧间过渡，避免线性插值的折线感。

    参数
    ----
    edge0, edge1: 过渡区间；edge1 <= edge0 时退化为阶跃。
    value: 输入值。
    """
    if edge1 <= edge0:
        return 0.0 if value < edge0 else 1.0
    t = (value - edge0) / (edge1 - edge0)
    t = max(0.0, min(1.0, t))
    return t * t * (3.0 - 2.0 * t)


def _normalize_total(weights: Mapping[str, float], total_max: float) -> dict[str, float]:
    """多键混合的总量约束：总和超过上限时等比缩放，保持各键相对比例不变。"""
    total = sum(weights.values())
    if total <= total_max or total <= 0:
        return dict(weights)
    scale = total_max / total
    return {key: value * scale for key, value in weights.items()}


def _flatten(points: Any) -> list[float]:
    """(N,3) numpy 或 list → 一维 float 列表（foreach_set 的通用入参）。"""
    if np is not None and isinstance(points, np.ndarray):
        return points.reshape(-1).astype(np.float32).tolist()
    return [component for point in points for component in point]


def _read_coords(block: Any) -> Any:
    """批量读取形态键坐标：numpy 返回 (N,3) float64，否则返回 list[list[float]]。

    用 foreach_get 一次性拷出，比逐点访问 `block.data[i].co` 快 1~2 个数量级。
    """
    total = len(block.data)
    if np is not None:
        flat = np.empty(total * 3, dtype=np.float32)
        block.data.foreach_get("co", flat)
        return flat.reshape(total, 3).astype(np.float64)
    flat = [0.0] * (total * 3)
    block.data.foreach_get("co", flat)
    return [[flat[i * 3], flat[i * 3 + 1], flat[i * 3 + 2]] for i in range(total)]


def _max_abs(points: Any) -> float:
    """最大绝对值（用于判定形变是否为零位移）。"""
    if np is not None and isinstance(points, np.ndarray):
        return float(np.abs(points).max()) if points.size else 0.0
    return max((abs(value) for point in points for value in point), default=0.0)


# ---------------------------------------------------------------------------
# 2. 头部参考系与区域遮罩（程序化兜底用）
# ---------------------------------------------------------------------------


@dataclass(frozen=True)
class HeadFrame:
    """头部参考系（网格局部空间），由 Head 顶点组包围盒推导。"""

    center: Vector
    width: float
    height: float
    depth: float
    front_y: float

    @property
    def half_width(self) -> float:
        return max(self.width * 0.5, 1e-4)


@dataclass(frozen=True)
class Region:
    """椭球区域：center + 三轴半径，按归一化距离做平滑衰减。"""

    name: str
    center: Vector
    radii: Vector
    inner: float = 0.35  # 核心区（权重=1）占半径的比例

    def weight_at(self, x: float, y: float, z: float) -> float:
        """单点权重（纯 Python 路径）。"""
        dx = (x - self.center.x) / max(self.radii.x, 1e-5)
        dy = (y - self.center.y) / max(self.radii.y, 1e-5)
        dz = (z - self.center.z) / max(self.radii.z, 1e-5)
        dist = math.sqrt(dx * dx + dy * dy + dz * dz)
        out = 1.0 - max(0.0, min(1.0, (dist - self.inner) / max(1e-5, 1.0 - self.inner)))
        return out * out * (3.0 - 2.0 * out)

    def mask(self, coords: Any) -> Any:
        """批量权重（numpy 路径）：核心区=1，边界平滑衰减到 0。"""
        dx = (coords[:, 0] - self.center.x) / max(self.radii.x, 1e-5)
        dy = (coords[:, 1] - self.center.y) / max(self.radii.y, 1e-5)
        dz = (coords[:, 2] - self.center.z) / max(self.radii.z, 1e-5)
        dist = np.sqrt(dx * dx + dy * dy + dz * dz)
        out = 1.0 - np.clip((dist - self.inner) / max(1e-5, 1.0 - self.inner), 0.0, 1.0)
        return out * out * (3.0 - 2.0 * out)


class MorphDeformer:
    """单个网格的形态键形变器：ARKit 派生优先，程序化兜底，全程缓存。"""

    def __init__(self, obj: Any) -> None:
        if obj is None or obj.type != "MESH":
            raise TypeError("MorphDeformer 只接受网格对象")
        self.obj = obj
        self.mesh = obj.data
        if not self.mesh.shape_keys:
            raise ValueError(f"{obj.name} 没有形态键，请先调用 MorphAuthor.create_keys()")
        self.frame: HeadFrame | None = None
        self.modes: dict[str, str] = {}          # key → arkit / procedural / skip
        self.source_used: dict[str, int] = {}    # key → 实际命中的源键数量
        self._basis: Any = None
        self._deltas: dict[str, Any] = {}        # 源键名 → 增量坐标
        self._regions: dict[str, Region] = {}
        self._masks: dict[str, Any] = {}
        self.has_arkit = any(
            name in self.mesh.shape_keys.key_blocks
            for recipe in list(ARKIT_RECIPES.values()) + list(ARKIT_RECIPES_OPTIONAL.values())
            for name, _ in recipe
        )

    # -- 预处理 -----------------------------------------------------------

    def prepare(self) -> "MorphDeformer":
        """读取基础坐标、推导头部参考系（幂等，重复调用直接返回）。"""
        if self._basis is not None:
            return self
        basis = self.mesh.shape_keys.key_blocks.get("Basis")
        if basis is None:
            raise ValueError(f"{self.obj.name} 缺少 Basis 形态键")
        self._basis = _read_coords(basis)
        self.frame = self._resolve_frame()
        LOG.debug(
            "%s 就绪：顶点 %d，头高 %.4f，头宽 %.4f，ARKit=%s",
            self.obj.name,
            len(basis.data),
            self.frame.height,
            self.frame.width,
            self.has_arkit,
        )
        return self

    def _resolve_frame(self) -> HeadFrame:
        """用 Head 顶点组（权重 ≥0.5）的包围盒推导头部参考系。"""
        assert self._basis is not None
        group = self.obj.vertex_groups.get("Head") or self.obj.vertex_groups.get("head")
        if group is not None:
            group_index = group.index
            indices = [
                vertex.index
                for vertex in self.mesh.vertices
                if any(entry.group == group_index and entry.weight >= 0.5 for entry in vertex.groups)
            ]
        else:
            indices = []
        if not indices:
            indices = list(range(len(self.mesh.vertices)))
        if np is not None:
            subset = self._basis[indices]
            min_c = subset.min(axis=0)
            max_c = subset.max(axis=0)
        else:
            rows = [self._basis[index] for index in indices]
            min_c = [min(row[axis] for row in rows) for axis in range(3)]
            max_c = [max(row[axis] for row in rows) for axis in range(3)]
        width = float(max_c[0] - min_c[0])
        height = float(max_c[2] - min_c[2])
        depth = float(max_c[1] - min_c[1])
        center = Vector(
            (
                (float(max_c[0]) + float(min_c[0])) * 0.5,
                (float(max_c[1]) + float(min_c[1])) * 0.5,
                (float(max_c[2]) + float(min_c[2])) * 0.5,
            )
        )
        # avaturn 面朝 -Y，包围盒最小 y 即面部前平面
        return HeadFrame(
            center=center,
            width=width,
            height=max(height, 1e-3),
            depth=depth,
            front_y=float(min_c[1]),
        )

    def region(self, name: str) -> Region:
        """按名称取区域（首次计算后缓存）。"""
        cached = self._regions.get(name)
        if cached is not None:
            return cached
        assert self.frame is not None
        frame = self.frame
        cx, _, cz = frame.center
        fy = frame.front_y + frame.depth * 0.12   # 略向面部内侧，覆盖唇/眼睑表面
        hw = frame.half_width
        face_y = frame.depth * 0.16 + 1e-4
        eye_z = cz - frame.height * 0.10
        mouth_z = cz - frame.height * 0.28
        brow_z = cz + frame.height * 0.16
        spec: dict[str, Region] = {
            "mouth": Region("mouth", Vector((cx, fy, mouth_z)), Vector((hw * 0.34, face_y, frame.height * 0.10))),
            "mouth_corner": Region(
                "mouth_corner", Vector((cx, fy, mouth_z)), Vector((hw * 0.62, face_y, frame.height * 0.12)), inner=0.55
            ),
            "jaw": Region(
                "jaw", Vector((cx, fy, mouth_z - frame.height * 0.10)), Vector((hw * 0.62, face_y, frame.height * 0.22))
            ),
            "cheek": Region(
                "cheek", Vector((cx, fy, mouth_z + frame.height * 0.10)), Vector((hw * 0.72, face_y, frame.height * 0.16)), inner=0.5
            ),
            "eye_both": Region("eye_both", Vector((cx, fy, eye_z)), Vector((hw * 0.72, face_y, frame.height * 0.075))),
            "eye_left": Region(
                "eye_left", Vector((cx + hw * 0.34, fy, eye_z)), Vector((hw * 0.30, face_y, frame.height * 0.070))
            ),
            "eye_right": Region(
                "eye_right", Vector((cx - hw * 0.34, fy, eye_z)), Vector((hw * 0.30, face_y, frame.height * 0.070))
            ),
            "brow_left": Region(
                "brow_left", Vector((cx + hw * 0.34, fy, brow_z)), Vector((hw * 0.34, face_y, frame.height * 0.075))
            ),
            "brow_right": Region(
                "brow_right", Vector((cx - hw * 0.34, fy, brow_z)), Vector((hw * 0.34, face_y, frame.height * 0.075))
            ),
            "brow_both": Region(
                "brow_both", Vector((cx, fy, brow_z)), Vector((hw * 0.62, face_y, frame.height * 0.085))
            ),
        }
        region = spec[name]
        self._regions[name] = region
        return region

    def mask(self, region_name: str) -> Any:
        """区域遮罩缓存（仅 numpy 路径；纯 Python 路径按点计算）。"""
        cached = self._masks.get(region_name)
        if cached is None:
            assert self._basis is not None
            cached = self.region(region_name).mask(self._basis)
            self._masks[region_name] = cached
        return cached

    # -- ARKit 派生 -------------------------------------------------------

    def source_delta(self, name: str) -> Any:
        """取某个 ARKit 源键相对 Basis 的增量；键缺失或无位移时返回 None。"""
        if name in self._deltas:
            return self._deltas[name]
        shape_keys = self.mesh.shape_keys
        block = shape_keys.key_blocks.get(name) if shape_keys else None
        delta = None
        if block is not None:
            coords = _read_coords(block)
            if np is not None:
                assert isinstance(coords, np.ndarray) and isinstance(self._basis, np.ndarray)
                delta = coords - self._basis
            else:
                delta = [
                    [coords[i][axis] - self._basis[i][axis] for axis in range(3)]
                    for i in range(len(coords))
                ]
            if _max_abs(delta) <= DELTA_EPSILON:
                delta = None
        self._deltas[name] = delta
        return delta

    def _arkit_delta(self, key: str) -> tuple[Any, int]:
        """按配方混合出目标增量，返回 (增量, 命中的源键数)。"""
        recipe = ARKIT_RECIPES.get(key) or ARKIT_RECIPES_OPTIONAL.get(key) or ()
        used = 0
        total = None
        for name, weight in recipe:
            delta = self.source_delta(name)
            if delta is None:
                continue
            used += 1
            if np is not None:
                total = delta * weight if total is None else total + delta * weight
            elif total is None:
                total = [[value * weight for value in point] for point in delta]
            else:
                total = [
                    [total[i][axis] + delta[i][axis] * weight for axis in range(3)]
                    for i in range(len(delta))
                ]
        return total, used

    # -- 程序化兜底 -------------------------------------------------------

    def _procedural_delta(self, key: str) -> Any:
        """按区域椭球遮罩 + 头高比例生成位移（无 ARKit 通道时使用）。"""
        params = PROCEDURAL_PARAMS.get(key)
        if not params:
            return None
        assert self.frame is not None and self._basis is not None
        height = self.frame.height
        cx = self.frame.center.x
        if np is not None:
            offset = np.zeros_like(self._basis)
            for region_name, direction, ratio in params:
                weight = self.mask(region_name)
                magnitude = ratio * height
                side = np.sign(self._basis[:, 0] - cx)
                side[side == 0] = 1.0
                offset[:, 0] += weight * magnitude * direction[0] * side
                offset[:, 1] += weight * magnitude * direction[1]
                offset[:, 2] += weight * magnitude * direction[2]
            return offset
        offset = [[0.0, 0.0, 0.0] for _ in range(len(self._basis))]
        for region_name, direction, ratio in params:
            region = self.region(region_name)
            magnitude = ratio * height
            for index, point in enumerate(self._basis):
                weight = region.weight_at(point[0], point[1], point[2])
                if weight <= 0.0:
                    continue
                side = 1.0 if point[0] >= cx else -1.0
                offset[index][0] += weight * magnitude * direction[0] * side
                offset[index][1] += weight * magnitude * direction[1]
                offset[index][2] += weight * magnitude * direction[2]
        return offset

    # -- 对外写点 ---------------------------------------------------------

    def _write(self, block: Any, delta: Any) -> None:
        """把 Basis + delta 一次性写回形态键（批量接口，避免逐点 .co 赋值）。"""
        if np is not None:
            assert isinstance(delta, np.ndarray) and isinstance(self._basis, np.ndarray)
            target = self._basis + delta
        else:
            target = [
                [self._basis[i][axis] + delta[i][axis] for axis in range(3)]
                for i in range(len(delta))
            ]
        block.data.foreach_set("co", _flatten(target))
        block.data.update()

    def sculpt(self, key: str, block: Any) -> bool:
        """把某个形态键写成「Basis + 混合增量」，返回是否真正写入。

        参数
        ----
        key: 运行时形态键名（如 `Mouth_Open`）。
        block: 该网格上对应的 `ShapeKey` 数据块。

        返回
        ----
        True 表示该网格参与此键的形变；False 表示不参与（缺源键且非兜底场景）或发生异常。
        """
        try:
            self.prepare()
            delta, used = self._arkit_delta(key)
            if used:
                assert delta is not None
                self._write(block, delta)
                self.modes[key] = "arkit"
                self.source_used[key] = used
                return True
            if not self.has_arkit:  # 资产完全没有表情通道 → 程序化兜底
                delta = self._procedural_delta(key)
                if delta is not None and _max_abs(delta) > DELTA_EPSILON:
                    self._write(block, delta)
                    self.modes[key] = "procedural"
                    self.source_used[key] = 0
                    return True
            self.modes.setdefault(key, "skip")
            return False
        except Exception as error:  # 单键失败不影响其它键与导出流程
            LOG.error("形态键 %s 形变失败（%s）：%s", key, self.obj.name, error)
            self.modes[key] = "error"
            return False


# ---------------------------------------------------------------------------
# 3. 运行时多键混合器（与 animationController 形态键层同语义）
# ---------------------------------------------------------------------------


class MorphBlend:
    """多形态键权重混合：目标权重 → 边界约束 → 指数平滑插值 → 批量写入。

    参数
    ----
    blocks: {形态键名: ShapeKey}，通常由 `MorphBlend.from_object(obj)` 构建。
    tau: 平滑时间常数（秒）；0.08 ≈ 120ms 收敛到 63%，肉眼无跳变。
    threshold: 吸附阈值；|目标−当前| 小于该值时直接对齐，避免无意义刷新。
    total_max: 多键叠加总权重上限，超过则等比缩放。
    """

    def __init__(
        self,
        blocks: Mapping[str, Any],
        *,
        tau: float = 0.08,
        threshold: float = 0.002,
        total_max: float = BLEND_TOTAL_MAX,
    ) -> None:
        self.blocks = dict(blocks)
        self.tau = max(1e-3, tau)
        self.threshold = max(0.0, threshold)
        self.total_max = max(1.0, total_max)
        self.targets: dict[str, float] = {}
        self.values: dict[str, float] = {}

    @classmethod
    def from_object(cls, obj: Any, **options: Any) -> "MorphBlend":
        """按对象上的形态键（排除 Basis）构建混合器。"""
        shape_keys = obj.data.shape_keys if obj and obj.type == "MESH" else None
        blocks = {}
        if shape_keys:
            blocks = {block.name: block for block in shape_keys.key_blocks if block.name != "Basis"}
        return cls(blocks, **options)

    def set(self, key: str, value: Any) -> bool:
        """设置单键目标权重；未登记的键返回 False（与 JS 侧静默忽略一致）。"""
        if key not in self.blocks:
            return False
        self.targets[key] = clamp_weight(value)
        return True

    def blend(self, mapping: Mapping[str, Any]) -> list[str]:
        """批量设置，返回被忽略的键名（便于上层记日志，而不是静默丢数据）。"""
        return [key for key, value in mapping.items() if not self.set(key, value)]

    def update(self, dt: float = 1 / 60) -> dict[str, float]:
        """推进一帧插值，返回当前权重快照。

        帧率无关：step = 1 − e^(−dt/τ)，60fps 与 30fps 下收敛时间一致。
        """
        targets = _normalize_total(self.targets, self.total_max)
        step = 1.0 - math.exp(-max(0.0, dt) / self.tau)
        for key, target in targets.items():
            current = self.values.get(key, 0.0)
            value = current + (target - current) * step
            if abs(target - value) < self.threshold:
                value = target
            self.values[key] = value
            block = self.blocks.get(key)
            if block is not None:
                try:
                    block.value = clamp_weight(value)
                except (ReferenceError, RuntimeError) as error:  # 数据块被释放
                    LOG.warning("形态键 %s 写入失败：%s", key, error)
        return dict(self.values)

    def snapshot(self) -> dict[str, float]:
        """当前权重快照（不推进插值）。"""
        return dict(self.values)

    def reset(self, *, apply: bool = True) -> None:
        """清空目标与当前值；apply=True 时把权重写回 0（避免残留表情）。"""
        self.targets.clear()
        self.values.clear()
        if not apply:
            return
        for key, block in self.blocks.items():
            try:
                block.value = 0.0
            except (ReferenceError, RuntimeError):
                LOG.warning("形态键 %s 复位失败", key)


# ---------------------------------------------------------------------------
# 4. 与 42_anim_avaturn.py 对接：对象 → 形变器缓存，签名 (obj, block) -> bool
# ---------------------------------------------------------------------------

_DEFORMERS: dict[int, "MorphDeformer"] = {}


def get_deformer(obj: Any) -> "MorphDeformer":
    """取（或创建）对象对应的形变器；失败时抛错，由调用方捕获。"""
    key = obj.as_pointer()
    deformer = _DEFORMERS.get(key)
    if deformer is None:
        deformer = MorphDeformer(obj)
        _DEFORMERS[key] = deformer
    return deformer


def make_sculptor(key: str) -> Callable[[Any, Any], bool]:
    """生成单个形态键的形变函数（供 MORPH_SCULPTORS 表使用）。"""

    def _sculpt(obj: Any, block: Any) -> bool:
        try:
            return get_deformer(obj).sculpt(key, block)
        except Exception as error:  # 预处理失败也只记日志
            LOG.error("形态键 %s 预处理失败（%s）：%s", key, getattr(obj, "name", "?"), error)
            return False

    _sculpt.__name__ = f"sculpt_{key}"
    return _sculpt


# 42_anim_avaturn.py 直接 `from dhb_morph import MORPH_SCULPTORS`
MORPH_SCULPTORS: dict[str, Callable[[Any, Any], bool]] = {
    key: make_sculptor(key) for key in list(ARKIT_RECIPES) + list(ARKIT_RECIPES_OPTIONAL)
}


def mode_report() -> dict[str, dict[str, int]]:
    """汇总每个键的形变来源（arkit / procedural / skip / error 计数），供日志与 manifest。"""
    report: dict[str, dict[str, int]] = {}
    for deformer in _DEFORMERS.values():
        for key, mode in deformer.modes.items():
            report.setdefault(key, {}).setdefault(mode, 0)
            report[key][mode] += 1
    return report


def release_cache() -> None:
    """导出/切模型后释放缓存，避免持有已删除对象。"""
    _DEFORMERS.clear()