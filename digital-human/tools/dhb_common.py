"""方案 B 骨骼绑定 / 动画制作脚本的共享契约与工具（P1 / P2 共用）。

模块定位
--------
本文件只放「与运行时契约对齐的常量」「Blender 场景通用工具」「报告/清单读写」，
不含任何具体业务步骤，保证 P1（41_bind_avaturn.py）与 P2（42_anim_avaturn.py）
既能独立运行，又不会各自抄一份契约导致漂移。

依赖说明（对外契约，均为前端已上线实现）
--------------------------------------
1. `ylysh-web/src/three/guardianTwin/rigController.js`
   - `BONE_ALIASES` / `normalizeBoneName`：Mixamo/VRM/Biped → humanoid 命名规则
   - `POSE_AXES`：12 个语义姿态参数名与作用骨骼
   - `validateSkinWeights`：权重体检口径（未加权、权重和、单顶点影响数）
   - `normalizeClipTiming` / `retargetClip`：clip 时间轴归零与按骨骼名重定向
2. `ylysh-web/src/three/guardianTwin/animationController.js`
   - `STATE_CLIP`：9 个业务状态 → clip 名
   - `EXPRESSION_MORPH`：表情 → 形态键权重（决定本模块必须产出哪些形态键）
   - `LOOP_MODES`：repeat / once / clamp / pingpong
   - `getPlaybackState()`：播放快照字段（控制条与验收日志共用）
3. `ylysh-web/src/three/guardianTwin/modelLoader.js`
   - manifest 约定：`schema=lingxi.guardianTwin.asset.v1`

Blender 侧调用方式
------------------
- 无界面跑单个阶段：
  `blender --background --python tools/41_bind_avaturn.py -- --phase p1 --model <glb> --out <dir>`
- 作为插件注册（在 Blender 文本编辑器或插件目录加载后调用 `register()`）。

对接点标记约定
--------------
`[对接点 B-xxx]` 为运行时代码与 Blender 资产的对齐位置，改任何一侧都必须同步另一侧，
并在 `docs/digital-human/` 下留变更记录。
"""

from __future__ import annotations

import json
import logging
import sys
from dataclasses import asdict, dataclass, field
from pathlib import Path
from typing import Any, Iterable, Sequence

import bpy  # noqa: F401  （仅在 Blender 内可导入，py_compile 不受影响）

# ---------------------------------------------------------------------------
# 0. 路径与日志
# ---------------------------------------------------------------------------

TOOLS_DIR = Path(__file__).resolve().parent
MEDICAL_ROOT = TOOLS_DIR.parents[1]          # E:\ICT\Medical
WEB_ROOT = MEDICAL_ROOT / "ylysh-web"
DEFAULT_MODEL = Path(r"E:\ICT\research\TalkingHead\avatars\avaturn.glb")
DEFAULT_OUT_DIR = MEDICAL_ROOT / "digital-human" / "out" / "solution-b-rig"
PUBLISH_DIR = WEB_ROOT / "public" / "digital-human" / "solution-b"

LOG = logging.getLogger("dhb")
if not LOG.handlers:
    handler = logging.StreamHandler(sys.stdout)
    handler.setFormatter(logging.Formatter("[dhb] %(levelname)s %(message)s"))
    LOG.addHandler(handler)
LOG.setLevel(logging.INFO)


# ---------------------------------------------------------------------------
# 1. 运行时契约常量（改这里 = 改前后端接口，必须同步 JS 侧）
# ---------------------------------------------------------------------------

# [对接点 B-ANIM-1] 与 animationController.js 的 STATE_CLIP 完全一致：键为业务状态，值为 clip 名
STATE_CLIP: dict[str, str] = {
    "idle": "Idle_Breathing",
    "listening": "Listen",
    "thinking": "Think",
    "speaking": "Speak",
    "alert": "Concerned",
    "reminding": "Nod",
    "confirmed": "Gentle_Smile",
    "concerned": "Concerned",
    "emergency": "Concerned",
}

