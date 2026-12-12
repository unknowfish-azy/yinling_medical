# 绑定后姿势渲染：逐 clip 输出正面/四分之三视图，检查蒙皮是否有扭曲、穿模
# 用法：blender -b working/DH_ElderFemale_rigged.blend -P scripts/34_render_rig_poses.py
import bpy
import os
import math
from mathutils import Vector

obj = bpy.data.objects["DH_ElderFemale"]
rig = bpy.data.objects["DH_ElderFemale_Rig"]
sk = obj.data.shape_keys

scene = bpy.context.scene
try:
    scene.render.engine = 'BLENDER_EEVEE_NEXT'
except Exception:
    scene.render.engine = 'BLENDER_EEVEE'
scene.render.resolution_x = 720
scene.render.resolution_y = 900
scene.render.image_settings.file_format = 'PNG'
try:
    scene.view_settings.view_transform = 'Standard'
except Exception:
    pass

world = bpy.data.worlds.get("World") or bpy.data.worlds.new("World")
scene.world = world
world.use_nodes = True
bg = world.node_tree.nodes.get("Background")
if bg:
    bg.inputs[0].default_value = (0.93, 0.95, 0.96, 1.0)
    bg.inputs[1].default_value = 0.5

for o in list(bpy.data.objects):
    if o.type in {'LIGHT', 'CAMERA'}:
        bpy.data.objects.remove(o, do_unlink=True)

cd = bpy.data.cameras.new("PoseCam")
cd.lens = 45
cam = bpy.data.objects.new("PoseCam", cd)
scene.collection.objects.link(cam)
scene.camera = cam

sd = bpy.data.lights.new("PoseSun", type='SUN')
sd.energy = 1.1
sun = bpy.data.objects.new("PoseSun", sd)
sun.rotation_euler = (math.radians(55), 0, math.radians(35))
scene.collection.objects.link(sun)

fill = bpy.data.lights.new("PoseFill", type='SUN')
fill.energy = 0.35
fill_obj = bpy.data.objects.new("PoseFill", fill)
fill_obj.rotation_euler = (math.radians(70), 0, math.radians(-120))
scene.collection.objects.link(fill_obj)

center = (0.0, 0.0, 0.85)
dist = 3.4


def look_at(target):
    cam.rotation_euler = (cam.location - Vector(target)).to_track_quat('Z', 'Y').to_euler()


def solo_clip(name):
    """后台模式下 NLA 不参与求值，直接把 action + 槽位挂到骨架与形态键上。"""
    act = bpy.data.actions[name]
    s_obj = next(s for s in act.slots if s.target_id_type == "OBJECT")
    s_key = next(s for s in act.slots if s.target_id_type == "KEY")
    # 先清掉上一段 clip 遗留的未打关键帧骨骼姿态，避免姿势叠加
    for pb in rig.pose.bones:
        pb.location = (0, 0, 0)
        pb.rotation_euler = (0, 0, 0)
        pb.rotation_quaternion = (1, 0, 0, 0)
        pb.scale = (1, 1, 1)
    for kb in sk.key_blocks:
        kb.value = 0.0
    for id_data, slot in ((rig, s_obj), (sk, s_key)):
        ad = id_data.animation_data
        for t in ad.nla_tracks:
            t.mute = True
        ad.action = act
        ad.action_slot = slot


OUT = os.path.abspath(os.path.join(os.path.dirname(bpy.data.filepath), "..", "renders"))
os.makedirs(OUT, exist_ok=True)

POSES = [
    ("Idle_Breathing", 60),
    ("Listen", 30),
    ("Greet", 22),
    ("Nod", 10),
    ("Remind", 30),
    ("Speak", 15),
    ("Think", 60),
]

for name, frame in POSES:
    solo_clip(name)
    scene.frame_set(frame)
    for view, offset in (("front", (0, -dist, 0.05)), ("three_quarter", (dist * 0.62, -dist * 0.8, 0.1))):
        cam.location = (center[0] + offset[0], center[1] + offset[1], center[2] + offset[2])
        look_at(center)
        scene.render.filepath = os.path.join(OUT, "rig_%s_%s.png" % (name.lower(), view))
        bpy.ops.render.render(write_still=True)
    print("POSE", name, frame)

print("POSE_DONE")