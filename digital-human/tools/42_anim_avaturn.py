"""P2 · 方案 B 表情形态键与动画片段制作（Blender 脚本骨架 + 可直接运行的接线实现）。

职责边界（P2 = 在 P1 已通过体检的骨架上补「表情通道 + 动作片段」）
--------------------------------------------------------------
1. 形态键：为头部相关网格创建 12 个必需形态键（与 animationController.EXPRESSION_MORPH 对齐），
   并校验「权重 0→1 拉满无破面」；
2. 动画片段：按冻结的 10 段 clip 创建 Action（名称/时长/循环属性来自 dhb_common.CLIP_SPECS），
   循环段自动做首末帧闭合，一次性段自动 clamp 到末帧；
3. 语义姿势注入：按 POSE_KEYS（rigController.POSE_AXES 同名键）驱动骨骼，
   把「美术关键姿势表」与「骨骼、轴向、符号」解耦，姿势数据只填表不改代码；
4. manifest 补全：把 clips / morphKeys / stats 写回 P1 生成的 manifest；
5. 契约校验：对照 AnimationControllerBridge 检查 clip 名、时长、形态键名是否与运行时一致；
6. 导出：`export_animations=True, export_morph=True`，导出 `guardian-b.glb`。

依赖说明
--------
- 上游产物（P1）：`digital-human/out/solution-b-rig/guardian-b.glb` + `guardian-b.manifest.json`
  未找到时自动回退到源资产 `avaturn.glb`（并打警告，manifest 由 P2 全量生成）。
- 运行时契约：`ylysh-web/src/three/guardianTwin/animationController.js`
  （STATE_CLIP / EXPRESSION_MORPH / LOOP_MODES / getPlaybackState 字段）
- 共享常量与工具：`digital-human/tools/dhb_common.py`

与 P1 的代码边界
----------------
| P1（41_bind_avaturn.py） | P2（本文件） |
| --- | --- |
| 骨架/蒙皮可用性 | 表情形态键与动作片段 |
| 权重归一化 | 姿势关键帧与循环闭合 |
| rig/stats 写 manifest | clips/morphKeys 写 manifest |
| 不创建任何 Action / ShapeKey | 不修改权重与网格拓扑 |

运行方式
--------
```
blender --background --python tools/42_anim_avaturn.py -- ^
    --phase p2 --model "digital-human\\out\\solution-b-rig\\guardian-b.glb" ^
    --out "digital-human\\out\\solution-b-rig"
```
"""

from __future__ import annotations

import json
import shutil
import sys
from dataclasses import dataclass
from pathlib import Path
from typing import Any

import bpy
from bpy.props import BoolProperty, EnumProperty, FloatProperty, IntProperty, PointerProperty, StringProperty
from bpy.types import Operator, PropertyGroup

# Blender 以 --python 运行脚本时不会把脚本目录加入 sys.path，这里显式补上。
_TOOLS_DIR = str(Path(__file__).resolve().parent)
if _TOOLS_DIR not in sys.path:
    sys.path.insert(0, _TOOLS_DIR)

from dhb_common import (
    CLIP_NAMES,
    CLIP_SPECS,
    DEFAULT_MODEL,
    DEFAULT_OUT_DIR,
    LOOP_MODE_NAMES,
    MORPH_KEYS_OPTIONAL,
    MORPH_KEYS_REQUIRED,
    PLAYBACK_FIELDS,
    PUBLISH_DIR,
    STATE_CLIP,
    ClipSpec,
    clear_pose,
    export_glb,
    import_asset,
    iter_armatures,
    iter_skinned_meshes,
    LOG,
    mesh_objects,
    normalize_pose_library,
    parse_cli,
    reset_scene,
    validate_pose_library,
    write_json,
)

# 形态键形变实现（交付物 1）：ARKit 混合派生 + 程序化兜底，签名 (obj, block) -> bool
from dhb_morph import MORPH_SCULPTORS, mode_report as morph_mode_report, release_cache as release_morph_cache

PHASE = "p2"
FPS = 24
CLIP_ENDPOINT_EPSILON = 1e-4


# ---------------------------------------------------------------------------
# 1. 属性注册
# ---------------------------------------------------------------------------


class DHB_AnimSettings(PropertyGroup):
    """P2 属性面板：与 CLI 参数一一对应。"""

    model_path: StringProperty(
        name="输入模型",
        description="P1 产出的 guardian-b.glb（缺失则回退源资产）",
        subtype="FILE_PATH",
        default=str(DEFAULT_OUT_DIR / "guardian-b.glb"),
    )
    out_dir: StringProperty(name="输出目录", subtype="DIR_PATH", default=str(DEFAULT_OUT_DIR))
    version: StringProperty(name="资产版本", default="1.0.0")
    fps: FloatProperty(name="帧率", default=FPS, min=12.0, max=60.0)
    morph_mode: EnumProperty(
        name="形态键",
        items=[
            ("AUTHOR", "创建/补齐形态键", "按必需清单补齐，已存在则跳过"),
            ("VERIFY", "仅校验", "只校验形态键是否齐全"),
            ("SKIP", "跳过", "仅做动画与导出"),
        ],
        default="AUTHOR",
    )
    pose_library: StringProperty(
        name="姿势表",
        description="标准姿势表 JSON（见 tools/schemas/pose-library.schema.json），留空则用静息姿势",
        subtype="FILE_PATH",
        default="",
    )
    keep_source_morphs: BoolProperty(
        name="保留原始表情通道",
        description="勾选后保留 ARKit 源形态键（体积更大）；默认仅保留 12 个运行时键",
        default=False,
    )
    morph_normals: BoolProperty(
        name="导出形态键法线",
        description="当前阶段关闭（形变数据体积约减半）；待前端通道索引逻辑确认并视觉会签后再开启",
        default=False,
    )
    image_format: EnumProperty(
        name="贴图格式",
        description="AUTO=PNG 存 PNG、JPEG 存 JPEG（不做格式互换，避免体积膨胀或二次损失）",
        items=[
            ("AUTO", "自动（推荐）", "按源格式导出，PNG 保持无损"),
            ("JPEG", "强制 JPEG", "体积最小，但有损，仅用于预览包"),
            ("WEBP", "强制 WebP", "需运行时支持，本项目未启用"),
        ],
        default="AUTO",
    )
    image_quality: IntProperty(
        name="贴图质量",
        description="仅在重编码 JPEG/WebP 时生效；无损场景保持 100",
        default=100,
        min=0,
        max=100,
    )
    render_preview: BoolProperty(name="输出动作对照图", default=False)
    publish: BoolProperty(name="同步到前端 public", default=False)
    dry_run: BoolProperty(name="只校验不导出", default=False)


