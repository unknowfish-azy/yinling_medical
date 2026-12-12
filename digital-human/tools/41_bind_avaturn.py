"""P1 · 方案 B 骨骼绑定核心接入（Blender 脚本骨架 + 可直接运行的体检/导出实现）。

职责边界（P1 只做「让方案 B 拥有可用的骨架与蒙皮」，不碰表情与动画）
------------------------------------------------------------------
1. 导入 avaturn.glb（Mixamo 54 骨骼、1 skin、11 网格）；
2. 骨架盘点：骨骼名 → humanoid 映射，输出缺失/未知项（avaturn 已知缺 jaw）；
3. 权重体检：未加权顶点、权重和异常、单顶点影响数（口径与 rigController 一致）；
4. 权重归一化：把权重和修正为 1，避免顶点被拽向原点；
5. 姿态复位：清空 pose，保证导出基准仍是 T-pose；
6. 导出 `guardian-b.glb` 并写出 `guardian-b.manifest.json`（rig/stats 部分）；
7. 报告落盘：`b_baseline.json` / `b_bone_map.json` / `b_weights.json`。

不在 P1 范围（属 P2 / 42_anim_avaturn.py）
-----------------------------------------
- 12 个表情形态键的制作（Mouth_Open/Smile/Brow_* …）；
- 10 段 clip 的关键帧制作与导出；
- manifest 的 clips / morphKeys 字段（P1 先留空，P2 覆盖写入）。

依赖说明
--------
- 运行时契约：`ylysh-web/src/three/guardianTwin/rigController.js`
  （BONE_ALIASES / POSE_AXES / validateSkinWeights 口径）
- 共享常量与工具：`digital-human/tools/dhb_common.py`
- 输入资产：`E:\\ICT\\research\\TalkingHead\\avatars\\avaturn.glb`
- 产出：`digital-human/out/solution-b-rig/`，`--publish` 时同步到
  `ylysh-web/public/digital-human/solution-b/`

运行方式
--------
```
blender --background --python tools/41_bind_avaturn.py -- ^
    --phase p1 --model "E:\\ICT\\research\\TalkingHead\\avatars\\avaturn.glb" ^
    --out "E:\\ICT\\Medical\\digital-human\\out\\solution-b-rig"
```

输出契约（机器可读）
------------------
标准输出最后一行固定为 `P1_RESULT ` + JSON（UTF-8，`ensure_ascii=False`，单行），
与 `P2_RESULT` / `PREFLIGHT_RESULT` / `RELEASE_RESULT` 同一约定，供 CI 与发布编排解析。
层级：`schema` / `passed` / `skeleton{joints, skinnedMeshes, missing}` /
`weights{...}` / `artifacts{glb, manifest}` / `problems`；字段统一 camelCase，
与 `b_baseline.json`、`b_weights.json` 及 JS 侧命名保持一致。

作为插件注册：`register()` / `unregister()`（在 Blender 内可用 `bpy.ops.dhb.bind_solution_b()`）。
"""

from __future__ import annotations

import json
import shutil
import sys
from dataclasses import dataclass
from pathlib import Path
from typing import Any

import bpy
from bpy.props import BoolProperty, PointerProperty, StringProperty
from bpy.types import Operator, PropertyGroup

# Blender 以 --python 运行脚本时不会把脚本目录加入 sys.path，这里显式补上，
# 保证 `from dhb_common import ...` 在 headless 与插件两种加载方式下都能解析。
_TOOLS_DIR = str(Path(__file__).resolve().parent)
if _TOOLS_DIR not in sys.path:
    sys.path.insert(0, _TOOLS_DIR)

from dhb_common import (
    CLIP_NAMES,
    DEFAULT_MODEL,
    DEFAULT_OUT_DIR,
    KNOWN_ABSENT,
    MAX_INFLUENCES,
    MIXAMO_TO_HUMANOID,
    MORPH_KEYS_REQUIRED,
    PUBLISH_DIR,
    POSE_KEYS,
    REQUIRED_HUMANOID,
    WEIGHT_SUM_TOLERANCE,
    AssetManifest,
    SkeletonReport,
    WeightStats,
    clear_pose,
    export_glb,
    import_asset,
    iter_armatures,
    iter_skinned_meshes,
    LOG,
    mesh_objects,
    parse_cli,
    reset_scene,
    set_pose_position,
    write_json,
)

PHASE = "p1"