# [对接点 B-ANIM-2] 10 段 clip：名称冻结、时长与 V1.0 计划 §3.4 一致（单位秒）
CLIP_SPECS: tuple[ClipSpec, ...] = ()  # 见下方 dataclass 定义后重新赋值


@dataclass(frozen=True)
class ClipSpec:
    """一段动画片段的制作契约。"""

    name: str
    duration: float
    loop: bool
    intent: str            # 动作表意（用于验收与文案）
    primary_bones: tuple[str, ...] = ()


CLIP_SPECS = (
    ClipSpec("Idle_Breathing", 5.0, True, "静息呼吸", ("Spine", "Spine2", "Neck")),
    ClipSpec("Listen", 3.75, True, "倾听", ("Neck", "Head")),
    ClipSpec("Think", 5.0, True, "思考", ("Head", "LeftArm", "LeftForeArm")),
    ClipSpec("Speak", 3.75, True, "说话", ("Neck", "Head", "Spine2")),
    ClipSpec("Greet", 2.5, False, "打招呼", ("RightArm", "RightForeArm", "Head")),
    ClipSpec("Gentle_Smile", 5.0, True, "温和微笑", ("Head",)),
    ClipSpec("Concerned", 3.75, True, "关切", ("Head", "Neck")),
    ClipSpec("Nod", 1.875, False, "点头确认", ("Neck", "Head")),
    ClipSpec("Remind", 3.75, False, "提醒", ("RightArm", "Spine")),
    ClipSpec("Blink", 0.625, False, "眨眼", ()),
)

CLIP_NAMES: tuple[str, ...] = tuple(spec.name for spec in CLIP_SPECS)

# [对接点 B-MORPH-1] 形态键最小集合：由 animationController.EXPRESSION_MORPH 反推
# 说明：V1.0 计划写「9 组」，按现有表情映射实际需要 12 个键（下方 REQUIRED 为硬性集合，
# OPTIONAL 为兼容 wink 左右眼异步眨眼的可选增强）。以本清单为准。
MORPH_KEYS_REQUIRED: tuple[str, ...] = (
    "Mouth_Open",     # setMouthOpen（口型，优先级最高）
    "Mouth_Wide",     # smileTeeth
    "Mouth_O",        # surprise
    "Mouth_Close",    # frown
    "Jaw_Open",       # surprise（avaturn 无 jaw 骨，用形态键替代）
    "Smile",          # smile / smileTeeth / wink / happy
    "Cheek_Raise",    # smile / smileTeeth
    "Blink_Both",     # blink（setBlink 直接写这个键）
    "Blink_L",        # wink
    "Brow_Raise_L",   # surprise / alert / sadness / happy
    "Brow_Raise_R",   # surprise / alert / sadness / happy
    "Brow_Frown",     # concerned / sadness / frown
)
MORPH_KEYS_OPTIONAL: tuple[str, ...] = ("Blink_R", "Eye_Look_In", "Eye_Look_Out")

# [对接点 B-RIG-1] 语义姿态参数：与 rigController.POSE_AXES 的键一一对应（0~1）
POSE_KEYS: tuple[str, ...] = (
    "headYaw",
    "headPitch",
    "headRoll",
    "neckYaw",
    "spineBend",
    "jawOpen",
    "leftArmForward",
    "rightArmForward",
    "leftElbow",
    "rightElbow",
    "leftHandWave",
    "rightHandWave",
)

# [对接点 B-RIG-2] Mixamo 骨名 → 内部 humanoid 名（与 rigController.BONE_ALIASES 对齐）
MIXAMO_TO_HUMANOID: dict[str, str] = {
    "Hips": "hips",
    "Spine": "spine",
    "Spine1": "chest",
    "Spine2": "chest",
    "Neck": "neck",
    "Head": "head",
    "LeftEye": "leftEye",
    "RightEye": "rightEye",
    "LeftShoulder": "leftShoulder",
    "LeftArm": "leftUpperArm",
    "LeftForeArm": "leftLowerArm",
    "LeftHand": "leftHand",
    "RightShoulder": "rightShoulder",
    "RightArm": "rightUpperArm",
    "RightForeArm": "rightLowerArm",
    "RightHand": "rightHand",
    "LeftUpLeg": "leftUpperLeg",
    "LeftLeg": "leftLowerLeg",
    "LeftFoot": "leftFoot",
    "LeftToeBase": "leftToes",
    "RightUpLeg": "rightUpperLeg",
    "RightLeg": "rightLowerLeg",
    "RightFoot": "rightFoot",
    "RightToeBase": "rightToes",
}

