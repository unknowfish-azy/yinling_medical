# DH_ElderFemale 骨骼绑定与骨骼动画重建（3D 渲染模块强化）
#
# 输入：working/DH_ElderFemale_refined.blend（37 个形态键、9 段形态键动画、无骨架）
# 输出：working/DH_ElderFemale_rigged.blend + export/DH_ElderFemale_rigged.glb
#
# 规范依据：docs/数字人_VRM资产标准与阶段0确认清单_V1.0.md §4.2
#   - 必需：hips / spine / chest / neck / head + 双臂（shoulder/upperArm/lowerArm/hand）
#           + 双腿（upperLeg/lowerLeg/foot）
#   - 推荐：jaw（口型）、leftEye/rightEye（注视）、toes
#   - 脚底落在 y=0，身高 1.65m
#
# 权重策略（替代 Blender 自动权重）：
#   网格由 33 个互不相连的部件组成（见 working/mesh_components.json），
#   「骨骼热度自动权重」会把贴身的手臂与躯干互相污染，抬臂时躯干被拽变形。
#   因此按「部件 → 骨骼」规则分配权重，并在关节带内用 smoothstep 做连续过渡，
#   每个顶点最多 4 个影响、权重和恒为 1，动作时不会出现撕裂或穿模。
#
# 关键实现约束（Blender 5.3 / glTF 导出器）：
# 1. 带骨架的网格导出时必须 export_apply=False，否则修改器被烘焙、蒙皮丢失；
# 2. 骨骼动画与形态键动画放进同一个 action 的两个 slot（OBJECT + KEY），
#    再分别挂到骨架与形态键的 NLA 轨道上，导出后仍是一段 clip（不拆成两段）。
import bpy
import bmesh
import json
import math
import os
from mathutils import Vector

BLEND = bpy.data.filepath
WORK_DIR = os.path.dirname(BLEND)
EXPORT_DIR = os.path.join(WORK_DIR, "export")
os.makedirs(EXPORT_DIR, exist_ok=True)

obj = bpy.data.objects["DH_ElderFemale"]
me = obj.data
mw = obj.matrix_world
basis = me.shape_keys.key_blocks["Basis"]
REPORT = {}

# ---------------------------------------------------------------- 0. 清理旧骨架
for o in list(bpy.data.objects):
    if o.type == 'ARMATURE':
        bpy.data.objects.remove(o, do_unlink=True)
for mod in list(obj.modifiers):
    if mod.type == 'ARMATURE':
        obj.modifiers.remove(mod)
obj.parent = None
obj.matrix_world = mw.copy()
obj.vertex_groups.clear()

world = [mw @ v.co for v in me.vertices]
zs = [p.z for p in world]
height = max(zs) - min(zs)

# ---------------------------------------------------------------- 1. 关键关节（按部件实测）
# 部件尺寸来自 36_probe_components.py：手臂袖管 z 0.718~1.212、手 z 0.631~0.762、
# 腿 z 0.007~0.704、骨盆 z 0.631~0.863、躯干 z 0.726~1.263、颈 z 1.183~1.342、头 z 1.263~1.625
JOINTS = {
    "hip": 0.80,
    "spine": 0.92,
    "chest": 1.06,
    "neck": 1.22,
    "head": 1.285,
    "head_top": 1.62,
    "shoulder_z": 1.235,
    "elbow_z": 0.965,
    "wrist_z": 0.725,
    "hand_end": 0.632,
    "shoulder_x": 0.065,
    "arm_x": 0.172,
    "elbow_x": 0.205,
    "wrist_x": 0.222,
    "hand_x": 0.226,
    "leg_hip_z": 0.795,
    "knee_z": 0.42,
    "ankle_z": 0.10,
    "leg_x": 0.10,
    "jaw_z": 1.40,
    "eye_z": 1.478,
    "eye_x": 0.062,
}
REPORT["joints"] = JOINTS

# ---------------------------------------------------------------- 2. 建骨架
arm_data = bpy.data.armatures.new("DH_ElderFemale_Armature")
rig = bpy.data.objects.new("DH_ElderFemale_Rig", arm_data)
bpy.context.collection.objects.link(rig)
bpy.context.view_layer.objects.active = rig
rig.select_set(True)
bpy.ops.object.mode_set(mode='EDIT')