# 机器可读结果行约定（与 P2_RESULT / PREFLIGHT_RESULT / RELEASE_RESULT 一致）：
# 标准输出输出单行 `P1_RESULT ` + JSON（UTF-8，ensure_ascii=False），供 CI / 发布编排解析。
P1_RESULT_MARKER = "P1_RESULT"
P1_RESULT_SCHEMA = "lingxi.guardianTwin.p1Result.v1"


# ---------------------------------------------------------------------------
# 1. 属性注册（Blender 插件规范：PropertyGroup + Scene PointerProperty）
# ---------------------------------------------------------------------------


class DHB_BindSettings(PropertyGroup):
    """P1 阶段的属性面板：全部字段与 CLI 参数一一对应，方便 GUI/headless 双跑。"""

    model_path: StringProperty(
        name="模型路径",
        description="待绑定的源资产（GLB/GLTF）",
        subtype="FILE_PATH",
        default=str(DEFAULT_MODEL),
    )
    out_dir: StringProperty(
        name="输出目录",
        description="报告与导出物目录",
        subtype="DIR_PATH",
        default=str(DEFAULT_OUT_DIR),
    )
    version: StringProperty(name="资产版本", default="1.0.0")
    normalize_weights: BoolProperty(
        name="归一化权重",
        description="权重和不为 1 的顶点就地归一化（推荐开启）",
        default=True,
    )
    export_morph: BoolProperty(
        name="导出形态键",
        description="保留源资产的表情形态键（avaturn 自带 ARKit 通道）；P2 需要在其上派生 12 个运行时键，默认开启",
        default=True,
    )
    publish: BoolProperty(name="同步到前端 public", default=False)
    dry_run: BoolProperty(name="只体检不导出", default=False)


# ---------------------------------------------------------------------------
# 2. 与前端 rigController 的标准化对接层
# ---------------------------------------------------------------------------


class RigControllerBridge:
    """把 Blender 侧骨架/权重信息，整理成 `rigController` 可直接消费的形状。

    标准化调用方法（命名与 JS 侧保持可对照关系）：
    - `snapshot()`      ↔ `getRigInfo()`：{available, joints, missing, weights}
    - `pose_contract()` ↔ `POSE_AXES`：12 个语义姿态键
    - `bone_contract()` ↔ `normalizeBoneName()`：Mixamo → humanoid
    """

    def __init__(self, armatures: list[Any]) -> None:
        self.armatures = armatures

    def bone_contract(self) -> dict[str, str]:
        """返回 `avaturn 骨名 → humanoid 名` 的映射（仅保留已命中的）。"""
        mapping: dict[str, str] = {}
        for armature in self.armatures:
            for bone in armature.data.bones:
                humanoid = MIXAMO_TO_HUMANOID.get(bone.name)
                if humanoid:
                    mapping[bone.name] = humanoid
        return mapping

    def pose_contract(self) -> tuple[str, ...]:
        """语义姿态键（供 P2 姿态基线与运行时 setRigPose 对齐）。"""
        return POSE_KEYS

    def missing_bones(self) -> list[str]:
        """缺失的 humanoid 骨（排除已知缺项 jaw，它由形态键替代）。"""
        found = set(MIXAMO_TO_HUMANOID.values()) & set(self.bone_contract().values())
        return [name for name in REQUIRED_HUMANOID if name not in found]

    def snapshot(self, report: SkeletonReport, weights: WeightStats) -> dict[str, Any]:
        """[对接点 B-RIG-3] 与 `getRigInfo()` 同构的体检快照。"""
        return {
            "available": report.passed,
            "joints": report.joints,
            "missing": report.missing,
            "weights": weights.to_rig_report(),
            "humanoidMap": report.humanoid_map,
            "poseKeys": list(self.pose_contract()),
        }

    def validate_for_runtime(self, report: SkeletonReport, weights: WeightStats) -> list[str]:
        """返回阻断性问题列表，空数组表示可交付给运行时。"""
        problems: list[str] = []
        if not report.armatures:
            problems.append("未找到 Armature 对象")
        if report.skinned_meshes <= 0:
            problems.append("没有带 Armature 修改器的网格（运行时 SkinnedMesh 为空）")
        hard_missing = [name for name in report.missing if name not in KNOWN_ABSENT]
        if hard_missing:
            problems.append(f"缺少必要骨骼：{hard_missing}")
        if weights.unweighted:
            problems.append(f"存在未加权顶点 {weights.unweighted} 个")
        if weights.residual:
            problems.append(f"权重修正后仍有 {weights.residual} 个顶点违规")
        if weights.max_influences > MAX_INFLUENCES:
            problems.append(f"单顶点影响数 {weights.max_influences} > {MAX_INFLUENCES}")
        return problems