# 绑定验收必须齐备的 humanoid 骨（avaturn 已知缺 jaw，用形态键替代，不计入缺失）
REQUIRED_HUMANOID: tuple[str, ...] = tuple(MIXAMO_TO_HUMANOID.values())
KNOWN_ABSENT: tuple[str, ...] = ("jaw",)

# [对接点 B-ANIM-3] 播放快照字段：useGuardianTwin 的 state.playback 与此一致
PLAYBACK_FIELDS: tuple[str, ...] = (
    "clip",
    "time",
    "duration",
    "progress",
    "speed",
    "loop",
    "paused",
    "playing",
    "reduced",
    "sequence",
)

LOOP_MODE_NAMES: tuple[str, ...] = ("repeat", "once", "clamp", "pingpong")

MANIFEST_SCHEMA = "lingxi.guardianTwin.asset.v1"

# [对接点 B-POSE-2] 关键姿势表 schema（与 tools/schemas/pose-library.schema.json 同步）
POSE_LIBRARY_SCHEMA = "lingxi.guardianTwin.poseLibrary.v1"
POSE_LIBRARY_SCHEMA_PATH = TOOLS_DIR / "schemas" / "pose-library.schema.json"
POSE_TRIGGER_TYPES: tuple[str, ...] = ("state", "event", "manual", "timer", "sequence")
POSE_EASINGS: tuple[str, ...] = ("linear", "smoothstep", "easeIn", "easeOut", "easeInOut")
# 权重阈值默认值：|Δ权重| 小于该值不写关键帧（与 dhb_morph.MorphBlend.threshold 同口径）
POSE_WEIGHT_THRESHOLD = 0.02

# 权重体检口径（与 rigController.validateSkinWeights 一致）
WEIGHT_SUM_TOLERANCE = 0.01
MAX_INFLUENCES = 4


# ---------------------------------------------------------------------------
# 2. 报告 / 清单数据结构
# ---------------------------------------------------------------------------


@dataclass
class WeightStats:
    """权重体检结果。字段名与 rigController.validateSkinWeights 返回值一致。"""

    meshes: int = 0
    vertices: int = 0
    unweighted: int = 0
    invalid_sum: int = 0
    max_influences: int = 0
    sum_min: float = 0.0
    sum_max: float = 0.0
    normalized: int = 0
    # glTF/three 单顶点只支持 4 个影响，超过 4 个的顶点会被裁掉多余权重并重新归一化
    pruned: int = 0
    # 体检后仍然违规的顶点数（normalize=True 时应为 0；normalize=False 时等于问题总数）
    residual: int = 0

    def to_rig_report(self) -> dict[str, Any]:
        """转成 JS 侧 getRigInfo().weights 的字段命名。"""
        return {
            "vertices": self.vertices,
            "unweighted": self.unweighted,
            "invalidSum": self.invalid_sum,
            "maxInfluences": self.max_influences,
            "sumMin": round(self.sum_min, 4),
            "sumMax": round(self.sum_max, 4),
            "normalized": self.normalized,
            "pruned": self.pruned,
            "residual": self.residual,
        }

    @property
    def passed(self) -> bool:
        return (
            self.unweighted == 0
            and self.residual == 0
            and 0 < self.max_influences <= MAX_INFLUENCES
        )