# ---------------------------------------------------------------------------
# 2. 与 animationController 的契约层
# ---------------------------------------------------------------------------


class AnimationControllerBridge:
    """把 Blender 侧的 Action / ShapeKey 现状，对齐到 `animationController` 的期望。

    标准化调用方法：
    - `to_clip_meta()`     ↔ `getClipMeta()`：`[{name, duration}]`
    - `state_contract()`   ↔ `STATE_CLIP`
    - `morph_contract()`   ↔ `EXPRESSION_MORPH` 反推的必需键
    - `verify(armature)`   ↔ 运行时 10 段 clip + 12 形态键是否齐备
    """

    def state_contract(self) -> dict[str, str]:
        return dict(STATE_CLIP)

    def loop_contract(self) -> tuple[str, ...]:
        return LOOP_MODE_NAMES

    def playback_contract(self) -> tuple[str, ...]:
        return PLAYBACK_FIELDS

    def morph_contract(self) -> tuple[str, ...]:
        return MORPH_KEYS_REQUIRED + MORPH_KEYS_OPTIONAL

    def to_clip_meta(self, armature: Any) -> list[dict[str, Any]]:
        """[对接点 B-ANIM-4] 与 getClipMeta() 同构（时长按帧数 / fps 换算）。"""
        meta: list[dict[str, Any]] = []
        for spec in CLIP_SPECS:
            action = bpy.data.actions.get(spec.name)
            frames = action.frame_range if action else (0.0, 0.0)
            meta.append(
                {
                    "name": spec.name,
                    "frames": [float(frames[0]), float(frames[1])],
                    "duration": round(max(0.0, (frames[1] - frames[0]) / FPS), 3),
                    "expectedDuration": spec.duration,
                    "loop": spec.loop,
                }
            )
        return meta

    def verify(self, armature: Any, meshes: list[Any], fps: float) -> list[str]:
        """返回契约违规列表，空数组表示可交付给运行时。"""
        problems: list[str] = []

        # 1) clip 齐备且时长匹配
        for spec in CLIP_SPECS:
            action = bpy.data.actions.get(spec.name)
            if action is None:
                problems.append(f"缺少动画片段：{spec.name}")
                continue
            duration = (action.frame_range[1] - action.frame_range[0]) / fps
            if abs(duration - spec.duration) > 0.05:
                problems.append(f"{spec.name} 时长 {duration:.2f}s 与契约 {spec.duration}s 不一致")
            if not action.use_fake_user:
                problems.append(f"{spec.name} 未设置 fake_user，重新打开工程后可能丢失")

        # 2) STATE_CLIP 全部可解析
        for state, clip in STATE_CLIP.items():
            if clip not in CLIP_NAMES:
                problems.append(f"状态 {state} 映射到未定义的 clip：{clip}")

        # 3) 形态键齐备
        names = {obj.name for obj in meshes}
        found: set[str] = set()
        for obj in meshes:
            shape_keys = obj.data.shape_keys
            if not shape_keys:
                continue
            found.update(block.name for block in shape_keys.key_blocks)
        missing = [key for key in MORPH_KEYS_REQUIRED if key not in found]
        if missing:
            problems.append(f"网格 {sorted(names)} 缺少形态键：{missing}")
        return problems


# ---------------------------------------------------------------------------
# 3. P2-A 形态键制作
# ---------------------------------------------------------------------------


@dataclass
class MorphResult:
    created: list[str]
    existing: list[str]
    failures: list[str]
    pruned: int = 0


# [对接点 B-MORPH-2] 形态键 → 形变函数表由 dhb_morph 提供：
# - 资产带 ARKit 表情通道时，按 ARKIT_RECIPES 做加权混合派生（12 个运行时键）；
# - 资产无表情通道时，退回「头部包围盒 + 区域椭球遮罩」程序化形变。
# 两种路径共用 `(obj, shape_key_block) -> bool` 签名，本文件无需感知细节。


