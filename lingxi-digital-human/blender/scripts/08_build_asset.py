# DH_ElderFemale 资产构建：材质规范化、表情键扩展、动画补全、GLB 导出
# 依据：灵犀守护_DH_ElderFemale建模动画与前端集成技术方案_V2.1
# 输入：working/DH_ElderFemale.blend（source 的副本）
#
# 关键实现约束（Blender 5.3）：
# 1. 材质槽必须原位替换；`mesh.materials.clear()` 会把所有多边形 material_index 重置为 0，
#    导致导出只剩 1 个材质 / 1 个 primitive。
# 2. 形态键关键帧写入的是 Key 数据块自身的 animation_data，不跟随 obj.animation_data.action；
#    因此动画必须用 `strip.channelbag(slot, ensure=True)` 直接构建 fcurve，才能把
#    形态键轨道与物体轨道放进同一个 action。
import bpy, json, math, os
from mathutils import Vector

BLEND = bpy.data.filepath
WORK_DIR = os.path.dirname(BLEND)
REPORT = {}

obj = bpy.data.objects["DH_ElderFemale"]
me = obj.data
mw = obj.matrix_world
basis = me.shape_keys.key_blocks["Basis"]

def W(i):
    return mw @ basis.data[i].co

# ---------------------------------------------------------------- 1. 材质规范化
PLAN_MATS = {
    "MAT_DH_Skin":        {"color": (0.96, 0.82, 0.72), "rough": 0.55, "metal": 0.0},
    "MAT_DH_Hair":        {"color": (0.85, 0.83, 0.80), "rough": 0.65, "metal": 0.0},
    "MAT_DH_Cloth":       {"color": (0.94, 0.89, 0.85), "rough": 0.85, "metal": 0.0},
    "MAT_DH_Cloth_Teal":  {"color": (0.55, 0.65, 0.63), "rough": 0.85, "metal": 0.0},
    "MAT_DH_Shoe":        {"color": (0.90, 0.88, 0.84), "rough": 0.60, "metal": 0.0},
    "MAT_DH_EyeWhite":    {"color": (0.98, 0.98, 0.96), "rough": 0.35, "metal": 0.0},
    "MAT_DH_Iris":        {"color": (0.30, 0.22, 0.18), "rough": 0.35, "metal": 0.0},
}
# 方案未列但为保留现有外观所必需（腮红、眼镜框），作为扩展材质保留并登记
KEEP_MATS = {
    "MAT_DH_Cheek":     {"color": (0.95, 0.65, 0.60), "rough": 0.60, "metal": 0.0},
    "MAT_DH_Accessory": {"color": (0.72, 0.68, 0.60), "rough": 0.35, "metal": 0.7},
}
SLOT_MAP = {
    "DH_Skin": "MAT_DH_Skin",
    "DH_Cheek": "MAT_DH_Cheek",
    "DH_EyeWhite": "MAT_DH_EyeWhite",
    "DH_Eye": "MAT_DH_Iris",
    "DH_Hair": "MAT_DH_Hair",
    "DH_Frame": "MAT_DH_Accessory",
    "DH_Cardigan": "MAT_DH_Cloth_Teal",
    "DH_Shirt": "MAT_DH_Cloth",
    "DH_Pants": "MAT_DH_Cloth_Teal",
    "DH_Shoe": "MAT_DH_Shoe",
}
ALL_MATS = dict(PLAN_MATS)
ALL_MATS.update(KEEP_MATS)

old_slot_names = [m.name if m else None for m in me.materials]

# 目标槽顺序：按旧槽出现顺序去重（Cardigan / Pants 共用 MAT_DH_Cloth_Teal）
new_order = []
for old in old_slot_names:
    nm = SLOT_MAP.get(old)
    if nm and nm not in new_order:
        new_order.append(nm)

idx_map = {}
for p in me.polygons:
    old = old_slot_names[p.material_index]
    nm = SLOT_MAP.get(old)
    idx_map[p.index] = new_order.index(nm) if nm else 0
for p in me.polygons:
    p.material_index = idx_map[p.index]