def mirror(v):
    return (-v[0], v[1], v[2])


J = JOINTS
BONES = [
    ("root",  (0, 0, 0), (0, 0, 0.12), None, False),
    ("hips",  (0, 0, J["hip"]), (0, 0, J["spine"]), "root", True),
    ("spine", (0, 0, J["spine"]), (0, 0, J["chest"]), "hips", True),
    ("chest", (0, 0, J["chest"]), (0, 0, J["neck"]), "spine", True),
    ("neck",  (0, 0, J["neck"]), (0, 0, J["head"]), "chest", True),
    ("head",  (0, 0, J["head"]), (0, 0, J["head_top"]), "neck", True),
    ("jaw",   (0, -0.055, J["jaw_z"]), (0, -0.145, J["jaw_z"] - 0.035), "head", True),

    ("leftEye",  (J["eye_x"], -0.09, J["eye_z"]), (J["eye_x"], -0.16, J["eye_z"]), "head", False),
    ("rightEye", (-J["eye_x"], -0.09, J["eye_z"]), (-J["eye_x"], -0.16, J["eye_z"]), "head", False),

    ("leftShoulder",  (J["shoulder_x"], 0, J["shoulder_z"] + 0.005), (J["arm_x"], 0, J["shoulder_z"]), "chest", True),
    ("leftUpperArm",  (J["arm_x"], 0, J["shoulder_z"]), (J["elbow_x"], 0, J["elbow_z"]), "leftShoulder", True),
    ("leftLowerArm",  (J["elbow_x"], 0, J["elbow_z"]), (J["wrist_x"], 0, J["wrist_z"]), "leftUpperArm", True),
    ("leftHand",      (J["wrist_x"], 0, J["wrist_z"]), (J["hand_x"], 0, J["hand_end"]), "leftLowerArm", True),

    ("rightShoulder",  mirror((J["shoulder_x"], 0, J["shoulder_z"] + 0.005)), mirror((J["arm_x"], 0, J["shoulder_z"])), "chest", True),
    ("rightUpperArm",  mirror((J["arm_x"], 0, J["shoulder_z"])), mirror((J["elbow_x"], 0, J["elbow_z"])), "rightShoulder", True),
    ("rightLowerArm",  mirror((J["elbow_x"], 0, J["elbow_z"])), mirror((J["wrist_x"], 0, J["wrist_z"])), "rightUpperArm", True),
    ("rightHand",      mirror((J["wrist_x"], 0, J["wrist_z"])), mirror((J["hand_x"], 0, J["hand_end"])), "rightLowerArm", True),

    ("leftUpperLeg",  (J["leg_x"], 0, J["leg_hip_z"]), (J["leg_x"], 0, J["knee_z"]), "hips", True),
    ("leftLowerLeg",  (J["leg_x"], 0, J["knee_z"]), (J["leg_x"], 0, J["ankle_z"]), "leftUpperLeg", True),
    ("leftFoot",      (J["leg_x"], 0, J["ankle_z"]), (J["leg_x"], -0.10, 0.02), "leftLowerLeg", True),
    ("leftToes",      (J["leg_x"], -0.10, 0.02), (J["leg_x"], -0.17, 0.012), "leftFoot", True),

    ("rightUpperLeg",  mirror((J["leg_x"], 0, J["leg_hip_z"])), mirror((J["leg_x"], 0, J["knee_z"])), "hips", True),
    ("rightLowerLeg",  mirror((J["leg_x"], 0, J["knee_z"])), mirror((J["leg_x"], 0, J["ankle_z"])), "rightUpperLeg", True),
    ("rightFoot",      mirror((J["leg_x"], 0, J["ankle_z"])), mirror((J["leg_x"], -0.10, 0.02)), "rightLowerLeg", True),
    ("rightToes",      mirror((J["leg_x"], -0.10, 0.02)), mirror((J["leg_x"], -0.17, 0.012)), "rightFoot", True),
]

for name, head, tail, parent, deform in BONES:
    bone = arm_data.edit_bones.new(name)
    bone.head = head
    bone.tail = tail
    bone.use_deform = deform
    if parent:
        bone.parent = arm_data.edit_bones[parent]

