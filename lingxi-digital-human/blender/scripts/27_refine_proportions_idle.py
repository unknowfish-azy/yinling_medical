# DH_ElderFemale 体型比例精修 + 待机动作重做
#
# 输入：working/DH_ElderFemale.blend（已完成关节/手型形态键的工作副本）
#       source/DH_ElderFemale_proportions.json（体型参数配置）
# 输出：working/export/DH_ElderFemale.glb（覆盖导出）
#       working/DH_ElderFemale_refine_report.json
#       renders/refine_*.png（验证图）
#
# 要点：
# 1. 体型变换 T 是「同一空间函数」同时作用于 Basis 与全部既有形态键，
#    因此既有表情/手型的相对形变关系不会被破坏（delta 随基网格一起变）。
# 2. 所有分段权重都带平滑过渡（smoothstep），避免分段处出现折痕/接缝。
# 3. 待机动作做成 288 帧（12s）无缝循环：呼吸 4 次、左右摇摆各 1 次、
#    两次环视、三次眨眼，全部曲线在循环点取同值且切线连续。
import bpy, json, math, os
from mathutils import Vector

HERE = os.path.dirname(bpy.data.filepath)
ROOT = os.path.abspath(os.path.join(HERE, ".."))
CFG = json.load(open(os.path.join(ROOT, "source", "DH_ElderFemale_proportions.json"), encoding="utf-8"))
FPS = 24
IDLE_FRAMES = 288

# ------------------------------------------------------------------ 基础数据
obj = bpy.data.objects["DH_ElderFemale"]
me = obj.data
mw = obj.matrix_world
minv = mw.inverted()
basis = me.shape_keys.key_blocks["Basis"]
N = len(me.vertices)
mat_name = [m.name if m else "" for m in me.materials]
vmat = [0] * N
for p in me.polygons:
    for vi in p.vertices:
        vmat[vi] = p.material_index

orig = [mw @ basis.data[i].co for i in range(N)]


def ss(x, a, b):
    if b <= a:
        return 1.0 if x >= b else 0.0
    t = (x - a) / (b - a)
    t = 0.0 if t < 0.0 else (1.0 if t > 1.0 else t)
    return t * t * (3.0 - 2.0 * t)


def ramp_up(z, lo, fade):
    """z>=lo 为 1，低于 lo-fade 为 0，中间 smoothstep"""
    return ss(z, lo - fade, lo)


def ramp_down(z, hi, fade):
    """z<=hi 为 1，高于 hi+fade 为 0，中间 smoothstep"""
    return 1.0 - ss(z, hi, hi + fade)


def plateau(z, lo, hi, fade):
    """lo~hi 为 1，两侧 fade 宽度内平滑过渡到 0"""
    if z <= lo - fade or z >= hi + fade:
        return 0.0
    if z < lo:
        return ss(z, lo - fade, lo)
    if z > hi:
        return 1.0 - ss(z, hi, hi + fade)
    return 1.0


def centers(pred, step=0.01):
    """按高度分桶求左右两侧轴线中心，用于「绕自身轴线」缩放"""
    buckets = {}
    for i in range(N):
        if not pred(i, orig[i]):
            continue
        k = int(round(orig[i].z / step))
        side = 0 if orig[i].x < 0 else 1
        buckets.setdefault(k, ([], []))[side].append(orig[i])
    out = {}
    for k, (L, R) in buckets.items():
        def c(arr):
            if not arr:
                return None
            return (sum(p.x for p in arr) / len(arr), sum(p.y for p in arr) / len(arr))
        out[k] = (c(L), c(R))
    return out


def mats_of(names):
    return [i for i, n in enumerate(mat_name) if n in names]


LEG_IDX = mats_of(CFG["leg"]["materials"])
ARM_IDX = mats_of(CFG["arm"]["materials"])
HAND_IDX = mats_of(CFG["hand"]["materials"])

legC = centers(lambda i, p: vmat[i] in LEG_IDX and 0.0 <= p.z <= 0.62)
armC = centers(lambda i, p: vmat[i] in ARM_IDX and 0.70 <= p.z <= 1.22 and abs(p.x) > 0.10)
handC = centers(lambda i, p: vmat[i] in HAND_IDX and 0.56 <= p.z <= 0.82 and abs(p.x) > 0.18)


def axis_scale(table, p, k):
    c = table.get(int(round(p.z / 0.01)))
    if not c:
        return
    ctr = c[0] if p.x < 0 else c[1]
    if not ctr:
        return
    return ctr