def configure_mat(nm):
    m = bpy.data.materials.get(nm) or bpy.data.materials.new(nm)
    m.use_nodes = True
    spec = ALL_MATS[nm]
    bsdf = None
    for n in m.node_tree.nodes:
        if n.type == 'BSDF_PRINCIPLED':
            bsdf = n
            break
    if bsdf is None:
        bsdf = m.node_tree.nodes.new('ShaderNodeBsdfPrincipled')
        out = m.node_tree.nodes.get('Material Output') or m.node_tree.nodes.new('ShaderNodeOutputMaterial')
        m.node_tree.links.new(bsdf.outputs['BSDF'], out.inputs['Surface'])
    bsdf.inputs['Base Color'].default_value = (*spec["color"], 1.0)
    bsdf.inputs['Roughness'].default_value = spec["rough"]
    bsdf.inputs['Metallic'].default_value = spec["metal"]
    m.diffuse_color = (*spec["color"], 1.0)
    return m

# 原位替换槽位内容，再裁掉多余槽，保持多边形索引不变
for i, nm in enumerate(new_order):
    if i < len(me.materials):
        me.materials[i] = configure_mat(nm)
    else:
        me.materials.append(configure_mat(nm))
while len(me.materials) > len(new_order):
    me.materials.pop(index=len(me.materials) - 1)

REPORT["materials"] = [m.name for m in me.materials]
print("MATS", REPORT["materials"])

# ---------------------------------------------------------------- 2. 表情键
def mask_of(key_name, thresh=1e-5):
    kb = me.shape_keys.key_blocks[key_name]
    out = {}
    for i in range(len(me.vertices)):
        d = kb.data[i].co - basis.data[i].co
        if d.length > thresh:
            out[i] = d.copy()
    return out

mouth_open = mask_of("Mouth_Open")
mouth_smile = mask_of("Mouth_Smile")
blink = mask_of("Blink")
brow = mask_of("Brow_Raise")
mouth_mask = dict(mouth_open)
for i, d in mouth_smile.items():
    mouth_mask[i] = mouth_mask.get(i, Vector((0, 0, 0))) + d * 0.5

# 腮红顶点
cheek_idx = set()
for p in me.polygons:
    if me.materials[p.material_index] and me.materials[p.material_index].name == "MAT_DH_Cheek":
        cheek_idx.update(p.vertices)

# 重命名既有键（先取遮罩再改名）
me.shape_keys.key_blocks["Mouth_Smile"].name = "Smile"
me.shape_keys.key_blocks["Blink"].name = "Blink_Both"

def make_key(name, deltas):
    kb = obj.shape_key_add(name=name, from_mix=False)
    for i, d in deltas.items():
        kb.data[i].co = basis.data[i].co + d
    return kb

def split_lr(mask, t=0.004):
    L, R = {}, {}
    for i, d in mask.items():
        x = W(i).x
        if x < -t:
            L[i] = d.copy()
        elif x > t:
            R[i] = d.copy()
    return L, R

bl, br = split_lr(blink)
make_key("Blink_L", bl)
make_key("Blink_R", br)

bl2, br2 = split_lr(brow)
make_key("Brow_Raise_L", bl2)
make_key("Brow_Raise_R", br2)

# 皱眉：眉部向内下
frown = {}
for i in brow:
    x = W(i).x
    frown[i] = Vector((-math.copysign(0.004, x), 0.0015, -0.013))
make_key("Brow_Frown", frown)

wide = {}
for i in mouth_mask:
    x = W(i).x
    wide[i] = Vector((math.copysign(0.008, x), -0.002, 0.0))
make_key("Mouth_Wide", wide)

mou = {}
for i in mouth_mask:
    x = W(i).x
    mou[i] = Vector((-math.copysign(0.006, x), -0.0045, 0.0))
make_key("Mouth_O", mou)

mclose = {}
for i in mouth_mask:
    mclose[i] = Vector((0.0, -0.001, 0.006))
make_key("Mouth_Close", mclose)

cheek_up = {}
for i in cheek_idx:
    x = W(i).x
    cheek_up[i] = Vector((-math.copysign(0.002, x), -0.003, 0.008))
make_key("Cheek_Raise", cheek_up)

jaw = {}
for i in mouth_mask:
    if W(i).z < 1.372:
        jaw[i] = Vector((0.0, 0.0, 0.0))
for i in range(len(me.vertices)):
    p = W(i)
    if 1.275 < p.z < 1.368 and p.y < -0.05 and abs(p.x) < 0.095:
        jaw.setdefault(i, Vector((0, 0, 0)))
jaw_open = {i: Vector((0.0, -0.003, -0.020)) for i in jaw}
make_key("Jaw_Open", jaw_open)

# 删除合并的 Brow_Raise（已拆分为 L/R）
obj.shape_key_remove(me.shape_keys.key_blocks["Brow_Raise"])