bpy.ops.object.mode_set(mode='OBJECT')
REPORT["bones"] = [b.name for b in arm_data.bones]
print("BONES", len(REPORT["bones"]))

# ---------------------------------------------------------------- 3. 连通部件分析
bm = bmesh.new()
bm.from_mesh(me)
bm.verts.ensure_lookup_table()
seen = set()
components = []
for v in bm.verts:
    if v.index in seen:
        continue
    stack = [v]
    seen.add(v.index)
    comp = []
    while stack:
        cur = stack.pop()
        comp.append(cur.index)
        for e in cur.link_edges:
            other = e.other_vert(cur)
            if other.index not in seen:
                seen.add(other.index)
                stack.append(other)
    components.append(sorted(comp))

vert_mat = {}
for f in bm.faces:
    for vi in f.verts:
        vert_mat.setdefault(vi.index, set()).add(f.material_index)
bm.free()

mat_names = [m.name if m else "" for m in me.materials]

parts = []
for comp in components:
    pts = [world[i] for i in comp]
    mats = sorted({mat_names[m] for i in comp for m in vert_mat.get(i, set())})
    parts.append({
        "verts": comp,
        "mats": mats,
        "x": [min(p.x for p in pts), max(p.x for p in pts)],
        "z": [min(p.z for p in pts), max(p.z for p in pts)],
        "y": [min(p.y for p in pts), max(p.y for p in pts)],
    })

HEAD_MATS = {"MAT_DH_Hair", "MAT_DH_Accessory", "MAT_DH_EyeWhite", "MAT_DH_Iris", "MAT_DH_Cheek"}


def smoothstep(x, a, b):
    if a == b:
        return 0.0 if x < a else 1.0
    t = max(0.0, min(1.0, (x - a) / (b - a)))
    return t * t * (3 - 2 * t)


def classify(part):
    """部件分类：返回 (类型, 侧别)。规则按材质 + 包围盒，与部件尺寸表一一对应。"""
    mats = set(part["mats"])
    x0, x1 = part["x"]
    z0, z1 = part["z"]
    side = "left" if (x0 + x1) / 2 > 0 else "right"
    if mats & HEAD_MATS:
        return "head", side
    if "MAT_DH_Shoe" in mats:
        return "foot", side
    if mats == {"MAT_DH_Skin"}:
        if z1 > 1.35:
            return "head_skin", side
        if z0 > 1.1:
            return "neck_skin", side
        if z1 < 0.85 and abs((x0 + x1) / 2) > 0.12:
            return "hand", side
        return "head", side
    if "MAT_DH_Cloth" in mats:
        return "torso", side
    # Cloth_Teal：袖管 / 骨盆 / 腿
    if abs((x0 + x1) / 2) > 0.14:
        return "sleeve", side
    if z0 > 0.6 and z1 < 0.95:
        return "pelvis", side
    if z1 < 0.75:
        return "leg", side
    return "torso", side