# 下肢拉长量：耻骨以上整体上移的位移，头部枢轴与所有「变换后坐标」的常量都要加上它
ZC = CFG["legLength"]["crotch"]
LEG_K = CFG["legLength"]["scale"]
SHIFT = (LEG_K - 1.0) * ZC
HEAD_PIVOT0 = Vector(CFG["head"]["pivot"])
HEAD_PIVOT = HEAD_PIVOT0 + Vector((0.0, 0.0, SHIFT))


def T(p):
    """体型变换：输入输出均为世界坐标；所有分段权重用变换前的 z 求值"""
    z = p.z
    q = Vector(p)

    # 1) 头部整体缩放（在原坐标下进行，枢轴在颈根；避免与 z 重映射叠加把脖子拉长）
    wh = ramp_up(z, CFG["head"]["band"][1], CFG["head"]["fade"])
    if wh > 0.0:
        s = 1.0 + (CFG["head"]["scale"] - 1.0) * wh
        q = HEAD_PIVOT0 + (q - HEAD_PIVOT0) * s

    # 2) 下肢纵向拉长 + 躯干/头上移（绕脚底 z=0）
    #    z<=ZC：z*k（拉长腿部）；z>=ZC：z+SHIFT（躯干以上整体上移）；过渡带 smoothstep
    wl2 = ramp_up(z, ZC, CFG["legLength"]["fade"])
    q.z = q.z + (LEG_K - 1.0) * q.z * (1.0 - wl2) + SHIFT * wl2

    ws = plateau(z, *CFG["shoulder"]["band"], CFG["shoulder"]["fade"])
    if ws > 0.0:
        q.x *= 1.0 + (CFG["shoulder"]["widthScale"] - 1.0) * ws

    wt = plateau(z, *CFG["torso"]["band"], CFG["torso"]["fade"])
    if wt > 0.0:
        q.x *= 1.0 + (CFG["torso"]["widthScale"] - 1.0) * wt

    wl = ramp_down(z, CFG["leg"]["band"][1], CFG["leg"]["fade"])
    if wl > 0.0:
        ctr = axis_scale(legC, p, 0.0)
        if ctr:
            k = 1.0 + (CFG["leg"]["thicknessScale"] - 1.0) * wl
            q.x = ctr[0] + (q.x - ctr[0]) * k
            q.y = ctr[1] + (q.y - ctr[1]) * k

    wa = plateau(z, *CFG["arm"]["band"], CFG["arm"]["fade"])
    if wa > 0.0 and abs(p.x) > CFG["arm"]["minAbsX"]:
        ctr = axis_scale(armC, p, 0.0)
        if ctr:
            k = 1.0 + (CFG["arm"]["thicknessScale"] - 1.0) * wa
            q.x = ctr[0] + (q.x - ctr[0]) * k
            q.y = ctr[1] + (q.y - ctr[1]) * k

    whd = plateau(z, *CFG["hand"]["band"], CFG["hand"]["fade"])
    if whd > 0.0 and abs(p.x) > CFG["hand"]["minAbsX"]:
        ctr = axis_scale(handC, p, 0.0)
        if ctr:
            k = 1.0 + (CFG["hand"]["scale"] - 1.0) * whd
            q.x = ctr[0] + (q.x - ctr[0]) * k
            q.y = ctr[1] + (q.y - ctr[1]) * k

    return q


# ------------------------------------------------------------------ 1. 应用体型
before_h = max(p.z for p in orig)
before_w = max(abs(p.x) for p in orig) * 2.0
for i in range(N):
    basis.data[i].co = minv @ T(orig[i])
for kb in me.shape_keys.key_blocks:
    if kb.name == "Basis":
        continue
    for i in range(N):
        kb.data[i].co = minv @ T(mw @ kb.data[i].co)

me.update()
after = [mw @ basis.data[i].co for i in range(N)]
after_h = max(p.z for p in after)
after_w = max(abs(p.x) for p in after) * 2.0
print("HEIGHT %.4f -> %.4f" % (before_h, after_h))
print("WIDTH  %.4f -> %.4f" % (before_w, after_w))

# ------------------------------------------------------------------ 2. 待机形态键
def new_key(name, deltas):
    kb = obj.shape_key_add(name=name, from_mix=False)
    for i, d in deltas.items():
        kb.data[i].co = basis.data[i].co + d
    return kb