@dataclass
class SkeletonReport:
    """骨架盘点结果。供 P1 报告与 manifest.rig 使用。"""

    armatures: list[str] = field(default_factory=list)
    joints: int = 0
    bone_names: list[str] = field(default_factory=list)
    humanoid_map: dict[str, str] = field(default_factory=dict)
    missing: list[str] = field(default_factory=list)
    unexpected: list[str] = field(default_factory=list)
    skinned_meshes: int = 0
    meshes: int = 0
    materials: int = 0
    images: int = 0
    # 手指骨（每手 15 根）不参与 humanoid 语义映射，单独计数，避免误判为「未知骨骼」
    finger_bones: int = 0

    @property
    def passed(self) -> bool:
        missing = [name for name in self.missing if name not in KNOWN_ABSENT]
        return self.joints > 0 and not missing and self.skinned_meshes > 0

    def to_manifest_rig(self, weights: WeightStats) -> dict[str, Any]:
        return {
            "type": "mixamo",
            "source": "avaturn.glb（保原蒙皮，仅做归一化与校验）",
            "joints": self.bone_names,
            "missing": self.missing,
            "weights": weights.to_rig_report(),
        }


@dataclass
class AssetManifest:
    """方案 B 资产清单（modelLoader 可选消费，缺失时按 GLB 自推导）。"""

    model: str
    version: str
    stats: dict[str, Any]
    rig: dict[str, Any]
    clips: list[dict[str, Any]] = field(default_factory=list)
    morph_keys: list[str] = field(default_factory=list)
    state_clip: dict[str, str] = field(default_factory=lambda: dict(STATE_CLIP))

    def to_dict(self) -> dict[str, Any]:
        return {
            "schema": MANIFEST_SCHEMA,
            "model": self.model,
            "version": self.version,
            "generator": "Blender · digital-human/tools/41_bind_avaturn.py + 42_anim_avaturn.py",
            "stats": self.stats,
            "rig": self.rig,
            "clips": self.clips,
            "stateClip": self.state_clip,
            "morphKeys": self.morph_keys,
        }


# ---------------------------------------------------------------------------
# 2.5 关键姿势表（pose library）校验与归一化
# ---------------------------------------------------------------------------


def _is_number(value: Any) -> bool:
    """数值判定：排除 bool（True/False 会被 isinstance(int) 命中）与非有限值。"""
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        return False
    return value == value and abs(value) != float("inf")


def _check_unit_range(value: Any, label: str, problems: list[str]) -> None:
    if not _is_number(value) or not (0.0 <= float(value) <= 1.0):
        problems.append(f"{label} 必须是 [0,1] 数值，实际 {value!r}")