def weights_for(kind, side, p):
    """单个顶点的骨骼权重（最多 4 个影响，和恒为 1）。"""
    tag = "left" if side == "left" else "right"
    z = p.z
    if kind in ("head", "head_skin"):
        if kind == "head_skin":
            # 下巴/颈部交界：向下过渡到 neck，避免点头时下巴与脖子分离
            w_neck = 1.0 - smoothstep(z, 1.27, 1.355)
            if w_neck > 1e-4:
                return {"neck": w_neck, "head": 1.0 - w_neck}
        return {"head": 1.0}
    if kind == "neck_skin":
        # 颈根 → 颈 → 头
        if z < 1.22:
            t = smoothstep(z, 1.18, 1.23)
            return {"chest": 1.0 - t, "neck": t}
        t = smoothstep(z, 1.27, 1.34)
        return {"neck": 1.0 - t, "head": t}
    if kind == "torso":
        if z < 0.95:
            t = smoothstep(z, 0.86, 0.95)
            return {"hips": 1.0 - t, "spine": t}
        if z < 1.10:
            t = smoothstep(z, 0.99, 1.10)
            return {"spine": 1.0 - t, "chest": t}
        t = smoothstep(z, 1.18, 1.26)
        return {"chest": 1.0 - t, "neck": t}
    if kind == "sleeve":
        if z > 1.16:
            t = smoothstep(z, 1.16, 1.25)
            return {f"{tag}UpperArm": 1.0 - t, "chest": t}
        if z > 0.99:
            return {f"{tag}UpperArm": 1.0}
        if z > 0.92:
            t = smoothstep(z, 0.92, 0.99)
            return {f"{tag}LowerArm": 1.0 - t, f"{tag}UpperArm": t}
        if z > 0.76:
            return {f"{tag}LowerArm": 1.0}
        t = smoothstep(z, 0.70, 0.76)
        return {f"{tag}Hand": 1.0 - t, f"{tag}LowerArm": t}
    if kind == "hand":
        t = smoothstep(z, 0.735, 0.765)
        return {f"{tag}Hand": 1.0 - t * 0.5, f"{tag}LowerArm": t * 0.5}
    if kind == "pelvis":
        # 骨盆下半段向双腿过渡，侧向按 x 分侧
        if z < 0.71:
            t = (1.0 - smoothstep(z, 0.63, 0.71)) * 0.55
            return {"hips": 1.0 - t, f"{tag}UpperLeg": t}
        return {"hips": 1.0}
    if kind == "leg":
        if z > 0.74:
            t = smoothstep(z, 0.74, 0.70)
            return {f"{tag}UpperLeg": 1.0, "hips": 0.0}
        if z > 0.47:
            return {f"{tag}UpperLeg": 1.0}
        if z > 0.36:
            t = smoothstep(z, 0.36, 0.47)
            return {f"{tag}LowerLeg": 1.0 - t, f"{tag}UpperLeg": t}
        if z > 0.15:
            return {f"{tag}LowerLeg": 1.0}
        t = smoothstep(z, 0.07, 0.15)
        return {f"{tag}Foot": 1.0 - t, f"{tag}LowerLeg": t}
    if kind == "foot":
        if p.y < -0.12:
            return {f"{tag}Toes": 1.0}
        return {f"{tag}Foot": 1.0}
    return {"hips": 1.0}


groups = {}
for bone in arm_data.bones:
    if bone.use_deform:
        groups[bone.name] = obj.vertex_groups.new(name=bone.name)

part_stats = []
for part in parts:
    kind, side = classify(part)
    counts = {}
    for vi in part["verts"]:
        w = weights_for(kind, side, world[vi])
        # 去掉 0 权重、按降序保留 4 个、归一化
        items = sorted(((n, v) for n, v in w.items() if v > 1e-5), key=lambda kv: -kv[1])[:4]
        total = sum(v for _, v in items) or 1.0
        for name, value in items:
            groups[name].add([vi], value / total, 'REPLACE')
            counts[name] = counts.get(name, 0) + 1
    part_stats.append({
        "kind": kind,
        "side": side,
        "verts": len(part["verts"]),
        "bones": sorted(counts),
        "bbox_z": [round(part["z"][0], 3), round(part["z"][1], 3)],
    })

REPORT["parts"] = part_stats
print("PARTS", len(part_stats))

# 绑定骨架（按顶点组，不再二次分配权重）
obj.parent = rig
obj.matrix_parent_inverse = rig.matrix_world.inverted()
arm_mod = obj.modifiers.new("Armature", 'ARMATURE')
arm_mod.object = rig
arm_mod.use_vertex_groups = True

# 权重质量统计
stat = {"vertices": len(me.vertices), "unweighted": 0, "invalid_sum": 0, "max_influences": 0,
        "sums": []}
for v in me.vertices:
    weights = [g.weight for g in v.groups if g.weight > 1e-5]
    total = sum(weights)
    stat["max_influences"] = max(stat["max_influences"], len(weights))
    if not weights:
        stat["unweighted"] += 1
    elif abs(total - 1.0) > 1e-3:
        stat["invalid_sum"] += 1
    stat["sums"].append(total)
if stat["sums"]:
    stat["sum_min"] = round(min(stat["sums"]), 5)
    stat["sum_max"] = round(max(stat["sums"]), 5)
    stat["sum_avg"] = round(sum(stat["sums"]) / len(stat["sums"]), 5)