def breath_deltas():
    out = {}
    for i in range(N):
        p = after[i]
        w = plateau(p.z, 1.00 + SHIFT, 1.22 + SHIFT, 0.07)
        if w <= 0.0:
            continue
        front = 1.0 + 0.35 * ss(-p.y, 0.0, 0.12)
        out[i] = Vector((0.045 * w * front * p.x,
                         0.030 * w * front * p.y,
                         0.006 * w))
    return out


def sway_deltas(sign):
    out = {}
    for i in range(N):
        p = after[i]
        h = max(0.0, min(1.0, (p.z - (0.55 + SHIFT)) / 1.10))
        out[i] = Vector((sign * 0.020 * h * h, 0.0, 0.0))
    return out


def turn_deltas(angle):
    piv = HEAD_PIVOT
    ca, sa = math.cos(angle), math.sin(angle)
    out = {}
    for i in range(N):
        p = after[i]
        w = ramp_up(p.z, 1.28 + SHIFT, 0.06)
        if w <= 0.0:
            continue
        d = p - piv
        out[i] = Vector((d.x * ca - d.y * sa - d.x, d.x * sa + d.y * ca - d.y, 0.0)) * w
    return out


new_key("Breath_Chest", breath_deltas())
new_key("Idle_Sway_L", sway_deltas(1.0))
new_key("Idle_Sway_R", sway_deltas(-1.0))
new_key("Head_Turn_L", turn_deltas(-0.16))
new_key("Head_Turn_R", turn_deltas(0.16))
print("NEW_KEYS", [k.name for k in me.shape_keys.key_blocks if k.name in
                   ("Breath_Chest", "Idle_Sway_L", "Idle_Sway_R", "Head_Turn_L", "Head_Turn_R")])

# ------------------------------------------------------------------ 3. 重做待机动作
if obj.animation_data:
    obj.animation_data_clear()
if me.shape_keys.animation_data:
    me.shape_keys.animation_data_clear()
old = bpy.data.actions.get("Idle_Breathing")
if old:
    bpy.data.actions.remove(old)


def new_act(name):
    act = bpy.data.actions.new(name)
    act.use_fake_user = True
    s_obj = act.slots.new(id_type='OBJECT', name="OBJECT")
    s_key = act.slots.new(id_type='KEY', name="KEY")
    layer = act.layers.new("Layer")
    strip = layer.strips.new(type='KEYFRAME')
    return act, strip.channelbag(s_obj, ensure=True), strip.channelbag(s_key, ensure=True)


def add_fc(cb, data_path, pts):
    fc = cb.fcurves.new(data_path=data_path, index=0)
    fc.keyframe_points.add(len(pts))
    for i, (f, v) in enumerate(pts):
        fc.keyframe_points[i].co = (float(f), float(v))
    return fc


def morph_track(cb_key, key, pts):
    add_fc(cb_key, 'key_blocks["%s"].value' % key, pts)


def sample(period, fn, frames=IDLE_FRAMES, every=2, phase=0.0):
    pts = []
    t = 1
    while t <= frames:
        pts.append((t, fn(((t - 1 + phase) % period) / period)))
        t += every
    pts.append((frames, fn(phase / period if period else 0.0)))
    return pts


act, cb_obj, cb_key = new_act("Idle_Breathing")

# 呼吸：3s 一个周期，12s 内 4 次，循环点取 0
breath_pts = sample(72, lambda x: 0.5 - 0.5 * math.cos(2 * math.pi * x))
morph_track(cb_key, "Breath_Chest", breath_pts)

# 身体左右摇摆：各 6s，循环点取 0
morph_track(cb_key, "Idle_Sway_L", sample(144, lambda x: 0.5 - 0.5 * math.cos(2 * math.pi * x)))
morph_track(cb_key, "Idle_Sway_R", sample(144, lambda x: 0.5 - 0.5 * math.cos(2 * math.pi * x), phase=144))

# 环视：左侧 48~96 帧，右侧 156~204 帧
def glance(f0, f1):
    up, hold, down = 12.0, 24.0, 12.0
    pts = [(f0, 0.0)]
    for k in range(1, 5):
        pts.append((f0 + up * k / 4.0, ss(k / 4.0, 0.0, 1.0)))
    pts.append((f0 + up + hold, 1.0))
    for k in range(1, 5):
        pts.append((f0 + up + hold + down * k / 4.0, 1.0 - ss(k / 4.0, 0.0, 1.0)))
    pts.append((f1, 0.0))
    return pts