def validate_pose_library(payload: Any) -> list[str]:
    """校验关键姿势表结构，返回问题清单（空数组 = 可交付）。

    为什么手写而不直接跑 jsonschema：Blender 内置 Python 不带第三方包，
    校验器必须能在 `--background` 环境下零依赖运行；schema 文件仍作为
    编辑器/CI 侧（`jsonschema.validate`）的权威定义，两侧口径保持一致。
    """
    problems: list[str] = []
    if not isinstance(payload, dict):
        return ["姿势表根节点必须是 JSON 对象"]

    if payload.get("schema") != POSE_LIBRARY_SCHEMA:
        problems.append(f"schema 必须为 {POSE_LIBRARY_SCHEMA}，实际 {payload.get('schema')!r}")
    version = payload.get("version")
    if not isinstance(version, str) or len(version.split(".")) != 3:
        problems.append(f"version 必须是 主.次.修订 形式的字符串，实际 {version!r}")
    fps = payload.get("fps", 24)
    if not _is_number(fps) or not (1 <= float(fps) <= 120):
        problems.append(f"fps 必须是 [1,120] 数值，实际 {fps!r}")
        fps = 24

    defaults = payload.get("defaults") or {}
    default_threshold = defaults.get("weightThreshold", POSE_WEIGHT_THRESHOLD)
    _check_unit_range(default_threshold, "defaults.weightThreshold", problems)
    if "ext" in payload and not isinstance(payload["ext"], dict):
        problems.append("ext 必须是对象（扩展字段位）")

    poses = payload.get("poses")
    if not isinstance(poses, list) or len(poses) < 2:
        return problems + ["poses 必须是非空数组且至少 2 条（首末帧）"]

    seen_ids: set[str] = set()
    morph_keys = set(MORPH_KEYS_REQUIRED) | set(MORPH_KEYS_OPTIONAL)
    per_clip: dict[str, list[int]] = {name: [] for name in CLIP_NAMES}
    for index, pose in enumerate(poses):
        label = f"poses[{index}]"
        if not isinstance(pose, dict):
            problems.append(f"{label} 必须是对象")
            continue
        pose_id = pose.get("id")
        if not isinstance(pose_id, str) or not pose_id:
            problems.append(f"{label}.id 必须是非空字符串")
        else:
            if pose_id in seen_ids:
                problems.append(f"{label}.id 重复：{pose_id}")
            seen_ids.add(pose_id)
            label = f"poses[{index}]({pose_id})"
            if not (pose_id[0].isupper() and pose_id.replace("_", "").isalnum()):
                problems.append(f"{label}.id 只允许大写字母/数字/下划线，且以字母开头")

        clip = pose.get("clip")
        if clip not in CLIP_NAMES:
            problems.append(f"{label}.clip 非法：{clip!r}，允许 {list(CLIP_NAMES)}")
        frame = pose.get("frame")
        if not isinstance(frame, int) or isinstance(frame, bool) or frame < 1:
            problems.append(f"{label}.frame 必须是 ≥1 的整数，实际 {frame!r}")
        elif clip in per_clip:
            per_clip[clip].append(frame)

        bones = pose.get("bones") or {}
        if not isinstance(bones, dict):
            problems.append(f"{label}.bones 必须是对象")
        else:
            for key, value in bones.items():
                if key not in POSE_KEYS:
                    problems.append(f"{label}.bones.{key} 不是合法姿态参数，允许 {list(POSE_KEYS)}")
                elif not _is_number(value) or not (-1.0 <= float(value) <= 1.0):
                    problems.append(f"{label}.bones.{key} 必须是 [-1,1] 数值，实际 {value!r}")

        morphs = pose.get("morphs") or []
        if not isinstance(morphs, list):
            problems.append(f"{label}.morphs 必须是数组")
        else:
            seen_morph: set[str] = set()
            for m_index, morph in enumerate(morphs):
                m_label = f"{label}.morphs[{m_index}]"
                if not isinstance(morph, dict):
                    problems.append(f"{m_label} 必须是对象")
                    continue
                key = morph.get("key")
                if key not in morph_keys:
                    problems.append(f"{m_label}.key 非法：{key!r}")
                elif key in seen_morph:
                    problems.append(f"{m_label}.key 重复：{key}")
                else:
                    seen_morph.add(key)
                _check_unit_range(morph.get("weight"), f"{m_label}.weight", problems)
                low = morph.get("min", 0.0)
                high = morph.get("max", 1.0)
                _check_unit_range(low, f"{m_label}.min", problems)
                _check_unit_range(high, f"{m_label}.max", problems)
                if _is_number(low) and _is_number(high) and float(low) > float(high):
                    problems.append(f"{m_label} 的 min({low}) 大于 max({high})")
                if "threshold" in morph:
                    _check_unit_range(morph["threshold"], f"{m_label}.threshold", problems)
        if clip == "Blink" and not morphs:
            problems.append(f"{label} 属于 Blink 段，必须用形态键驱动（morphs 不能为空）")

        if "weightThreshold" in pose:
            _check_unit_range(pose["weightThreshold"], f"{label}.weightThreshold", problems)

        transition = pose.get("transition") or {}
        if not isinstance(transition, dict):
            problems.append(f"{label}.transition 必须是对象")
        else:
            duration = transition.get("duration", 0.0)
            if not _is_number(duration) or not (0.0 <= float(duration) <= 10.0):
                problems.append(f"{label}.transition.duration 必须是 [0,10] 秒，实际 {duration!r}")
            easing = transition.get("easing", "smoothstep")
            if easing not in POSE_EASINGS:
                problems.append(f"{label}.transition.easing 非法：{easing!r}")

        triggers = pose.get("triggers")
        if triggers is not None:
            if not isinstance(triggers, list) or not triggers:
                problems.append(f"{label}.triggers 必须是至少含 1 项的数组")
            else:
                for t_index, trigger in enumerate(triggers):
                    t_label = f"{label}.triggers[{t_index}]"
                    if not isinstance(trigger, dict):
                        problems.append(f"{t_label} 必须是对象")
                        continue
                    if trigger.get("type") not in POSE_TRIGGER_TYPES:
                        problems.append(f"{t_label}.type 非法：{trigger.get('type')!r}")
                    if trigger.get("type") == "state" and trigger.get("value") not in STATE_CLIP:
                        problems.append(
                            f"{t_label}.value 不是合法业务状态：{trigger.get('value')!r}"
                        )
                    if "priority" in trigger and not (
                        isinstance(trigger["priority"], int) and 0 <= trigger["priority"] <= 100
                    ):
                        problems.append(f"{t_label}.priority 必须是 0~100 整数")
        if "ext" in pose and not isinstance(pose["ext"], dict):
            problems.append(f"{label}.ext 必须是对象（扩展字段位）")

    # 每段 clip 必须有首末帧，且末帧与冻结时长严格对齐（否则导出后时长对不上契约）
    for spec in CLIP_SPECS:
        frames = per_clip.get(spec.name) or []
        if len(frames) < 2:
            problems.append(f"clip {spec.name} 关键姿势不足 2 条（实际 {len(frames)}）")
            continue
        expect_end = int(round(spec.duration * float(fps))) + 1
        if frames[0] != 1:
            problems.append(f"clip {spec.name} 首帧必须是 1，实际 {frames[0]}")
        if sorted(frames) != frames:
            problems.append(f"clip {spec.name} 的 frame 必须严格递增：{frames}")
        if frames[-1] != expect_end:
            problems.append(
                f"clip {spec.name} 末帧应为 {expect_end}（{spec.duration}s × {fps}fps + 1），实际 {frames[-1]}"
            )
    if problems:
        for problem in problems:
            LOG.error("[姿势表] %s", problem)
        return problems
    LOG.info("姿势表校验通过：%d 条关键姿势 / %d 段 clip", len(poses), len(CLIP_NAMES))
    return problems