stat.pop("sums")
REPORT["weights"] = stat
print("WEIGHTS", stat)

# ---------------------------------------------------------------- 4. 动画：骨骼 + 形态键同 action
if obj.animation_data:
    obj.animation_data_clear()
if me.shape_keys.animation_data:
    me.shape_keys.animation_data_clear()
if rig.animation_data:
    rig.animation_data_clear()
for a in list(bpy.data.actions):
    bpy.data.actions.remove(a)

for pb in rig.pose.bones:
    pb.rotation_mode = 'XYZ'

D = math.radians


def add_fc(cb, data_path, index, pts):
    fc = cb.fcurves.new(data_path=data_path, index=index)
    fc.keyframe_points.add(len(pts))
    for i, (f, v) in enumerate(pts):
        fc.keyframe_points[i].co = (float(f), float(v))
    return fc


CLIPS = [
    ("Idle_Breathing", {
        "bones": {
            "spine": {"x": [(1, 0), (60, D(1.6)), (120, 0)]},
            "chest": {"x": [(1, 0), (60, D(-1.2)), (120, 0)]},
            "head": {"x": [(1, 0), (60, D(1.0)), (120, 0)]},
            "leftUpperArm": {"x": [(1, 0), (60, D(1.0)), (120, 0)]},
            "rightUpperArm": {"x": [(1, 0), (60, D(-1.0)), (120, 0)]},
        },
        "morph": {
            "Smile": [(1, 0.10), (60, 0.18), (120, 0.10)],
            "Blink_Both": [(1, 0), (5, 1), (9, 0), (70, 0), (74, 1), (78, 0)],
            "Brow_Raise_L": [(1, 0.05), (120, 0.05)],
            "Brow_Raise_R": [(1, 0.05), (120, 0.05)],
        },
    }),
    ("Blink", {
        "bones": {"head": {"x": [(1, 0), (8, D(0.8)), (15, 0)]}},
        "morph": {"Blink_Both": [(1, 0), (4, 1), (8, 0), (15, 0)]},
    }),
    ("Listen", {
        "bones": {
            "neck": {"x": [(1, 0), (30, D(-5)), (60, D(-3)), (90, 0)]},
            "head": {"y": [(1, 0), (30, D(6)), (60, D(4)), (90, 0)]},
            "chest": {"x": [(1, 0), (30, D(-1.5)), (90, 0)]},
        },
        "morph": {
            "Brow_Raise_L": [(1, 0), (30, 0.35), (60, 0.20), (90, 0)],
            "Brow_Raise_R": [(1, 0), (30, 0.35), (60, 0.20), (90, 0)],
            "Smile": [(1, 0.15), (90, 0.15)],
            "Blink_Both": [(40, 0), (44, 1), (48, 0)],
        },
    }),
    ("Think", {
        "bones": {
            "head": {"x": [(1, 0), (40, D(7)), (80, D(5)), (120, D(7))]},
            "neck": {"y": [(1, 0), (40, D(-4)), (120, D(-3))]},
            "leftUpperArm": {"x": [(1, 0), (40, D(4)), (120, D(3))]},
        },
        "morph": {
            "Brow_Frown": [(1, 0), (40, 0.55), (120, 0.40)],
            "Mouth_Close": [(1, 0.2), (120, 0.2)],
            "Blink_Both": [(60, 0), (64, 1), (68, 0)],
        },
    }),
    ("Speak", {
        "bones": {
            "head": {"x": [(1, 0), (15, D(2.5)), (30, 0), (45, D(2.5)), (60, 0), (75, D(2)), (90, 0)]},
            "chest": {"x": [(1, 0), (45, D(-1.2)), (90, 0)]},
            "jaw": {"x": [(1, 0), (15, D(4)), (30, D(1)), (45, D(5)), (60, D(2)), (75, D(4)), (90, 0)]},
        },
        "morph": {
            "Mouth_Open": [(1, 0.10), (15, 0.55), (30, 0.20), (45, 0.65), (60, 0.30), (75, 0.55), (90, 0.10)],
            "Jaw_Open": [(1, 0.0), (15, 0.25), (45, 0.30), (90, 0.0)],
            "Blink_Both": [(25, 0), (28, 1), (31, 0), (60, 0), (63, 1), (66, 0)],
        },
    }),
    # 打招呼：右臂向体侧抬起 + 前臂上折挥动 + 笑 + 点头
    # 轴向依据实测：上臂 local X ≈ 世界 -Y（侧举），前臂 local Z ≈ 世界 -Y（上折）
    ("Greet", {
        "bones": {
            "rightUpperArm": {"x": [(1, 0), (15, D(-66)), (30, D(-58)), (45, D(-66)), (60, 0)]},
            "rightLowerArm": {"x": [(1, 0), (15, D(-48)), (30, D(-26)), (45, D(-48)), (60, 0)]},
            "rightHand": {"x": [(1, 0), (15, D(-10)), (30, D(8)), (45, D(-10)), (60, 0)]},
            "head": {"x": [(1, 0), (18, D(-3)), (34, D(-3)), (50, 0)]},
            "chest": {"y": [(1, 0), (18, D(-2)), (50, 0)]},
        },
        "morph": {
            "Smile": [(1, 0.0), (15, 0.90), (45, 0.90), (60, 0.0)],
            "Cheek_Raise": [(1, 0.0), (20, 0.5), (50, 0.4), (60, 0.0)],
            "Blink_Both": [(18, 0), (22, 1), (26, 0)],
            "Brow_Raise_L": [(1, 0.0), (15, 0.3), (45, 0.3), (60, 0.0)],
            "Brow_Raise_R": [(1, 0.0), (15, 0.3), (45, 0.3), (60, 0.0)],
        },
    }),
    ("Gentle_Smile", {
        "bones": {
            "head": {"y": [(1, 0), (60, D(3)), (120, 0)]},
            "neck": {"x": [(1, 0), (60, D(-1.5)), (120, 0)]},
        },
        "morph": {
            "Smile": [(1, 0.40), (60, 0.85), (120, 0.40)],
            "Cheek_Raise": [(1, 0.20), (60, 0.55), (120, 0.20)],
            "Blink_Both": [(30, 0), (34, 1), (38, 0), (90, 0), (94, 1), (98, 0)],
        },
    }),
    ("Concerned", {
        "bones": {
            "head": {"x": [(1, 0), (30, D(5)), (90, D(4))]},
            "neck": {"x": [(1, 0), (30, D(4)), (90, D(3))]},
            "chest": {"x": [(1, 0), (30, D(-2)), (90, D(-1.5))]},
        },
        "morph": {
            "Brow_Frown": [(1, 0.0), (30, 0.85), (90, 0.60)],
            "Brow_Raise_L": [(1, 0.0), (30, 0.25), (90, 0.20)],
            "Brow_Raise_R": [(1, 0.0), (30, 0.25), (90, 0.20)],
            "Mouth_Close": [(1, 0.30), (90, 0.30)],
            "Blink_Both": [(45, 0), (49, 1), (53, 0)],
        },
    }),
    ("Nod", {
        "bones": {
            "head": {"x": [(1, 0), (10, D(9)), (20, 0), (30, D(9)), (40, 0)]},
            "neck": {"x": [(1, 0), (10, D(3)), (20, 0), (30, D(3)), (40, 0)]},
        },
        "morph": {
            "Brow_Raise_L": [(1, 0.0), (10, 0.25), (20, 0.0), (30, 0.25), (40, 0.0)],
            "Brow_Raise_R": [(1, 0.0), (10, 0.25), (20, 0.0), (30, 0.25), (40, 0.0)],
            "Smile": [(1, 0.20), (45, 0.20)],
            "Blink_Both": [(20, 0), (23, 1), (26, 0)],
        },
    }),
    # 提醒：右臂外抬 + 前臂前伸强调 + 头部节奏 + 关切眉
    ("Remind", {
        "bones": {
            "rightUpperArm": {"x": [(1, 0), (20, D(-26)), (60, D(-22)), (90, 0)]},
            "rightLowerArm": {"x": [(1, 0), (20, D(-42)), (60, D(-36)), (90, 0)]},
            "head": {"x": [(1, 0), (20, D(-3)), (45, D(2)), (70, D(-3)), (90, 0)]},
        },
        "morph": {
            "Brow_Raise_L": [(1, 0), (20, 0.45), (70, 0.35), (90, 0)],
            "Brow_Raise_R": [(1, 0), (20, 0.45), (70, 0.35), (90, 0)],
            "Mouth_Open": [(1, 0), (20, 0.25), (45, 0.1), (90, 0)],
        },
    }),
]