REPORT["shape_keys"] = [k.name for k in me.shape_keys.key_blocks]
print("KEYS", REPORT["shape_keys"])

# ---------------------------------------------------------------- 3. 动画
# 清掉旧 action 与 Key 数据块上残留的 animation_data，避免引用悬空
if obj.animation_data:
    obj.animation_data_clear()
if me.shape_keys and me.shape_keys.animation_data:
    me.shape_keys.animation_data_clear()
for a in list(bpy.data.actions):
    bpy.data.actions.remove(a)

def new_act(name):
    """显式创建 OBJECT + KEY 双 slot 的 slotted action，并返回两个 channelbag。"""
    act = bpy.data.actions.new(name)
    act.use_fake_user = True
    s_obj = act.slots.new(id_type='OBJECT', name="OBJECT")
    s_key = act.slots.new(id_type='KEY', name="KEY")
    layer = act.layers.new("Layer")
    strip = layer.strips.new(type='KEYFRAME')
    cb_obj = strip.channelbag(s_obj, ensure=True)
    cb_key = strip.channelbag(s_key, ensure=True)
    return act, cb_obj, cb_key

def add_fc(cb, data_path, index, pts):
    fc = cb.fcurves.new(data_path=data_path, index=index)
    fc.keyframe_points.add(len(pts))
    for i, (f, v) in enumerate(pts):
        fc.keyframe_points[i].co = (float(f), float(v))
    return fc

def morph_track(cb_key, key, pts):
    add_fc(cb_key, 'key_blocks["%s"].value' % key, 0, pts)

def rot_track(cb_obj, index, pts):
    add_fc(cb_obj, "rotation_euler", index, pts)

BLINK = [(1, 0), (5, 1), (9, 0)]

CLIPS = [
    ("Idle_Breathing", {
        "morph": {
            "Smile": [(1, 0.10), (60, 0.18), (120, 0.10)],
            "Blink_Both": BLINK + [(70, 0), (74, 1), (78, 0)],
            "Brow_Raise_L": [(1, 0.05), (120, 0.05)],
            "Brow_Raise_R": [(1, 0.05), (120, 0.05)],
        },
        "rot": {},
    }),
    ("Blink", {
        "morph": {"Blink_Both": [(1, 0), (4, 1), (8, 0), (15, 0)]},
        "rot": {},
    }),
    ("Listen", {
        "morph": {
            "Brow_Raise_L": [(1, 0), (30, 0.35), (60, 0.20), (90, 0)],
            "Brow_Raise_R": [(1, 0), (30, 0.35), (60, 0.20), (90, 0)],
            "Smile": [(1, 0.15), (90, 0.15)],
            "Blink_Both": [(40, 0), (44, 1), (48, 0)],
        },
        "rot": {},
    }),
    ("Think", {
        "morph": {
            "Brow_Frown": [(1, 0), (40, 0.55), (120, 0.40)],
            "Mouth_Close": [(1, 0.2), (120, 0.2)],
            "Blink_Both": [(60, 0), (64, 1), (68, 0)],
        },
        "rot": {},
    }),
    ("Speak", {
        "morph": {
            "Mouth_Open": [(1, 0.10), (15, 0.55), (30, 0.20), (45, 0.65), (60, 0.30), (75, 0.55), (90, 0.10)],
            "Jaw_Open": [(1, 0.0), (15, 0.25), (45, 0.30), (90, 0.0)],
            "Blink_Both": [(25, 0), (28, 1), (31, 0), (60, 0), (63, 1), (66, 0)],
        },
        "rot": {},
    }),
    ("Greet", {
        "morph": {
            "Smile": [(1, 0.0), (15, 0.90), (45, 0.90), (60, 0.0)],
            "Cheek_Raise": [(1, 0.0), (20, 0.5), (50, 0.4), (60, 0.0)],
            "Blink_Both": [(18, 0), (22, 1), (26, 0)],
            "Brow_Raise_L": [(1, 0.0), (15, 0.3), (45, 0.3), (60, 0.0)],
            "Brow_Raise_R": [(1, 0.0), (15, 0.3), (45, 0.3), (60, 0.0)],
        },
        "rot": {0: [(1, 0.0), (18, -0.06), (34, -0.06), (50, 0.0), (60, 0.0)]},
    }),
    ("Gentle_Smile", {
        "morph": {
            "Smile": [(1, 0.40), (60, 0.85), (120, 0.40)],
            "Cheek_Raise": [(1, 0.20), (60, 0.55), (120, 0.20)],
            "Blink_Both": [(30, 0), (34, 1), (38, 0), (90, 0), (94, 1), (98, 0)],
        },
        "rot": {},
    }),
    ("Concerned", {
        "morph": {
            "Brow_Frown": [(1, 0.0), (30, 0.85), (90, 0.60)],
            "Brow_Raise_L": [(1, 0.0), (30, 0.25), (90, 0.20)],
            "Brow_Raise_R": [(1, 0.0), (30, 0.25), (90, 0.20)],
            "Mouth_Close": [(1, 0.30), (90, 0.30)],
            "Blink_Both": [(45, 0), (49, 1), (53, 0)],
        },
        "rot": {},
    }),
    ("Nod", {
        "morph": {
            "Brow_Raise_L": [(1, 0.0), (10, 0.25), (20, 0.0), (30, 0.25), (40, 0.0), (45, 0.0)],
            "Brow_Raise_R": [(1, 0.0), (10, 0.25), (20, 0.0), (30, 0.25), (40, 0.0), (45, 0.0)],
            "Smile": [(1, 0.20), (45, 0.20)],
            "Blink_Both": [(20, 0), (23, 1), (26, 0)],
        },
        "rot": {0: [(1, 0.0), (10, -0.07), (20, 0.0), (30, -0.07), (40, 0.0), (45, 0.0)]},
    }),
]