class MorphAuthor:
    """形态键作者：负责创建、派生与校验 12 个必需表情通道。

    生命周期：`prepare()` → `create_keys()` → `tune_keys()` → `prune_source_keys()` → `verify()`

    实现说明（重要）：
    - `create_keys()` 只创建「零形变」占位键，保证管线、导出与运行时联调可以先跑通；
    - `tune_keys()` 调用 `dhb_morph.MORPH_SCULPTORS`，把每个键写成真实形变：
      avaturn 自带 187 个 ARKit 通道时按配方混合派生（与专业表情资产一致），
      无表情通道时退回程序化区域形变；
    - `prune_source_keys()` 在派生完成后删除不再被运行时引用的 ARKit 源键，
      把形变数据从「187 键 × 6 网格」压到「12 键」，是导出体积的主要优化项；
      需要保留源键供美术继续调形时用 `--keep-source-morphs` 关闭。
    """

    def __init__(self, meshes: list[Any], mode: str = "AUTHOR", prune_sources: bool = True) -> None:
        self.meshes = meshes
        self.mode = mode
        self.prune_sources = prune_sources
        self.result = MorphResult(created=[], existing=[], failures=[])
        self._warned: set[str] = set()

    # 面部相关材质（avaturn 材质命名：Head/Body/Eyes/Teeth/Eyelash），用于锁定形变网格
    FACE_MATERIALS = ("head", "body", "eyes", "teeth", "eyelash")
    # 只要网格自带这些 ARKit 通道，就说明它是面部网格（如 EyeAO_Mesh 命名与材质都不含 head/eye 关键词，
    # 但它承载眨眼/嘴角的环境光遮蔽，漏掉会导致眨眼时眼部 AO 不同步 → 必须纳入形变目标）
    ARKIT_HINTS = ("mouthOpen", "jawOpen", "eyeBlinkLeft", "browDownLeft", "eyesClosed", "viseme_sil")

    def prepare(self) -> list[Any]:
        """形态键目标：面部材质/命名特征任一命中，或自带 ARKit 表情通道的网格。"""
        targets: list[Any] = []
        for obj in self.meshes:
            if not obj.data.vertices:
                continue
            materials = [(slot.material.name if slot.material else "") for slot in obj.material_slots]
            named = any(token in obj.name.lower() for token in ("head", "face", "body"))
            face = any(token in name.lower() for name in materials for token in self.FACE_MATERIALS)
            shape_keys = obj.data.shape_keys
            has_sources = bool(shape_keys) and any(
                hint in shape_keys.key_blocks for hint in self.ARKIT_HINTS
            )
            if named or face or has_sources:
                targets.append(obj)
        if not targets:
            targets = [obj for obj in self.meshes if obj.data.vertices]
        LOG.info("形态键目标网格：%s", [obj.name for obj in targets])
        return targets

    def create_keys(self) -> MorphResult:
        """为每个目标网格补齐必需形态键（零形变占位）。"""
        if self.mode == "SKIP":
            LOG.info("morph_mode=SKIP，跳过形态键")
            return self.result
        for obj in self.prepare():
            self._ensure_basis(obj)
            for key in MORPH_KEYS_REQUIRED:
                if obj.data.shape_keys and key in obj.data.shape_keys.key_blocks:
                    self.result.existing.append(f"{obj.name}/{key}")
                    continue
                if self.mode == "VERIFY":
                    continue
                obj.shape_key_add(name=key, from_mix=False)
                self.result.created.append(f"{obj.name}/{key}")
        LOG.info(
            "形态键：新增 %d、已存在 %d",
            len(self.result.created),
            len(self.result.existing),
        )
        return self.result

    def tune_keys(self) -> None:
        """按形状函数表做真实形变。

        `MORPH_SCULPTORS` 的键为形态键名，值为 `(obj, key_block) -> bool`。
        返回 False 表示该键在当前网格上不参与形变（例如眼睛网格没有口型源键）。
        """
        for obj in self.prepare():
            shape_keys = obj.data.shape_keys
            if not shape_keys:
                continue
            for key, sculptor in MORPH_SCULPTORS.items():
                block = shape_keys.key_blocks.get(key)
                if block is None:
                    continue
                if sculptor(obj, block):
                    LOG.info("形态键形变完成：%s/%s", obj.name, key)
                elif key in MORPH_KEYS_REQUIRED:
                    LOG.debug("形态键跳过：%s/%s", obj.name, key)
        LOG.info("形态键形变来源统计：%s", morph_mode_report())

    def prune_source_keys(self) -> int:
        """删除不再被运行时引用的形态键，返回删除数量。

        保留 `Basis` + 12 个必需键 + 3 个可选键；其余（ARKit 原始通道）全部移除。
        前提是必需的 12 个键已经派生完成，`verify()` 会在本方法之后执行，
        因此误删会导致校验立即失败，不会静默流到导出。
        """
        if not self.prune_sources or self.mode != "AUTHOR":
            return 0
        keep = {"Basis", *MORPH_KEYS_REQUIRED, *MORPH_KEYS_OPTIONAL}
        removed = 0
        for obj in self.prepare():
            shape_keys = obj.data.shape_keys
            if not shape_keys:
                continue
            for block in [b for b in shape_keys.key_blocks if b.name not in keep]:
                obj.shape_key_remove(block)
                removed += 1
        self.result.pruned = removed
        LOG.info("形态键裁剪：移除源通道 %d 个，保留 %s", removed, sorted(keep))
        return removed

    def verify(self) -> list[str]:
        """校验：必需键齐全 + 每个键至少在某个网格上有非零位移。"""
        problems: list[str] = []
        targets = self.prepare()
        if not targets:
            return ["未找到可做形态键的网格"]
        holders: dict[str, int] = {key: 0 for key in MORPH_KEYS_REQUIRED}
        live: dict[str, int] = {key: 0 for key in MORPH_KEYS_REQUIRED}
        for obj in targets:
            shape_keys = obj.data.shape_keys
            names = {block.name for block in shape_keys.key_blocks} if shape_keys else set()
            missing = [key for key in MORPH_KEYS_REQUIRED if key not in names]
            if missing:
                problems.append(f"{obj.name} 缺少形态键 {missing}")
                continue
            if self.mode == "VERIFY":
                continue
            for key in MORPH_KEYS_REQUIRED:
                holders[key] += 1
                if not _is_flat_shift(shape_keys, key):
                    live[key] += 1
        if self.mode != "VERIFY":
            # 同一个键只可能影响部分网格（眨眼在眼网格、口型在头/身网格），
            # 因此判定口径是「该键在所有持有网格上都无位移」才算未实现。
            dead = [key for key in MORPH_KEYS_REQUIRED if holders[key] and not live[key]]
            if dead:
                problems.append(f"形态键无实际形变（未实现）：{dead}")
        for problem in problems:
            LOG.error("形态键校验：%s", problem)
        return problems

    @staticmethod
    def _ensure_basis(obj: Any) -> None:
        if obj.data.shape_keys:
            return
        obj.shape_key_add(name="Basis", from_mix=False)