def new_act(name):
    act = bpy.data.actions.new(name)
    act.use_fake_user = True
    s_obj = act.slots.new(id_type='OBJECT', name="OBJECT")
    s_key = act.slots.new(id_type='KEY', name="KEY")
    layer = act.layers.new("Layer")
    strip = layer.strips.new(type='KEYFRAME')
    return act, strip.channelbag(s_obj, ensure=True), strip.channelbag(s_key, ensure=True)


for name, spec in CLIPS:
    act, cb_obj, cb_key = new_act(name)
    for bone, axes in spec["bones"].items():
        for axis, pts in axes.items():
            idx = {"x": 0, "y": 1, "z": 2}[axis]
            add_fc(cb_obj, 'pose.bones["%s"].rotation_euler' % bone, idx, pts)
    for key, pts in spec["morph"].items():
        add_fc(cb_key, 'key_blocks["%s"].value' % key, 0, pts)

# NLA：骨架与形态键各挂一条同名轨道，导出器据此合成同一段 clip
for id_data in (rig, me.shape_keys):
    if id_data.animation_data is None:
        id_data.animation_data_create()
    for t in list(id_data.animation_data.nla_tracks):
        id_data.animation_data.nla_tracks.remove(t)

for name, _spec in CLIPS:
    act = bpy.data.actions[name]
    s_obj = next(s for s in act.slots if s.target_id_type == "OBJECT")
    s_key = next(s for s in act.slots if s.target_id_type == "KEY")

    tr_o = rig.animation_data.nla_tracks.new()
    tr_o.name = name
    st_o = tr_o.strips.new(name, 1, act)
    st_o.frame_end = 120
    st_o.action_slot = s_obj

    tr_k = me.shape_keys.animation_data.nla_tracks.new()
    tr_k.name = name
    st_k = tr_k.strips.new(name, 1, act)
    st_k.frame_end = 120
    st_k.action_slot = s_key

