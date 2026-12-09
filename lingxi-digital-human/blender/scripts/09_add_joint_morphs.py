# DH_ElderFemale 关节/手指形态键扩展：在无骨架前提下补足手部与手臂的可驱动形变
# 依据：灵犀守护_DH_ElderFemale建模动画与前端集成技术方案_V2.1（无骨架形态键路线）
#
# 背景约束：现有模型手部是整体「手套」几何（单手掌约 345 顶点），没有分离五指。
# 因此这里按「手指分区」实现：把手部下缘沿 X 分成 5 条纵向分区，
# 每条分区对应一根手指（拇指→小指），各自拥有独立弯曲形态键；
# 分区之间用平滑权重混合，避免出现硬折痕。同时补握拳/张开/腕部/肘部形态键。
#
# 该脚本在 08_build_asset.py 产出的工作副本上追加形态键，并按相同导出参数重建 GLB。
import bpy
import json
import math
import os
import shutil

BLEND = bpy.data.filepath
WORK_DIR = os.path.dirname(BLEND)
REPORT = {"added": [], "skipped": []}

obj = bpy.data.objects["DH_ElderFemale"]
me = obj.data
sk = me.shape_keys
if sk is None:
    raise SystemExit("模型没有形态键基础，需要先执行 08_build_asset.py")

basis = sk.key_blocks["Basis"]

# ------------------------------------------------------------------ 工具函数
def smoothstep(t):
    """标准 smoothstep，t 已裁剪到 [0,1]。"""
    t = max(0.0, min(1.0, t))
    return t * t * (3.0 - 2.0 * t)


def curl_delta(co, weight, pivot_z, z_min, angle):
    """绕 X 轴（横向）旋转的弯曲位移：指尖向前（-Y）收拢。

    co      : 顶点基准坐标（Vector）
    weight  : 该顶点在此形态键上的权重 0~1
    pivot_z : 弯曲支点高度（指根/腕部）
    z_min   : 该区域最低点，用于归一化弯曲强度
    angle   : 满权重时的弯曲角（弧度）
    """
    if weight <= 0.0:
        return co.copy()
    t = smoothstep((pivot_z - co.z) / max(1e-6, (pivot_z - z_min)))
    a = -angle * t * weight
    dy = co.y
    dz = co.z - pivot_z
    ca, sa = math.cos(a), math.sin(a)
    return co + type(co)(
        (0.0,
         dy * ca - dz * sa - dy,
         dy * sa + dz * ca - dz)
    )


def extend_delta(co, weight, pivot_z, angle):
    """伸展位移：绕 X 轴反向旋转，让手部下缘向后（+Y）打开。"""
    if weight <= 0.0:
        return co.copy()
    t = smoothstep((pivot_z - co.z) / 0.10)
    a = angle * t * weight
    dy = co.y
    dz = co.z - pivot_z
    ca, sa = math.cos(a), math.sin(a)
    return co + type(co)(
        (0.0,
         dy * ca - dz * sa - dy,
         dy * sa + dz * ca - dz)
    )


def make_key(name):
    """新建形态键（若已存在则复用），返回 key_block。"""
    kb = sk.key_blocks.get(name)
    if kb is None:
        kb = obj.shape_key_add(name=name, from_mix=False)
        REPORT["added"].append(name)
    else:
        REPORT["skipped"].append(name)
    kb.value = 0.0
    return kb


def apply_key(kb, deltas):
    """把 {顶点序号: 目标坐标} 写进形态键。"""
    for vi, target in deltas.items():
        kb.data[vi].co = target


def mat_index(name):
    for i, m in enumerate(me.materials):
        if m and m.name == name:
            return i
    return None


SKIN = mat_index("MAT_DH_Skin")
CLOTH_TEAL = mat_index("MAT_DH_Cloth_Teal")

# 每个顶点所属的材质（多边形材质优先，手套/袖子可能存在跨材质顶点）
vert_mats = {}
for p in me.polygons:
    for vi in p.vertices:
        vert_mats.setdefault(vi, set()).add(p.material_index)


def is_skin(vi):
    return SKIN is not None and SKIN in vert_mats.get(vi, set())


def is_cloth_teal(vi):
    return CLOTH_TEAL is not None and CLOTH_TEAL in vert_mats.get(vi, set())


base = [v.co.copy() for v in me.vertices]

# ------------------------------------------------------------------ 手部区域
HAND_Z_MAX = 0.80
FINGER_PIVOT_Z = 0.715
FINGER_CURL_ANGLE = 1.25
HAND_OPEN_ANGLE = 0.55
WRIST_PIVOT_Z = 0.755
WRIST_ANGLE = 0.55
ELBOW_PIVOT_Z = 1.02
ELBOW_ANGLE = 0.45

FINGERS = ["Thumb", "Index", "Middle", "Ring", "Pinky"]