def normalize_pose_library(payload: dict[str, Any]) -> dict[str, list[dict[str, Any]]]:
    """把「姿势表」拍平成 ClipAuthor 可直接消费的结构。

    返回：`{clip: [{frame, pose, morphs, threshold, easing}, ...]}`（按 frame 升序）。
    - `pose` 保留语义键原值（[-1,1]），骨骼映射交由 ClipAuthor.POSE_AXES；
    - `morphs` 为 `{形态键: 权重}`，已按 min/max 夹取；
    - `threshold` 为单姿势阈值（缺省继承 defaults.weightThreshold）；
    - `easing` 用于设置关键帧插值方式。
    """
    defaults = payload.get("defaults") or {}
    default_threshold = float(defaults.get("weightThreshold", POSE_WEIGHT_THRESHOLD))
    default_easing = (defaults.get("transition") or {}).get("easing", "smoothstep")
    library: dict[str, list[dict[str, Any]]] = {}
    for pose in payload.get("poses") or []:
        morphs: dict[str, float] = {}
        for morph in pose.get("morphs") or []:
            low = float(morph.get("min", 0.0))
            high = float(morph.get("max", 1.0))
            weight = max(low, min(high, float(morph.get("weight", 0.0))))
            morphs[str(morph["key"])] = max(0.0, min(1.0, weight))
        transition = pose.get("transition") or {}
        library.setdefault(pose["clip"], []).append(
            {
                "frame": int(pose["frame"]),
                "pose": dict(pose.get("bones") or {}),
                "morphs": morphs,
                "threshold": float(pose.get("weightThreshold", default_threshold)),
                "easing": transition.get("easing", default_easing),
            }
        )
    for entries in library.values():
        entries.sort(key=lambda item: item["frame"])
    return library


# ---------------------------------------------------------------------------
# 3. Blender 场景通用工具
# ---------------------------------------------------------------------------


def reset_scene() -> None:
    """清空当前文件，保证 headless 多次运行结果一致。"""
    bpy.ops.wm.read_factory_settings(use_empty=True)