for track in list(rig.animation_data.nla_tracks) + list(me.shape_keys.animation_data.nla_tracks):
    track.mute = True

REPORT["actions"] = [a.name for a in bpy.data.actions]
print("ACTIONS", REPORT["actions"])

for kb in me.shape_keys.key_blocks:
    kb.value = 0.0
bpy.context.scene.frame_start = 1
bpy.context.scene.frame_end = 120

# ---------------------------------------------------------------- 5. 导出
glb_path = os.path.join(EXPORT_DIR, "DH_ElderFemale_rigged.glb")
bpy.ops.object.select_all(action='DESELECT')
obj.select_set(True)
rig.select_set(True)
bpy.context.view_layer.objects.active = rig
bpy.ops.export_scene.gltf(
    filepath=glb_path,
    export_format='GLB',
    use_selection=True,
    export_animations=True,
    export_animation_mode='ACTIONS',
    export_materials='EXPORT',
    export_morph=True,
    export_morph_normal=True,
    export_skins=True,
    export_apply=False,
    export_yup=True,
    export_cameras=False,
    export_lights=False,
    export_def_bones=False,
)
REPORT["glb"] = glb_path
REPORT["glb_bytes"] = os.path.getsize(glb_path)
print("GLB", glb_path, REPORT["glb_bytes"])

out_blend = os.path.join(WORK_DIR, "DH_ElderFemale_rigged.blend")
bpy.ops.wm.save_as_mainfile(filepath=out_blend)
REPORT["blend"] = out_blend

with open(os.path.join(WORK_DIR, "DH_ElderFemale_rig_report.json"), "w", encoding="utf-8") as f:
    json.dump(REPORT, f, ensure_ascii=False, indent=2)
print("RIG_REPORT_DONE")