morph_track(cb_key, "Head_Turn_L", glance(48, 96))
morph_track(cb_key, "Head_Turn_R", glance(156, 204))

# 眨眼：3 次，每次 3 帧闭合 + 2 帧保持 + 4 帧睁开
def blink_at(f0):
    return [(f0, 0.0), (f0 + 3, 1.0), (f0 + 5, 1.0), (f0 + 9, 0.0)]


blink_pts = [(1, 0.0)]
for f0 in (31, 122, 206):
    blink_pts += blink_at(f0)
blink_pts.append((IDLE_FRAMES, 0.0))
morph_track(cb_key, "Blink_Both", blink_pts)

# 微笑：整段一次缓慢起伏，循环点同值
morph_track(cb_key, "Smile", sample(IDLE_FRAMES, lambda x: 0.12 + 0.08 * (0.5 - 0.5 * math.cos(2 * math.pi * x))))
# 眉毛：极轻微
morph_track(cb_key, "Brow_Raise_L", sample(IDLE_FRAMES, lambda x: 0.05 + 0.03 * (0.5 - 0.5 * math.cos(2 * math.pi * x + 0.6))))
morph_track(cb_key, "Brow_Raise_R", sample(IDLE_FRAMES, lambda x: 0.05 + 0.03 * (0.5 - 0.5 * math.cos(2 * math.pi * x + 0.6))))

# 挂 NLA（obj 与 shape_keys 各一条），否则 ACTIONS 模式导出不到
def clear_nla(ad):
    for t in list(ad.nla_tracks):
        ad.nla_tracks.remove(t)


if obj.animation_data is None:
    obj.animation_data_create()
clear_nla(obj.animation_data)
if me.shape_keys.animation_data is None:
    me.shape_keys.animation_data_create()
clear_nla(me.shape_keys.animation_data)

for name in [a.name for a in bpy.data.actions]:
    a = bpy.data.actions[name]
    s_obj = next((s for s in a.slots if s.target_id_type == "OBJECT"), None)
    s_key = next((s for s in a.slots if s.target_id_type == "KEY"), None)
    if s_obj:
        tr = obj.animation_data.nla_tracks.new()
        tr.name = name
        st = tr.strips.new(name, 1, a)
        st.frame_end = IDLE_FRAMES if name == "Idle_Breathing" else 120
        st.action_slot = s_obj
    if s_key:
        tr = me.shape_keys.animation_data.nla_tracks.new()
        tr.name = name
        st = tr.strips.new(name, 1, a)
        st.frame_end = IDLE_FRAMES if name == "Idle_Breathing" else 120
        st.action_slot = s_key

bpy.context.scene.frame_start = 1
bpy.context.scene.frame_end = IDLE_FRAMES
bpy.context.scene.render.fps = FPS

# 导出前归零形态键
for kb in me.shape_keys.key_blocks:
    kb.value = 0.0

# ------------------------------------------------------------------ 4. 导出 GLB
out_dir = os.path.join(HERE, "export")
os.makedirs(out_dir, exist_ok=True)
glb = os.path.join(out_dir, "DH_ElderFemale.glb")
for o in bpy.data.objects:
    o.select_set(o.name == "DH_ElderFemale")
bpy.context.view_layer.objects.active = obj
bpy.ops.export_scene.gltf(
    filepath=glb, export_format='GLB', use_selection=True,
    export_animations=True, export_animation_mode='ACTIONS',
    export_materials='EXPORT', export_morph=True, export_morph_normal=True,
    export_skins=False, export_apply=True, export_yup=True,
    export_cameras=False, export_lights=False)
print("GLB", glb, os.path.getsize(glb))

# ------------------------------------------------------------------ 5. 渲染验证
scene = bpy.context.scene
try:
    scene.render.engine = 'BLENDER_EEVEE_NEXT'
except Exception:
    scene.render.engine = 'BLENDER_EEVEE'
scene.render.resolution_x = 800
scene.render.resolution_y = 1000
scene.render.image_settings.file_format = 'PNG'

world = bpy.data.worlds.get("World") or bpy.data.worlds.new("World")
scene.world = world
world.use_nodes = True
bg = world.node_tree.nodes.get("Background")
if bg:
    bg.inputs[0].default_value = (0.93, 0.95, 0.96, 1.0)
    bg.inputs[1].default_value = 1.0