# ---------------------------------------------------------------------------
# 3. P1 主流程（生命周期钩子：prepare → audit → fix → export → report → teardown）
# ---------------------------------------------------------------------------


@dataclass
class BindResult:
    """一次 P1 运行的汇总，供 CLI 与 Operator 共用。"""

    passed: bool
    skeleton: SkeletonReport
    weights: WeightStats
    problems: list[str]
    glb_path: Path | None = None
    manifest_path: Path | None = None
    reports: dict[str, Path] | None = None


class SolutionBBinder:
    """方案 B 绑定器。

    生命周期：`prepare()` → `audit_skeleton()` → `audit_weights()`
    → `normalize_weights()` → `ensure_rest_pose()` → `export()` → `build_manifest()`
    → `write_reports()` → `teardown()`；`run()` 负责串起来并在异常时保证清理。
    """

    def __init__(
        self,
        model_path: Path = DEFAULT_MODEL,
        out_dir: Path = DEFAULT_OUT_DIR,
        version: str = "1.0.0",
        *,
        normalize_weights: bool = True,
        export_morph: bool = True,
        publish: bool = False,
        dry_run: bool = False,
    ) -> None:
        self.model_path = Path(model_path)
        self.out_dir = Path(out_dir)
        self.version = version
        # 注意：属性名不能叫 normalize_weights，否则与同名方法冲突（bool 不可调用）
        self.do_normalize = normalize_weights
        self.export_morph = export_morph
        self.publish = publish
        self.dry_run = dry_run

        self.armatures: list[Any] = []
        self.meshes: list[Any] = []
        self.skinned: list[Any] = []
        self.skeleton = SkeletonReport()
        self.weights = WeightStats()
        self.bridge: RigControllerBridge | None = None
        self.glb_path: Path | None = None
        self.manifest_path: Path | None = None
        self.reports: dict[str, Path] = {}
        self._audit_done = False

    # -- 生命周期 ---------------------------------------------------------

    def prepare(self) -> None:
        """钩子 1：清场 → 导入源资产 → 收集骨架/网格对象。"""
        reset_scene()
        import_asset(self.model_path)
        self.armatures = list(iter_armatures())
        self.meshes = list(mesh_objects())
        self.skinned = list(iter_skinned_meshes())
        self.bridge = RigControllerBridge(self.armatures)
        LOG.info(
            "场景就绪：armature=%d mesh=%d skinned=%d",
            len(self.armatures),
            len(self.meshes),
            len(self.skinned),
        )

    def audit_skeleton(self) -> SkeletonReport:
        """钩子 2：骨架盘点 → humanoid 映射、缺失/未知项、材质与贴图统计。"""
        report = SkeletonReport()
        for armature in self.armatures:
            report.armatures.append(armature.name)
            for bone in armature.data.bones:
                report.bone_names.append(bone.name)
        report.joints = len(report.bone_names)

        mapping = self.bridge.bone_contract() if self.bridge else {}
        report.humanoid_map = dict(mapping)
        report.missing = self.bridge.missing_bones() if self.bridge else list(REQUIRED_HUMANOID)
        # 手指骨不在 humanoid 语义映射里（每手 15 根），单独计数避免误报未知骨骼
        hand_bones = {"LeftHand", "RightHand"}
        finger_names = [
            name for name in report.bone_names if name not in mapping and "Hand" in name and name not in hand_bones
        ]
        report.finger_bones = len(finger_names)
        report.unexpected = [
            name for name in report.bone_names if name not in mapping and name not in finger_names
        ]
        report.meshes = len(self.meshes)
        report.skinned_meshes = len(self.skinned)
        report.materials = len({slot.material.name for obj in self.meshes for slot in obj.material_slots if slot.material})
        report.images = len({img.name for img in bpy.data.images if img.name != "Render Result"})
        self.skeleton = report
        LOG.info(
            "骨架盘点：joints=%d skinned=%d missing=%s 手指骨=%d 未知骨=%d",
            report.joints,
            report.skinned_meshes,
            report.missing,
            report.finger_bones,
            len(report.unexpected),
        )
        return report

    def audit_weights(self, *, normalize: bool | None = None) -> WeightStats:
        """钩子 3：权重体检 + 修正（口径与 rigController.validateSkinWeights 一致）。

        额外做一件事：单顶点影响数超过 4 时按权重降序裁剪多余影响并重新归一化。
        glTF/three 的 skinIndex/skinWeight 只承载 4 个影响，超出的部分运行时会被丢弃，
        导致权重和 < 1、顶点被拽向原点，必须在资产侧裁干净。
        """
        normalize = self.do_normalize if normalize is None else normalize
        stats = WeightStats()
        stats.sum_min = float("inf")
        for obj in self.skinned:
            stats.meshes += 1
            vertices = obj.data.vertices
            stats.vertices += len(vertices)
            for vertex in vertices:
                influences = [(group.group, group.weight) for group in vertex.groups if group.weight > 0]
                if not influences:
                    stats.unweighted += 1
                    continue
                total = sum(weight for _, weight in influences)
                if total <= 0:
                    stats.unweighted += 1
                    continue
                if len(influences) > MAX_INFLUENCES:
                    if not normalize:
                        stats.residual += 1
                        stats.max_influences = max(stats.max_influences, len(influences))
                        stats.sum_min = min(stats.sum_min, total)
                        stats.sum_max = max(stats.sum_max, total)
                        continue
                    influences.sort(key=lambda item: item[1], reverse=True)
                    for group_index, _ in influences[MAX_INFLUENCES:]:
                        obj.vertex_groups[group_index].remove([vertex.index])
                    influences = influences[:MAX_INFLUENCES]
                    total = sum(weight for _, weight in influences)
                    stats.pruned += 1
                stats.max_influences = max(stats.max_influences, len(influences))
                stats.sum_min = min(stats.sum_min, total)
                stats.sum_max = max(stats.sum_max, total)
                if abs(total - 1.0) <= WEIGHT_SUM_TOLERANCE:
                    continue
                stats.invalid_sum += 1
                if not normalize:
                    stats.residual += 1
                    continue
                # 就地归一化：权重和 0.7 的顶点会被拉到离原点 30% 的位置，必须修掉
                for group_index, weight in influences:
                    obj.vertex_groups[group_index].add([vertex.index], weight / total, "REPLACE")
                stats.normalized += 1
        if stats.sum_min == float("inf"):
            stats.sum_min = 0.0
        self.weights = stats
        self._audit_done = True
        LOG.info(
            "权重体检：vertices=%d unweighted=%d invalidSum=%d maxInfluences=%d normalized=%d pruned=%d residual=%d",
            stats.vertices,
            stats.unweighted,
            stats.invalid_sum,
            stats.max_influences,
            stats.normalized,
            stats.pruned,
            stats.residual,
        )
        return stats

    def normalize_weights(self) -> WeightStats:
        """钩子 4：权重修正（体检阶段已内联完成时直接复用结果，不重复遍历）。"""
        if not self.do_normalize:
            LOG.info("跳过权重归一化（normalize_weights=False）")
            return self.weights
        if self._audit_done:
            LOG.info(
                "权重已在体检阶段内联修正：归一化 %d / 裁剪影响 %d",
                self.weights.normalized,
                self.weights.pruned,
            )
            return self.weights
        return self.audit_weights(normalize=True)

    def ensure_rest_pose(self) -> None:
        """钩子 5：清空 pose 并切回 POSE 显示，保证导出基准是 T-pose。"""
        for armature in self.armatures:
            clear_pose(armature)
            set_pose_position(armature, "POSE")
        LOG.info("姿态已复位为 T-pose（导出基准）")

    def export(self) -> Path | None:
        """钩子 6：导出 GLB（P1 不带动画；形态键开关留给 P2）。"""
        if self.dry_run:
            LOG.info("dry-run：跳过导出")
            return None
        self.glb_path = export_glb(
            self.out_dir / "guardian-b.glb",
            with_animations=False,
            with_morph=self.export_morph,
        )
        return self.glb_path

    def build_manifest(self) -> AssetManifest:
        """钩子 7：写 manifest（P1 只填 rig/stats，clips/morphKeys 留空由 P2 覆盖）。"""
        glb_size = self.glb_path.stat().st_size if self.glb_path and self.glb_path.exists() else 0
        manifest = AssetManifest(
            model="guardian-b.glb",
            version=self.version,
            stats={
                "bytes": glb_size,
                "meshes": self.skeleton.meshes,
                "skins": self.skeleton.skinned_meshes,
                "bones": self.skeleton.joints,
                "morphKeys": 0,
                "clips": 0,
            },
            rig=self.skeleton.to_manifest_rig(self.weights),
        )
        LOG.info(
            "manifest 草稿：bones=%d clips=0（待 P2 填充）contract=%d clips/%d morph",
            self.skeleton.joints,
            len(CLIP_NAMES),
            len(MORPH_KEYS_REQUIRED),
        )
        if not self.dry_run:
            self.manifest_path = write_json(
                self.out_dir / "guardian-b.manifest.json", manifest.to_dict()
            )
        return manifest

    def write_reports(self) -> dict[str, Path]:
        """钩子 8：三份报告落盘（基线 / 骨骼映射 / 权重）。"""
        if self.dry_run:
            return {}
        self.out_dir.mkdir(parents=True, exist_ok=True)
        self.reports["baseline"] = write_json(
            self.out_dir / "b_baseline.json",
            {
                "source": str(self.model_path),
                "bytes": self.model_path.stat().st_size,
                "armatures": self.skeleton.armatures,
                "joints": self.skeleton.joints,
                "meshes": self.skeleton.meshes,
                "skinnedMeshes": self.skeleton.skinned_meshes,
                "materials": self.skeleton.materials,
                "images": self.skeleton.images,
                "clips": 0,
                "morphKeys": 0,
            },
        )
        self.reports["boneMap"] = write_json(
            self.out_dir / "b_bone_map.json",
            {
                "mapping": self.skeleton.humanoid_map,
                "missing": self.skeleton.missing,
                "knownAbsent": list(KNOWN_ABSENT),
                "fingerBones": self.skeleton.finger_bones,
                "unexpected": self.skeleton.unexpected,
            },
        )
        self.reports["weights"] = write_json(
            self.out_dir / "b_weights.json", self.weights.to_rig_report()
        )
        return self.reports

    def publish_assets(self) -> None:
        """钩子 9（可选）：把 GLB 与 manifest 同步到前端 public 目录。"""
        if not self.publish or self.dry_run:
            return
        PUBLISH_DIR.mkdir(parents=True, exist_ok=True)
        for item in (self.glb_path, self.manifest_path):
            if item and Path(item).exists():
                shutil.copy2(item, PUBLISH_DIR / Path(item).name)
                LOG.info("发布 → %s", PUBLISH_DIR / Path(item).name)

    def teardown(self) -> None:
        """钩子 10：释放导入的临时对象与孤立数据，避免 headless 连续跑时占内存。"""
        for obj in list(bpy.data.objects):
            bpy.data.objects.remove(obj, do_unlink=True)
        for collection in (bpy.data.meshes, bpy.data.armatures, bpy.data.actions, bpy.data.materials):
            for item in list(collection):
                if item.users == 0:
                    collection.remove(item)
        LOG.info("场景已清理")

    # -- 编排 -------------------------------------------------------------

    def run(self) -> BindResult:
        """串起整条链路；任何异常都先 teardown 再抛出。"""
        try:
            self.prepare()
            self.audit_skeleton()
            self.audit_weights()
            self.normalize_weights()
            problems = self.bridge.validate_for_runtime(self.skeleton, self.weights) if self.bridge else ["桥接未初始化"]
            # 体检不通过时仍然导出（便于排查），但结果标记为失败
            self.ensure_rest_pose()
            self.export()
            self.build_manifest()
            self.write_reports()
            self.publish_assets()
        finally:
            self.teardown()
        passed = not problems
        for message in problems:
            LOG.error("阻断项：%s", message)
        LOG.info("P1 完成：%s", "通过" if passed else "未通过")
        return BindResult(
            passed=passed,
            skeleton=self.skeleton,
            weights=self.weights,
            problems=problems,
            glb_path=self.glb_path,
            manifest_path=self.manifest_path,
            reports=self.reports,
        )

    # -- 预留扩展位（P2 / 运行时预热，保持空实现便于子类覆盖） -------------

    def run_pose_smoke(self) -> None:
        """TODO(P1-EXT)：用 12 个语义姿态做静态冒烟，导出对照图。

        由 P2 的 `PoseBaseline` 或测试脚本调用；P1 阶段不阻塞交付，故留空。
        """
        return None

    def emit_runtime_handoff(self) -> dict[str, Any]:
        """TODO(P1-EXT)：生成给前端的「接入交接单」。

        预期内容：模型 URL、manifest 版本、clips 列表、morph 列表、
        `getRigInfo()` 期望值（本脚本 snapshot 已具备，可直接序列化）。
        """
        return {}