for name, spec in CLIPS:
    act, cb_obj, cb_key = new_act(name)
    for key, pts in spec["morph"].items():
        morph_track(cb_key, key, pts)
    for axis, pts in spec["rot"].items():
        rot_track(cb_obj, axis, pts)

# 关键：Blender 5.3 的 glTF 导出器在 ACTIONS 模式下只从「当前激活 action + NLA 轨道」
# 收集动画，直接建好的 action 不会被导出。因此在 obj 与 shape_keys 上各建一组同名 NLA 轨道。
def clear_nla(ad):
    for t in list(ad.nla_tracks):
        ad.nla_tracks.remove(t)

if obj.animation_data is None:
    obj.animation_data_create()
clear_nla(obj.animation_data)
if me.shape_keys is None:
    raise RuntimeError("缺少形态键")
if me.shape_keys.animation_data is None:
    me.shape_keys.animation_data_create()
clear_nla(me.shape_keys.animation_data)

for name, _spec in CLIPS:
    act = bpy.data.actions[name]
    s_obj = next(s for s in act.slots if s.target_id_type == "OBJECT")
    s_key = next(s for s in act.slots if s.target_id_type == "KEY")

    tr_o = obj.animation_data.nla_tracks.new()
    tr_o.name = name
    st_o = tr_o.strips.new(name, 1, act)
    st_o.frame_end = 120
    st_o.action_slot = s_obj

    tr_k = me.shape_keys.animation_data.nla_tracks.new()
    tr_k.name = name
    st_k = tr_k.strips.new(name, 1, act)
    st_k.frame_end = 120
    st_k.action_slot = s_key

REPORT["actions"] = [a.name for a in bpy.data.actions]
print("ACTIONS", REPORT["actions"])

# 场景帧范围
bpy.context.scene.frame_start = 1
bpy.context.scene.frame_end = 120

# ---------------------------------------------------------------- 4. 统计
deps = bpy.context.evaluated_depsgraph_get()
eo = obj.evaluated_get(deps)
tmp = eo.to_mesh()
tmp.calc_loop_triangles()
REPORT["triangles"] = len(tmp.loop_triangles)
REPORT["vertices"] = len(me.vertices)
REPORT["uv_layers"] = [u.name for u in me.uv_layers]
eo.to_mesh_clear()
REPORT["dimensions"] = list(obj.dimensions)

# ---------------------------------------------------------------- 5. 导出前归零形态键
for kb in me.shape_keys.key_blocks:
    kb.value = 0.0

# ---------------------------------------------------------------- 6. 导出 GLB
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
print("GLB", glb_path, os.path.getsize(glb_path))

with open(os.path.join(WORK_DIR, "DH_ElderFemale_build_report.json"), "w", encoding="utf-8") as f:
    json.dump(REPORT, f, ensure_ascii=False, indent=2)

# ---------------------------------------------------------------- 7. 保存工作副本
bpy.ops.wm.save_as_mainfile(filepath=BLEND)
print("SAVED", BLEND)
print("BUILD_REPORT_DONE")
