# 同机位对比渲染：对任意 blend 输出正/侧/3-4 视图，布光与 15_render_checks 一致
# 用法：blender -b <blend> -P 28_compare_render.py -- <out_prefix>
import bpy, os, sys, math
from mathutils import Vector

argv = sys.argv[sys.argv.index("--") + 1:] if "--" in sys.argv else []
PREFIX = argv[0] if argv else "cmp"

obj = bpy.data.objects["DH_ElderFemale"]
me = obj.data
sk = me.shape_keys

scene = bpy.context.scene
try:
    scene.render.engine = 'BLENDER_EEVEE_NEXT'
except Exception:
    scene.render.engine = 'BLENDER_EEVEE'
scene.render.resolution_x = 800
scene.render.resolution_y = 1000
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

# 清掉 blend 里遗留的灯/相机，避免叠加过曝（27 脚本会把渲染灯存进 refined.blend）
for o in list(bpy.data.objects):
    if o.type in {'LIGHT', 'CAMERA'}:
        bpy.data.objects.remove(o, do_unlink=True)

cd = bpy.data.cameras.new("CmpCam")
cd.lens = 45
cam = bpy.data.objects.new("CmpCam", cd)
scene.collection.objects.link(cam)
scene.camera = cam

sd = bpy.data.lights.new("CmpSun", type='SUN')
sd.energy = 1.0
sun = bpy.data.objects.new("CmpSun", sd)
sun.rotation_euler = (math.radians(55), 0, math.radians(35))
scene.collection.objects.link(sun)


def look_at(target):
    cam.rotation_euler = (cam.location - Vector(target)).to_track_quat('Z', 'Y').to_euler()


# 静音 NLA，静态姿势
for id_data in (obj, sk):
    ad = getattr(id_data, "animation_data", None)
    if ad:
        for t in ad.nla_tracks:
            t.mute = True
for kb in sk.key_blocks:
    kb.value = 0.0

# 以包围盒自动取中景，保证两个版本构图一致
bb = [obj.matrix_world @ Vector(c) for c in obj.bound_box]
zmax = max(v.z for v in bb)
zmin = min(v.z for v in bb)
center = (0.0, 0.0, (zmax + zmin) * 0.5)
dist = 3.6
views = {
    "front": (center[0], center[1] - dist, center[2]),
    "side": (center[0] + dist, center[1], center[2]),
    "three_quarter": (center[0] + dist * 0.7, center[1] - dist * 0.7, center[2] + 0.05),
    "back": (center[0], center[1] + dist, center[2]),
}
OUT = os.path.abspath(os.path.join(os.path.dirname(bpy.data.filepath), "..", "renders"))
os.makedirs(OUT, exist_ok=True)
for name, loc in views.items():
    cam.location = loc
    look_at(center)
    scene.render.filepath = os.path.join(OUT, "%s_%s.png" % (PREFIX, name))
    bpy.ops.render.render(write_still=True)
    print("CMP", name, "zmax=%.4f" % zmax)
print("CMP_DONE", PREFIX)