def _is_flat_shift(shape_keys: Any, key: str) -> bool:
    """判断形态键是否零位移（与 Basis 逐点比较，避免整表遍历太慢用抽样）。"""
    basis = shape_keys.key_blocks.get("Basis")
    block = shape_keys.key_blocks.get(key)
    if basis is None or block is None:
        return True
    total = len(basis.data)
    if total == 0:
        return True
    step = max(1, total // 256)  # 抽样 256 点即可判断是否有形变
    for index in range(0, total, step):
        if (block.data[index].co - basis.data[index].co).length > 1e-5:
            return False
    return True


# ---------------------------------------------------------------------------
# 4. P2-B 动作片段制作
# ---------------------------------------------------------------------------


# 语义姿态 → (骨骼名, 局部轴, 每单位弧度)，与 rigController.POSE_AXES 同名键
# [校准点 B-POSE-1] 轴向与符号需按 avaturn 骨架实测；首次实现后用渲染对照图确认。
POSE_AXES: dict[str, tuple[str, str, float]] = {
    "headYaw": ("Head", "y", 0.5),
    "headPitch": ("Head", "x", 0.35),
    "headRoll": ("Head", "z", 0.25),
    "neckYaw": ("Neck", "y", 0.3),
    "spineBend": ("Spine", "x", 0.18),
    "jawOpen": ("", "", 0.42),          # avaturn 无 jaw 骨 → 走 Mouth_Open 形态键
    "leftArmForward": ("LeftArm", "x", 1.15),
    "rightArmForward": ("RightArm", "x", 1.15),
    "leftElbow": ("LeftForeArm", "x", 1.3),
    "rightElbow": ("RightForeArm", "x", 1.3),
    "leftHandWave": ("LeftHand", "z", 0.5),
    "rightHandWave": ("RightHand", "z", 0.5),
}


@dataclass
class ClipResult:
    built: list[str]
    skipped: list[str]
    problems: list[str]


class ClipAuthor:
    """动作作者：把「关键姿势表」翻译成 Action（骨骼 + 形态键双通道）。

    输入是 `dhb_common.normalize_pose_library()` 拍平后的结构：
    ```json
    {
      "Greet": [
        {"frame": 1,  "pose": {}, "morphs": {}, "threshold": 0.02, "easing": "smoothstep"},
        {"frame": 18, "pose": {"rightArmForward": 0.55, "rightElbow": 0.35},
                      "morphs": {"Smile": 0.35}, "threshold": 0.02, "easing": "easeOut"},
        {"frame": 61, "pose": {}, "morphs": {}, "threshold": 0.02, "easing": "smoothstep"}
      ]
    }
    ```
    空表 = 只生成首末帧的静息姿势（可导出、可联调，但不具动作表意）。
    """

    def __init__(
        self,
        armature: Any,
        fps: float = FPS,
        pose_library: dict[str, Any] | None = None,
        meshes: list[Any] | None = None,
    ) -> None:
        self.armature = armature
        self.fps = fps
        self.pose_library = pose_library or {}
        self.meshes = meshes or []
        self.result = ClipResult(built=[], skipped=[], problems=[])
        # 本片段真正需要打关键帧的形态键（由权重阈值过滤，避免生成恒定零通道）
        self._active_morphs: set[str] = set()

    # -- 生命周期 ---------------------------------------------------------

    def prepare(self) -> None:
        """准备动画数据块：清空旧 Action，避免同名残留导致导出重复。"""
        self.armature.animation_data_create()
        for spec in CLIP_SPECS:
            stale = bpy.data.actions.get(spec.name)
            if stale is not None:
                bpy.data.actions.remove(stale)
        # glTF 导入的骨骼默认是 QUATERNION，不打成 XYZ 的话写 rotation_euler 不会生效
        for pose_bone in self.armature.pose.bones:
            pose_bone.rotation_mode = "XYZ"
        clear_pose(self.armature)
        self.armature.animation_data.action = None
        for obj in self._morph_objects():
            obj.data.shape_keys.animation_data_create()
            obj.data.shape_keys.animation_data.action = None
        # 清理上一轮遗留的 NLA 轨，避免重复压栈导致同名 clip 出现两遍
        for animation_data in self._animation_data_list():
            for track in list(animation_data.nla_tracks):
                animation_data.nla_tracks.remove(track)
        LOG.info("动作准备完成：fps=%s，目标片段 %d 段", self.fps, len(CLIP_SPECS))

    def build_all(self) -> ClipResult:
        for spec in CLIP_SPECS:
            self.build_clip(spec)
        return self.result

    def build_clip(self, spec: ClipSpec) -> Any:
        """创建单个 Action：命名 → 关键帧（骨骼+形态键）→ 循环闭合 → fake_user。"""
        action = bpy.data.actions.new(spec.name)
        action.use_fake_user = True
        self.armature.animation_data.action = action

        keys = self.pose_library.get(spec.name) or self._default_keys(spec)
        if not keys:
            self.result.skipped.append(spec.name)
            return action
        self._active_morphs = self._collect_active_morphs(keys)

        for entry in keys:
            frame = int(entry["frame"])
            bpy.context.scene.frame_set(frame)
            clear_pose(self.armature)
            self.apply_pose(entry.get("pose") or {})
            self.apply_morphs(entry.get("morphs") or {})
            self.keyframe_all(frame)
            self.keyframe_morphs(frame)
            self._set_easing(frame, entry.get("easing"))

        # 循环段：把首帧复制到末帧，消除接缝跳变
        if spec.loop:
            self.close_loop(action, keys)
        # 骨骼动作 + 形态键动作压入同名 NLA 轨，导出时按轨名合并成「一条 clip 含骨骼 + 表情通道」；
        # 直接用 action 名合并无效：Blender 会为 7 个网格的形态键动作强加 .001 后缀。
        self.stack_nla(spec, action, int(keys[0]["frame"]))
        self.result.built.append(spec.name)
        LOG.info(
            "片段完成：%s（%d 帧关键姿势，形态键通道 %d）",
            spec.name,
            len(keys),
            len(self._active_morphs),
        )
        return action

    # -- 姿势注入 ---------------------------------------------------------

    def apply_pose(self, pose: dict[str, float]) -> None:
        """按语义键驱动骨骼；未知键记日志但不阻断（与 rigController 行为一致）。"""
        for key, raw in pose.items():
            bone_name, axis, scale = POSE_AXES.get(key, ("", "", 0.0))
            if not bone_name:
                if key == "jawOpen":
                    LOG.debug("jawOpen 由形态键承担，骨骼层忽略")
                else:
                    LOG.warning("未知姿态参数：%s", key)
                continue
            pose_bone = self.armature.pose.bones.get(bone_name)
            if pose_bone is None:
                LOG.warning("骨架缺少骨骼 %s（姿态键 %s）", bone_name, key)
                continue
            pose_bone.rotation_mode = "XYZ"
            value = max(-1.0, min(1.0, float(raw))) * scale
            index = {"x": 0, "y": 1, "z": 2}[axis]
            euler = list(pose_bone.rotation_euler)
            euler[index] += value
            pose_bone.rotation_euler = euler
        bpy.context.view_layer.update()

    def apply_morphs(self, morphs: dict[str, float]) -> None:
        """写入形态键权重（边界夹取到 [0,1]；缺失键记 debug，不阻断）。"""
        for key, raw in morphs.items():
            weight = max(0.0, min(1.0, float(raw)))
            for obj in self._morph_objects():
                block = obj.data.shape_keys.key_blocks.get(key)
                if block is None:
                    continue
                block.value = weight

    def keyframe_all(self, frame: int) -> None:
        """对全部骨骼打旋转/位移关键帧（导出后即 76+ 通道）。"""
        for pose_bone in self.armature.pose.bones:
            pose_bone.keyframe_insert("rotation_euler", frame=frame)
            pose_bone.keyframe_insert("location", frame=frame)

    def keyframe_morphs(self, frame: int) -> None:
        """对本片段用到的形态键打权重关键帧（导出为 glTF morph 动画通道）。"""
        for key in self._active_morphs:
            for obj in self._morph_objects():
                block = obj.data.shape_keys.key_blocks.get(key)
                if block is None:
                    continue
                block.keyframe_insert("value", frame=frame)

    def close_loop(self, action: Any, keys: list[dict[str, Any]]) -> None:
        """把首帧姿势（骨骼 + 形态键）复制到末帧，并做插值切线平滑。"""
        if len(keys) < 2:
            return
        first = int(keys[0]["frame"])
        last = int(keys[-1]["frame"])
        bpy.context.scene.frame_set(first)
        clear_pose(self.armature)
        self.apply_pose(keys[0].get("pose") or {})
        self.apply_morphs(keys[0].get("morphs") or {})
        self.keyframe_all(last)
        self.keyframe_morphs(last)
        for fcurve in _iter_fcurves(action):
            for point in fcurve.keyframe_points:
                if abs(point.co[0] - last) < CLIP_ENDPOINT_EPSILON:
                    point.interpolation = "BEZIER"
                    point.handle_left_type = "AUTO_CLAMPED"
                    point.handle_right_type = "AUTO_CLAMPED"
        LOG.info("循环闭合：%s 首帧 %d → 末帧 %d", action.name, first, last)

    # -- 内部工具 ---------------------------------------------------------

    def stack_nla(self, spec: ClipSpec, action: Any, start: int) -> None:
        """把骨骼动作与各网格的形态键动作压入同名 NLA 轨（导出按轨名合并）。"""
        self._push_nla(self.armature.animation_data, spec.name, action, start)
        for obj in self._morph_objects():
            animation_data = obj.data.shape_keys.animation_data
            if animation_data and animation_data.action:
                animation_data.action.use_fake_user = True
                self._push_nla(animation_data, spec.name, animation_data.action, start)

    @staticmethod
    def _push_nla(animation_data: Any, track_name: str, action: Any, start: int) -> None:
        track = animation_data.nla_tracks.new()
        track.name = track_name
        strip = track.strips.new(track_name, start, action)
        strip.name = track_name
        animation_data.action = None

    def _morph_objects(self) -> list[Any]:
        return [obj for obj in self.meshes if obj.data.shape_keys]

    def _animation_data_list(self) -> list[Any]:
        """骨骼与各网格形态键的 animation_data（NLA 清理/压栈统一遍历）。"""
        items = [self.armature.animation_data] if self.armature.animation_data else []
        for obj in self._morph_objects():
            data = obj.data.shape_keys.animation_data
            if data:
                items.append(data)
        return items

    def _collect_active_morphs(self, keys: list[dict[str, Any]]) -> set[str]:
        """用权重阈值过滤：整段都低于阈值的键不打关键帧（省体积、免曲线抖动）。"""
        active: set[str] = set()
        for entry in keys:
            threshold = float(entry.get("threshold", 0.02))
            for key, weight in (entry.get("morphs") or {}).items():
                if abs(float(weight)) >= threshold:
                    active.add(key)
        return active

    def _set_easing(self, frame: int, easing: str | None) -> None:
        """按姿势表声明的缓动设置该帧插值；smoothstep/ease* 统一映射 BEZIER+AUTO_CLAMPED。"""
        if not easing or easing == "smoothstep":
            return
        interpolation = "LINEAR" if easing == "linear" else "BEZIER"
        actions = [self.armature.animation_data.action]
        for obj in self._morph_objects():
            actions.append(obj.data.shape_keys.animation_data.action)
        for action in actions:
            if action is None:
                continue
            for fcurve in _iter_fcurves(action):
                for point in fcurve.keyframe_points:
                    if abs(point.co[0] - frame) < CLIP_ENDPOINT_EPSILON:
                        point.interpolation = interpolation
                        if interpolation == "BEZIER":
                            point.handle_left_type = "AUTO_CLAMPED"
                            point.handle_right_type = "AUTO_CLAMPED"

    def _default_keys(self, spec: ClipSpec) -> list[dict[str, Any]]:
        """无姿势表时的兜底：首末帧静息姿势，保证片段存在且时长正确。

        TODO(P2-ART)：把 `tools/pose-library.template.json` 落到项目姿势表，
        即可获得 10 段真实动作表意（结构见类注释）。
        """
        frames = max(2, int(round(spec.duration * self.fps)) + 1)
        return [
            {"frame": 1, "pose": {}, "morphs": {}, "threshold": 0.02, "easing": "smoothstep"},
            {"frame": frames, "pose": {}, "morphs": {}, "threshold": 0.02, "easing": "smoothstep"},
        ]


def _iter_fcurves(action: Any) -> list[Any]:
    """兼容 Blender 4.4+ 的分层 Action：优先旧式 fcurves，取不到再遍历 slot 通道。"""
    curves = list(getattr(action, "fcurves", []) or [])
    if curves:
        return curves
    for layer in getattr(action, "layers", []) or []:
        for strip in getattr(layer, "strips", []) or []:
            for bag in getattr(strip, "channelbags", []) or []:
                curves.extend(bag.fcurves)
    if not curves:
        LOG.debug("Action %s 未取到 fcurve，跳过首末帧平滑", getattr(action, "name", "?"))
    return curves


# ---------------------------------------------------------------------------
# 5. P2 编排
# ---------------------------------------------------------------------------


@dataclass
class AuthorResult:
    passed: bool
    morph: MorphResult | None
    clips: ClipResult | None
    problems: list[str]
    glb_path: Path | None = None
    manifest_path: Path | None = None


class SolutionBAnimAuthor:
    """P2 总控：加载 → 形态键 → 动作 → 契约校验 → manifest → 导出。"""

    def __init__(
        self,
        model_path: Path = DEFAULT_OUT_DIR / "guardian-b.glb",
        out_dir: Path = DEFAULT_OUT_DIR,
        version: str = "1.0.0",
        *,
        fps: float = FPS,
        morph_mode: str = "AUTHOR",
        pose_library: dict[str, Any] | None = None,
        keep_source_morphs: bool = False,
        morph_normals: bool = False,
        image_format: str = "AUTO",
        image_quality: int = 100,
        publish: bool = False,
        dry_run: bool = False,
        render_previews: bool = False,
    ) -> None:
        self.model_path = Path(model_path)
        self.out_dir = Path(out_dir)
        self.version = version
        self.fps = fps
        self.morph_mode = morph_mode
        self.pose_library = pose_library or {}
        self.keep_source_morphs = keep_source_morphs
        self.morph_normals = morph_normals
        self.image_format = image_format
        self.image_quality = image_quality
        self.publish = publish
        self.dry_run = dry_run
        self.render_previews_enabled = render_previews

        self.armature: Any = None
        self.meshes: list[Any] = []
        self.bridge = AnimationControllerBridge()
        self.morph_author: MorphAuthor | None = None
        self.clip_author: ClipAuthor | None = None
        self.glb_path: Path | None = None
        self.manifest_path: Path | None = None

    def prepare(self) -> None:
        """导入 P1 产物；不存在时回退源资产并提示需重跑 P1。"""
        reset_scene()
        source = self.model_path
        if not source.exists():
            LOG.warning("未找到 P1 产物 %s，回退源资产 %s", source, DEFAULT_MODEL)
            source = DEFAULT_MODEL
        import_asset(source)
        armatures = list(iter_armatures())
        if not armatures:
            raise RuntimeError("导入结果里没有 Armature，无法制作动画")
        self.armature = armatures[0]
        self.meshes = list(iter_skinned_meshes()) or list(mesh_objects())
        bpy.context.scene.render.fps = int(round(self.fps))
        LOG.info("P2 场景就绪：armature=%s meshes=%d fps=%d", self.armature.name, len(self.meshes), self.fps)

    def author_morphs(self) -> MorphResult:
        self.morph_author = MorphAuthor(
            self.meshes, self.morph_mode, prune_sources=not self.keep_source_morphs
        )
        self.morph_author.create_keys()
        self.morph_author.tune_keys()
        self.morph_author.prune_source_keys()
        return self.morph_author.result

    def author_clips(self) -> ClipResult:
        self.clip_author = ClipAuthor(self.armature, self.fps, self.pose_library, self.meshes)
        self.clip_author.prepare()
        return self.clip_author.build_all()

    def verify(self) -> list[str]:
        problems = self.bridge.verify(self.armature, self.meshes, self.fps)
        if self.morph_author is not None:
            problems.extend(self.morph_author.verify())
        for problem in problems:
            LOG.error("契约违规：%s", problem)
        return problems

    def build_manifest(self, morph_keys: list[str]) -> Path | None:
        """补全 manifest：clips / morphKeys / stats（rig 部分沿用 P1）。"""
        existing: dict[str, Any] = {}
        manifest_path = self.out_dir / "guardian-b.manifest.json"
        if manifest_path.exists():
            try:
                existing = json.loads(manifest_path.read_text(encoding="utf-8"))
            except json.JSONDecodeError:
                LOG.warning("P1 manifest 解析失败，将重新生成")
        stats = dict(existing.get("stats") or {})
        stats.update(
            {
                "bones": len(self.armature.data.bones),
                "clips": len(CLIP_NAMES),
                "morphKeys": len(morph_keys),
            }
        )
        if self.glb_path and self.glb_path.exists():
            stats["bytes"] = self.glb_path.stat().st_size
        payload = {
            "schema": "lingxi.guardianTwin.asset.v1",
            "model": "guardian-b.glb",
            "version": self.version,
            "stats": stats,
            "rig": existing.get("rig") or {"type": "mixamo"},
            "clips": [
                {"name": spec.name, "duration": spec.duration, "loop": spec.loop}
                for spec in CLIP_SPECS
            ],
            "stateClip": dict(STATE_CLIP),
            "morphKeys": morph_keys,
        }
        if self.dry_run:
            LOG.info("dry-run：跳过 manifest 写入")
            return None
        self.manifest_path = write_json(manifest_path, payload)
        return self.manifest_path

    def export(self) -> Path | None:
        if self.dry_run:
            LOG.info("dry-run：跳过导出")
            return None
        self.glb_path = export_glb(
            self.out_dir / "guardian-b.glb",
            with_animations=True,
            with_morph=True,
            image_format=self.image_format,
            image_quality=self.image_quality,
            morph_normals=self.morph_normals,
        )
        return self.glb_path

    def publish_assets(self) -> None:
        if not self.publish or self.dry_run:
            return
        PUBLISH_DIR.mkdir(parents=True, exist_ok=True)
        for item in (self.glb_path, self.manifest_path):
            if item and Path(item).exists():
                shutil.copy2(item, PUBLISH_DIR / Path(item).name)
                LOG.info("发布 → %s", PUBLISH_DIR / Path(item).name)

    def render_previews(self) -> None:
        """TODO(P2-EXT)：按 9 组表情 + 10 段动作出对照图。

        复用 `tools/blender_render_b.py` 的相机/打光算法（正交、86% 人物高度、94% 基线），
        只改朝向与帧号，输出到 `docs/digital-human/binding/preview/`。
        """
        LOG.info("render_previews 尚未实现（见 TODO(P2-EXT)）")

    def run(self) -> AuthorResult:
        self.prepare()
        morph_result = self.author_morphs()
        clip_result = self.author_clips()
        problems = self.verify()
        morph_keys = sorted(
            {
                block.name
                for obj in self.meshes
                if obj.data.shape_keys
                for block in obj.data.shape_keys.key_blocks
                if block.name != "Basis"
            }
        )
        self.export()
        self.build_manifest(morph_keys)
        self.publish_assets()
        if self.render_previews_enabled:
            self.render_previews()
        release_morph_cache()  # 释放形变器缓存，避免持有已导出的数据块
        return AuthorResult(
            passed=not problems,
            morph=morph_result,
            clips=clip_result,
            problems=problems,
            glb_path=self.glb_path,
            manifest_path=self.manifest_path,
        )


# ---------------------------------------------------------------------------
# 6. Operator
# ---------------------------------------------------------------------------


class DHB_OT_AuthorSolutionB(Operator):
    """方案 B 表情与动作制作（P2）：形态键 + 10 段 clip + manifest。"""

    bl_idname = "dhb.author_solution_b"
    bl_label = "方案B · 表情与动作制作"
    bl_description = "为方案 B 创建表情形态键与 10 段动作，并导出带动画的 GLB"
    bl_options = {"REGISTER"}

    def execute(self, context):  # noqa: D102 - Blender 回调
        settings = getattr(context.scene, "dhb_anim_settings", None)
        if settings is None:
            self.report({"ERROR"}, "属性组未注册（dhb_anim_settings）")
            return {"CANCELLED"}
        try:
            pose_library = _load_pose_library(settings.pose_library)
        except ValueError as error:
            self.report({"ERROR"}, str(error))
            return {"CANCELLED"}
        author = SolutionBAnimAuthor(
            model_path=Path(settings.model_path),
            out_dir=Path(settings.out_dir),
            version=settings.version,
            fps=settings.fps,
            morph_mode=settings.morph_mode,
            pose_library=pose_library,
            keep_source_morphs=settings.keep_source_morphs,
            morph_normals=settings.morph_normals,
            image_format=settings.image_format,
            image_quality=settings.image_quality,
            publish=settings.publish,
            dry_run=settings.dry_run,
            render_previews=settings.render_preview,
        )
        result = author.run()
        if not result.passed:
            for problem in result.problems:
                self.report({"ERROR"}, problem)
            return {"CANCELLED"}
        self.report({"INFO"}, f"P2 通过：{len(CLIP_NAMES)} 段动作")
        return {"FINISHED"}


CLASSES = (DHB_AnimSettings, DHB_OT_AuthorSolutionB)


def register() -> None:
    for cls in CLASSES:
        bpy.utils.register_class(cls)
    bpy.types.Scene.dhb_anim_settings = PointerProperty(type=DHB_AnimSettings)
    LOG.info("已注册 %s", PHASE)


def unregister() -> None:
    del bpy.types.Scene.dhb_anim_settings
    for cls in reversed(CLASSES):
        bpy.utils.unregister_class(cls)
    LOG.info("已注销 %s", PHASE)


# ---------------------------------------------------------------------------
# 7. headless 入口
# ---------------------------------------------------------------------------


def _load_pose_library(path: str | Path) -> dict[str, Any]:
    """读取并校验关键姿势表，返回 ClipAuthor 可直接消费的归一化结构。

    - 标准格式：`schema=lingxi.guardianTwin.poseLibrary.v1` + `poses[]`
      （见 `tools/schemas/pose-library.schema.json`、`tools/pose-library.template.json`）；
    - 旧版简表：`{clip: [{frame, pose}]}`，自动补齐 morphs/threshold/easing；
    - 校验失败抛 ValueError：姿势有问题必须立刻暴露，不能静默退化成静息姿势。
    """
    if not path:
        return {}
    file_path = Path(path)
    if not file_path.exists():
        LOG.warning("姿势表不存在：%s", file_path)
        return {}
    try:
        payload = json.loads(file_path.read_text(encoding="utf-8"))
    except json.JSONDecodeError as error:
        raise ValueError(f"姿势表 JSON 解析失败：{error}") from error
    if not isinstance(payload, dict):
        raise ValueError("姿势表根节点必须是 JSON 对象")

    if "schema" in payload or "poses" in payload:
        problems = validate_pose_library(payload)
        if problems:
            raise ValueError(f"姿势表校验失败 {len(problems)} 项，前 3 项：{problems[:3]}")
        library = normalize_pose_library(payload)
        LOG.info("姿势表载入（标准格式）：%d 段动作", len(library))
        return library

    library: dict[str, list[dict[str, Any]]] = {}
    for clip, entries in payload.items():
        if clip not in CLIP_NAMES or not isinstance(entries, list):
            LOG.warning("姿势表忽略未知条目：%s", clip)
            continue
        library[clip] = sorted(
            (
                {
                    "frame": int(item["frame"]),
                    "pose": dict(item.get("pose") or {}),
                    "morphs": {key: float(value) for key, value in (item.get("morphs") or {}).items()},
                    "threshold": float(item.get("threshold", 0.02)),
                    "easing": item.get("easing", "smoothstep"),
                }
                for item in entries
                if isinstance(item, dict) and "frame" in item
            ),
            key=lambda entry: entry["frame"],
        )
    LOG.info("姿势表载入（旧版简表）：%d 段动作", len(library))
    return library


def main(argv: list[str] | None = None) -> int:
    options = parse_cli(argv)
    if options["phase"] not in ("p2", "all"):
        LOG.error("本脚本只处理 p2，收到 --phase %s", options["phase"])
        return 2
    try:
        pose_library = _load_pose_library(options["pose_library"])
    except ValueError as error:
        LOG.error("%s", error)
        return 3
    author = SolutionBAnimAuthor(
        model_path=Path(options["model"]),
        out_dir=Path(options["out"]),
        version=options["version"],
        morph_mode=options["morph_mode"],
        pose_library=pose_library,
        keep_source_morphs=options["keep_source_morphs"],
        morph_normals=options["morph_normals"],
        image_format=options["image_format"],
        image_quality=options["image_quality"],
        publish=options["publish"],
        dry_run=options["dry_run"],
    )
    result = author.run()
    print(
        "P2_RESULT "
        + json.dumps(
            {
                "passed": result.passed,
                "built": result.clips.built if result.clips else [],
                "problems": result.problems,
                "glb": str(result.glb_path) if result.glb_path else None,
                "prunedMorphKeys": result.morph.pruned if result.morph else 0,
            },
            ensure_ascii=False,
        )
    )
    return 0 if result.passed else 1


if __name__ == "__main__":
    raise SystemExit(main())