def import_asset(path: Path) -> list[Any]:
    """导入 GLB/GLTF，返回新增的顶层对象列表。"""
    if not path.exists():
        raise FileNotFoundError(f"模型不存在：{path}")
    before = set(bpy.data.objects)
    bpy.ops.import_scene.gltf(filepath=str(path))
    created = [obj for obj in bpy.data.objects if obj not in before]
    LOG.info("导入 %s，对象数 %d", path.name, len(created))
    return created


def iter_armatures() -> Iterable[Any]:
    return (obj for obj in bpy.data.objects if obj.type == "ARMATURE")


def iter_skinned_meshes() -> Iterable[Any]:
    """带 Armature 修改器的网格（等价 three 的 SkinnedMesh）。"""
    for obj in bpy.data.objects:
        if obj.type != "MESH":
            continue
        if any(mod.type == "ARMATURE" for mod in obj.modifiers):
            yield obj


def mesh_objects() -> Iterable[Any]:
    return (obj for obj in bpy.data.objects if obj.type == "MESH")


def clear_pose(armature: Any) -> None:
    """把所有骨骼的姿态归零（导出前确保是 rest/T-pose 基准）。"""
    for pose_bone in armature.pose.bones:
        pose_bone.matrix_basis.identity()
    bpy.context.view_layer.update()


def set_pose_position(armature: Any, position: str = "POSE") -> None:
    """切换 POSE / REST 显示，导出前用 POSE（已清空姿态）或 REST 都可。"""
    armature.data.pose_position = position
    bpy.context.view_layer.update()


def write_json(path: Path, payload: dict[str, Any] | list[Any]) -> Path:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(payload, ensure_ascii=False, indent=2), encoding="utf-8")
    LOG.info("写出 %s", path)
    return path


def export_glb(
    path: Path,
    *,
    with_animations: bool,
    with_morph: bool,
    image_format: str = "AUTO",
    image_quality: int = 100,
    morph_normals: bool = False,
    png_compression: int = 100,
) -> Path:
    """导出 glTF 二进制。

    约束（违反会导致运行时蒙皮失效）：
    - `export_apply=False`：应用修改器会把 Armature 烘焙掉，蒙皮直接丢失；
    - `export_skins=True` 必须开；
    - `export_yup=True`：three 与导出约定一致，避免模型躺倒。

    图像参数（对应「无损 PNG」方案，详见 `docs/digital-human/无损PNG导出配置方案_V1.0.md`）：
    - `image_format="AUTO"`：PNG 源仍存 PNG、JPEG 源仍存 JPEG（**不做格式互换**，
      避免把 JPEG 转 PNG 导致体积翻数倍，也避免把 PNG 转 JPEG 造成像素损失）；
    - `image_quality=100`：仅在不得不重编码 JPEG 时使用最高质量，杜绝二次压缩掉色；
    - `png_compression=100`：PNG 走 zlib 最高压缩级别（无损，仅影响耗时与体积）；
    - `morph_normals=False`（**当前阶段默认**）：不导出形态键法线/切线通道，
      形变数据体积约减半；表情态光照按基础法线计算，待前端通道索引逻辑确认并验证
      无误后再评估是否开启（开启需视觉会签）。基础网格法线 `export_normals=True`
      始终保留，关闭会导致整体光照失效。
    """
    path.parent.mkdir(parents=True, exist_ok=True)
    scene = bpy.context.scene
    # PNG 编码参数取自场景渲染设置：8bit/通道（RGBA8）、最高压缩
    scene.render.image_settings.file_format = "PNG"
    scene.render.image_settings.color_mode = "RGBA"
    scene.render.image_settings.color_depth = "8"
    scene.render.image_settings.compression = int(max(0, min(100, png_compression)))

    options: dict[str, Any] = {
        "filepath": str(path),
        "export_format": "GLB",
        "use_selection": False,
        "export_apply": False,
        "export_skins": True,
        "export_animations": with_animations,
        "export_morph": with_morph,
        "export_morph_normal": morph_normals,
        "export_morph_tangent": False,
        "export_yup": True,
        "export_texcoords": True,
        "export_normals": True,
        "export_image_format": image_format,
        "export_image_quality": int(max(0, min(100, image_quality))),
        # 同名 Action 合并：把形态键（morph weights）通道并入对应的 clip，
        # 否则导出会多出 7 条 "*_MeshAction"，运行时播放 clip 时表情不跟随
        "export_merge_animation": "ACTION",
    }
    if with_animations:
        # 骨骼与形态键分属不同 ID（Armature / Key），只能靠「同名 NLA 轨」合并成一条 clip；
        # 否则 7 个网格的 morph 动作会各自导出成独立动画，运行时播放 clip 时表情不跟随。
        options["export_animation_mode"] = "NLA_TRACKS"
        options["export_merge_animation"] = "NLA_TRACK"
    try:
        bpy.ops.export_scene.gltf(**options)
    except TypeError as error:  # 旧版本缺少个别开关时降级导出，保证流程不中断
        LOG.warning("导出参数不被支持，降级导出：%s", error)
        for key in ("export_morph_normal", "export_image_quality", "export_image_format", "export_merge_animation"):
            options.pop(key, None)
        options.pop("export_animation_mode", None)
        bpy.ops.export_scene.gltf(**options)
    LOG.info(
        "导出 %s（%.2f MB，image_format=%s quality=%d morph_normal=%s）",
        path,
        path.stat().st_size / 1024 / 1024,
        image_format,
        image_quality,
        morph_normals,
    )
    return path