hands = {}
for side, tag in ((-1, "L"), (1, "R")):
    region = [vi for vi, co in enumerate(base)
              if is_skin(vi) and (co.x * side) > 0.16 and co.z < HAND_Z_MAX]
    finger_zone = [vi for vi in region if base[vi].z < FINGER_PIVOT_Z]
    if not region or not finger_zone:
        raise SystemExit(f"未找到 {'左' if side < 0 else '右'}手区域，请检查模型")
    xs = sorted(abs(base[vi].x) for vi in finger_zone)
    x_min, x_max = xs[0], xs[-1]
    step = (x_max - x_min) / len(FINGERS)
    centers = [x_min + step * (i + 0.5) for i in range(len(FINGERS))]
    z_min = min(base[vi].z for vi in finger_zone)
    hands[tag] = {
        "side": side,
        "region": region,
        "finger_zone": finger_zone,
        "centers": centers,
        "step": step,
        "z_min": z_min,
    }

    # 每根手指的权重场（相邻分区平滑混合，权重归一化）
    weights = {name: {} for name in FINGERS}
    for vi in finger_zone:
        d = abs(base[vi].x)
        raw = []
        for i, name in enumerate(FINGERS):
            # 加权半径取 1.8 倍分区宽度，让相邻手指带平滑过渡，避免单指弯曲出现硬折痕
            dist = abs(d - centers[i]) / (step * 1.8)
            raw.append(smoothstep(1.0 - dist) if dist < 1.0 else 0.0)
        total = sum(raw)
        if total <= 0.0:
            continue
        for name, w in zip(FINGERS, raw):
            weights[name][vi] = w / total

    # 逐指弯曲形态键
    for name in FINGERS:
        key_name = f"Finger_{name}_Curl_{tag}"
        kb = make_key(key_name)
        deltas = {
            vi: curl_delta(base[vi], w, FINGER_PIVOT_Z, z_min, FINGER_CURL_ANGLE)
            for vi, w in weights[name].items()
        }
        apply_key(kb, deltas)

    # 握拳：五指同时满权重弯曲
    kb = make_key(f"Hand_Grip_{tag}")
    apply_key(kb, {
        vi: curl_delta(base[vi], 1.0, FINGER_PIVOT_Z, z_min, FINGER_CURL_ANGLE)
        for vi in finger_zone
    })

    # 张开：手部下缘向后打开
    kb = make_key(f"Hand_Open_{tag}")
    apply_key(kb, {
        vi: extend_delta(base[vi], 1.0, FINGER_PIVOT_Z, HAND_OPEN_ANGLE)
        for vi in finger_zone
    })

    # 腕部弯曲：整只手绕腕部支点向前
    kb = make_key(f"Wrist_Flex_{tag}")
    apply_key(kb, {
        vi: curl_delta(base[vi], 1.0, WRIST_PIVOT_Z, z_min, WRIST_ANGLE)
        for vi in region
    })

# ------------------------------------------------------------------ 肘部弯曲
# 手臂（开衫袖）+ 手部一起绕肘部支点向前抬，权重随高度渐隐，避免肩袖处硬折
for tag, side in (("L", -1), ("R", 1)):
    region = [vi for vi, co in enumerate(base)
              if (co.x * side) > 0.16 and 0.60 < co.z < ELBOW_PIVOT_Z
              and (is_cloth_teal(vi) or is_skin(vi))]
    if not region:
        REPORT["skipped"].append(f"Elbow_Flex_{tag}")
        continue
    z_min = min(base[vi].z for vi in region)
    kb = make_key(f"Elbow_Flex_{tag}")
    deltas = {}
    for vi in region:
        t = smoothstep((ELBOW_PIVOT_Z - base[vi].z) / (ELBOW_PIVOT_Z - z_min))
        deltas[vi] = curl_delta(base[vi], t, ELBOW_PIVOT_Z, z_min, ELBOW_ANGLE)
    apply_key(kb, deltas)

# ------------------------------------------------------------------ 归零并导出
for kb in sk.key_blocks:
    kb.value = 0.0

out_dir = os.path.join(WORK_DIR, "export")
os.makedirs(out_dir, exist_ok=True)
glb_path = os.path.join(out_dir, "DH_ElderFemale.glb")
for o in bpy.data.objects:
    o.select_set(o.name == "DH_ElderFemale")
bpy.context.view_layer.objects.active = obj
bpy.ops.export_scene.gltf(
    filepath=glb_path,
    export_format='GLB',
    use_selection=True,
    export_animations=True,
    export_animation_mode='ACTIONS',
    export_materials='EXPORT',
    export_morph=True,
    export_morph_normal=True,
    export_skins=False,
    export_apply=True,
    export_yup=True,
    export_cameras=False,
    export_lights=False,
)

REPORT["glb"] = glb_path
REPORT["glb_bytes"] = os.path.getsize(glb_path)
REPORT["morph_keys"] = list(sk.key_blocks.keys())
REPORT["morph_count"] = len(sk.key_blocks) - 1

# 同步到前端 public 与后端静态目录
targets = [
    r"e:\ICT\Medical\ylysh-web\public\digital-human\elder-female.glb",
    r"e:\ICT\Medical\src\main\resources\static\digital-human\elder-female.glb",
]
for t in targets:
    os.makedirs(os.path.dirname(t), exist_ok=True)
    shutil.copyfile(glb_path, t)
    REPORT.setdefault("synced", []).append(t)

with open(os.path.join(WORK_DIR, "DH_ElderFemale_joint_morphs_report.json"), "w", encoding="utf-8") as f:
    json.dump(REPORT, f, ensure_ascii=False, indent=2)

bpy.ops.wm.save_as_mainfile(filepath=BLEND)
print("JOINT_MORPHS_JSON:" + json.dumps({
    "added": REPORT["added"],
    "skipped": REPORT["skipped"],
    "morph_count": REPORT["morph_count"],
    "glb_bytes": REPORT["glb_bytes"],
}, ensure_ascii=False))
print("JOINT_MORPHS_DONE")