# ---------------------------------------------------------------------------
# 4. Operator（插件入口）
# ---------------------------------------------------------------------------


class DHB_OT_BindSolutionB(Operator):
    """方案 B 骨骼绑定（P1）：体检 + 归一化 + 导出 + 报告。"""

    bl_idname = "dhb.bind_solution_b"
    bl_label = "方案B · 绑定体检与导出"
    bl_description = "导入 avaturn 资产，做骨架/权重体检并导出 guardian-b.glb"
    bl_options = {"REGISTER"}

    def execute(self, context):  # noqa: D102 - Blender 回调
        settings = getattr(context.scene, "dhb_bind_settings", None)
        if settings is None:
            self.report({"ERROR"}, "属性组未注册（dhb_bind_settings）")
            return {"CANCELLED"}
        binder = SolutionBBinder(
            model_path=Path(settings.model_path),
            out_dir=Path(settings.out_dir),
            version=settings.version,
            normalize_weights=settings.normalize_weights,
            export_morph=settings.export_morph,
            publish=settings.publish,
            dry_run=settings.dry_run,
        )
        result = binder.run()
        if not result.passed:
            for problem in result.problems:
                self.report({"ERROR"}, problem)
            return {"CANCELLED"}
        self.report({"INFO"}, f"P1 通过：{result.skeleton.joints} 骨骼 / {result.skeleton.skinned_meshes} skin")
        return {"FINISHED"}


