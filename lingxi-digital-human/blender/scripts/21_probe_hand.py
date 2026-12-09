# 探测：模型手部/手臂区域几何结构，判断是否存在可独立驱动的手指几何
import bpy
import json

BLEND = r"e:\ICT\Medical\lingxi-digital-human\blender\working\DH_ElderFemale.blend"
bpy.ops.wm.open_mainfile(filepath=BLEND)

obj = bpy.data.objects.get("DH_ElderFemale")
me = obj.data
skin_idx = None
for i, m in enumerate(me.materials):
    if m and m.name == "MAT_DH_Skin":
        skin_idx = i

# 手部候选区：皮肤面中 z 低于 0.80 的部分（手臂末端）
hand_verts = set()
hand_polys = 0
xs = []
zs = []
for p in me.polygons:
    if skin_idx is not None and p.material_index != skin_idx:
        continue
    if p.center.z > 0.80:
        continue
    hand_polys += 1
    for vi in p.vertices:
        hand_verts.add(vi)
for vi in hand_verts:
    v = me.vertices[vi].co
    xs.append(v.x)
    zs.append(v.z)

report = {
    "objects": [o.name for o in bpy.data.objects],
    "mesh_objects": [o.name for o in bpy.data.objects if o.type == "MESH"],
    "modifiers": [{"obj": o.name, "type": m.type, "name": m.name} for o in bpy.data.objects if o.type == "MESH" for m in o.modifiers],
    "vertex_groups": obj.vertex_groups.keys() if hasattr(obj, "vertex_groups") else [],
    "shape_keys": list(me.shape_keys.key_blocks.keys()) if me.shape_keys else [],
    "hand_polys": hand_polys,
    "hand_verts": len(hand_verts),
    "hand_x_range": [min(xs), max(xs)] if xs else None,
    "hand_z_range": [min(zs), max(zs)] if zs else None,
}

# 左/右手分别统计（x < -0.18 / x > 0.18）
for tag, cond in (("left", lambda x: x < -0.18), ("right", lambda x: x > 0.18)):
    vs = set()
    ps = 0
    for p in me.polygons:
        if skin_idx is not None and p.material_index != skin_idx:
            continue
        if p.center.z > 0.80:
            continue
        if not cond(p.center.x):
            continue
        ps += 1
        vs.update(p.vertices)
    coords = [me.vertices[vi].co for vi in vs]
    report[f"{tag}_hand"] = {
        "polys": ps,
        "verts": len(vs),
        "x": [min(c.x for c in coords), max(c.x for c in coords)] if coords else None,
        "y": [min(c.y for c in coords), max(c.y for c in coords)] if coords else None,
        "z": [min(c.z for c in coords), max(c.z for c in coords)] if coords else None,
    }

print("HAND_PROBE_JSON:" + json.dumps(report, ensure_ascii=False))

# 渲染左右手特写
scene = bpy.context.scene
scene.render.engine = "BLENDER_EEVEE"
scene.render.resolution_x = 800
scene.render.resolution_y = 800
scene.render.film_transparent = False

cam_data = bpy.data.cameras.new("ProbeCam")
cam_data.lens = 85
cam = bpy.data.objects.new("ProbeCam", cam_data)
scene.collection.objects.link(cam)
scene.camera = cam

light_data = bpy.data.lights.new("ProbeLight", type="SUN")
light_data.energy = 2.0
light = bpy.data.objects.new("ProbeLight", light_data)
scene.collection.objects.link(light)
light.rotation_euler = (0.7, 0.2, 0.4)

for tag, cx in (("left", -0.26), ("right", 0.26)):
    cam.location = (cx, -0.75, 0.72)
    cam.rotation_euler = (1.45, 0.0, 0.0)
    scene.render.filepath = rf"e:\ICT\Medical\lingxi-digital-human\blender\renders\probe_hand_{tag}.png"
    bpy.ops.render.render(write_still=True)

print("HAND_RENDER_DONE")