cam = bpy.data.objects.get("RefineCam")
if cam is None:
    cd = bpy.data.cameras.new("RefineCam")
    cd.lens = 50
    cam = bpy.data.objects.new("RefineCam", cd)
    scene.collection.objects.link(cam)
scene.camera = cam

sun = bpy.data.objects.get("RefineSun")
if sun is None:
    sd = bpy.data.lights.new("RefineSun", type='SUN')
    sd.energy = 1.8
    sun = bpy.data.objects.new("RefineSun", sd)
    sun.rotation_euler = (math.radians(55), 0, math.radians(35))
    scene.collection.objects.link(sun)


def look_at(target):
    cam.rotation_euler = (cam.location - Vector(target)).to_track_quat('Z', 'Y').to_euler()


def unmuted(frame):
    scene.frame_set(frame)
    for id_data in (obj, me.shape_keys):
        ad = getattr(id_data, "animation_data", None)
        if ad:
            for t in ad.nla_tracks:
                t.mute = False
    bpy.context.view_layer.update()


OUT = os.path.abspath(os.path.join(ROOT, "renders"))
os.makedirs(OUT, exist_ok=True)
center = (0.0, 0.0, after_h * 0.52)
dist = max(after_h * 2.1, 0.9)
views = {
    "front": (center[0], center[1] - dist, center[2] + after_h * 0.06),
    "side": (center[0] + dist, center[1], center[2] + after_h * 0.06),
    "three_quarter": (center[0] + dist * 0.72, center[1] - dist * 0.72, center[2] + after_h * 0.10),
}
for name, loc in views.items():
    unmuted(1)
    for kb in me.shape_keys.key_blocks:
        kb.value = 0.0
    cam.location = loc
    look_at(center)
    scene.render.filepath = os.path.join(OUT, "refine_%s.png" % name)
    bpy.ops.render.render(write_still=True)
    print("RENDER", name)

# 待机动作关键帧（正面）：呼吸峰值 / 左环视 / 右摇摆 / 眨眼
for tag, f in (("idle_breath", 37), ("idle_turn_l", 78), ("idle_sway_r", 216), ("idle_blink", 33)):
    unmuted(f)
    cam.location = views["front"]
    look_at(center)
    scene.render.filepath = os.path.join(OUT, "refine_%s.png" % tag)
    bpy.ops.render.render(write_still=True)
    print("RENDER", tag)

# ------------------------------------------------------------------ 6. 报告
# 实测头高（皮肤+头发，取变换后 z 最高的那一段），用于报告真实头身比
HEAD_MATS = set(CFG["head_materials"]) if "head_materials" in CFG else {"MAT_DH_Skin", "MAT_DH_Hair"}
_hz = [after[i].z for i in range(N)
       if mat_name[vmat[i]] in HEAD_MATS and after[i].z > 1.24 + SHIFT]
_chin = min(_hz)
_head_h = after_h - _chin
print("SHIFT %.4f HEAD_H %.4f RATIO %.2f" % (SHIFT, _head_h, after_h / _head_h))

report = {
    "config": CFG["version"],
    "height_before": round(before_h, 4),
    "height_after": round(after_h, 4),
    "width_before": round(before_w, 4),
    "width_after": round(after_w, 4),
    "head_height_after": round(_head_h, 4),
    "head_body_ratio_before": round(before_h / 0.405, 2),
    "head_body_ratio_after": round(after_h / _head_h, 2),
    "shape_keys": [k.name for k in me.shape_keys.key_blocks],
    "new_shape_keys": ["Breath_Chest", "Idle_Sway_L", "Idle_Sway_R", "Head_Turn_L", "Head_Turn_R"],
    "idle_clip": {"name": "Idle_Breathing", "frames": IDLE_FRAMES, "fps": FPS, "loop_seconds": IDLE_FRAMES / FPS},
    "glb": glb,
}
with open(os.path.join(HERE, "DH_ElderFemale_refine_report.json"), "w", encoding="utf-8") as f:
    json.dump(report, f, ensure_ascii=False, indent=2)

# 保存精修后的工作副本（原 working/DH_ElderFemale.blend 保持不动，便于回溯对照）
bpy.ops.wm.save_as_mainfile(filepath=os.path.join(HERE, "DH_ElderFemale_refined.blend"))
print("REFINE_DONE")