CLASSES = (DHB_BindSettings, DHB_OT_BindSolutionB)


def register() -> None:
    """标准注册入口：属性组 + Operator + Scene 挂载点。"""
    for cls in CLASSES:
        bpy.utils.register_class(cls)
    bpy.types.Scene.dhb_bind_settings = PointerProperty(type=DHB_BindSettings)
    LOG.info("已注册 %s", PHASE)


def unregister() -> None:
    """标准注销入口：与 register 严格对称。"""
    del bpy.types.Scene.dhb_bind_settings
    for cls in reversed(CLASSES):
        bpy.utils.unregister_class(cls)
    LOG.info("已注销 %s", PHASE)


# ---------------------------------------------------------------------------
# 5. headless 入口
# ---------------------------------------------------------------------------


def build_p1_result(result: BindResult) -> dict[str, Any]:
    """P1 结果结构（唯一格式定义点，改动需同步模块 docstring 的输出契约）。

    层级：顶层状态（schema / passed / problems）→ 分组明细（skeleton / weights / artifacts）。
    字段统一 camelCase，与 b_baseline.json、b_weights.json 及 JS 侧命名保持一致。
    """
    return {
        "schema": P1_RESULT_SCHEMA,
        "passed": result.passed,
        "skeleton": {
            "joints": result.skeleton.joints,
            "skinnedMeshes": result.skeleton.skinned_meshes,
            "missing": list(result.skeleton.missing),
        },
        "weights": result.weights.to_rig_report(),
        "artifacts": {
            "glb": str(result.glb_path) if result.glb_path else None,
            "manifest": str(result.manifest_path) if result.manifest_path else None,
        },
        "problems": list(result.problems),
    }


def print_p1_result(result: BindResult) -> None:
    """输出单行机器可读结果：`P1_RESULT ` + JSON（ensure_ascii=False）。"""
    print(P1_RESULT_MARKER + " " + json.dumps(build_p1_result(result), ensure_ascii=False))


def main(argv: list[str] | None = None) -> int:
    options = parse_cli(argv)
    if options["phase"] not in ("p1", "all"):
        LOG.error("本脚本只处理 p1，收到 --phase %s", options["phase"])
        return 2
    binder = SolutionBBinder(
        model_path=Path(options["model"]),
        out_dir=Path(options["out"]),
        version=options["version"],
        publish=options["publish"],
        dry_run=options["dry_run"],
    )
    result = binder.run()
    print_p1_result(result)
    return 0 if result.passed else 1


if __name__ == "__main__":
    raise SystemExit(main())