# ---------------------------------------------------------------------------
# 4. 命令行参数
# ---------------------------------------------------------------------------


def parse_cli(argv: Sequence[str] | None = None) -> dict[str, Any]:
    """解析 `--` 之后的参数，供 headless 运行使用。

    支持：--phase p1|p2、--model、--out、--version、--dry-run、--publish、
          --pose-library、--morph-mode、--keep-source-morphs、--morph-normals、
          --image-format、--image-quality
    """
    argv = list(sys.argv if argv is None else argv)
    if "--" in argv:
        argv = argv[argv.index("--") + 1 :]
    else:
        argv = []
    options: dict[str, Any] = {
        "phase": "p1",
        "model": DEFAULT_MODEL,
        "out": DEFAULT_OUT_DIR,
        "version": "1.0.0",
        "pose_library": "",
        "morph_mode": "AUTHOR",
        "keep_source_morphs": False,
        "morph_normals": False,
        "image_format": "AUTO",
        "image_quality": 100,
        "dry_run": False,
        "publish": False,
    }
    index = 0
    while index < len(argv):
        token = argv[index]
        if token == "--phase" and index + 1 < len(argv):
            options["phase"] = argv[index + 1].lower()
            index += 2
        elif token == "--model" and index + 1 < len(argv):
            options["model"] = Path(argv[index + 1])
            index += 2
        elif token == "--out" and index + 1 < len(argv):
            options["out"] = Path(argv[index + 1])
            index += 2
        elif token == "--version" and index + 1 < len(argv):
            options["version"] = argv[index + 1]
            index += 2
        elif token == "--pose-library" and index + 1 < len(argv):
            options["pose_library"] = argv[index + 1]
            index += 2
        elif token == "--morph-mode" and index + 1 < len(argv):
            options["morph_mode"] = argv[index + 1].upper()
            index += 2
        elif token == "--keep-source-morphs":
            options["keep_source_morphs"] = True
            index += 1
        elif token == "--morph-normals":
            # 默认关闭；仅在前端通道索引逻辑确认并完成视觉会签后显式开启
            options["morph_normals"] = True
            index += 1
        elif token == "--image-format" and index + 1 < len(argv):
            options["image_format"] = argv[index + 1].upper()
            index += 2
        elif token == "--image-quality" and index + 1 < len(argv):
            options["image_quality"] = int(argv[index + 1])
            index += 2
        elif token == "--dry-run":
            options["dry_run"] = True
            index += 1
        elif token == "--publish":
            options["publish"] = True
            index += 1
        else:
            LOG.warning("忽略未知参数：%s", token)
            index += 1
    return options


def dataclass_dict(obj: Any) -> dict[str, Any]:
    """dataclass → dict（统一走 asdict，避免各处手写字段）。"""
    return asdict(obj)