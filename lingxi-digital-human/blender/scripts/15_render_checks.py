# 渲染检查图：正视 / 侧视 / 背视 + 三个表情态，用于人工核对比例与材质
import bpy, os, math
from mathutils import Vector

WORK = os.path.dirname(bpy.data.filepath)
OUT = os.path.join(WORK, "..", "renders")
OUT = os.path.abspath(OUT)
os.makedirs(OUT, exist_ok=True)

obj = bpy.data.objects["DH_ElderFemale"]
me = obj.data
sk = me.shape_keys

# 静音 NLA，避免动作覆盖手动设置的表情值
for id_data in (obj, sk):
    ad = getattr(id_data, "animation_data", None)
    if ad:
        for t in ad.nla_tracks:
            t.mute = True

scene = bpy.context.scene
try:
    scene.render.engine = 'BLENDER_EEVEE_NEXT'
except Exception:
    scene.render.engine = 'BLENDER_EEVEE'
scene.render.resolution_x = 800
scene.render.resolution_y = 1000
scene.render.film_transparent = False
scene.render.image_settings.file_format = 'PNG'

world = bpy.data.worlds.get("World") or bpy.data.worlds.new("World")
scene.world = world
world.use_nodes = True
bg = world.node_tree.nodes.get("Background")
if bg:
    bg.inputs[0].default_value = (0.93, 0.95, 0.96, 1.0)
    bg.inputs[1].default_value = 1.0

cam_data = bpy.data.cameras.new("CheckCam")
cam_data.lens = 45
cam = bpy.data.objects.new("CheckCam", cam_data)
scene.collection.objects.link(cam)
scene.camera = cam

sun_data = bpy.data.lights.new("CheckSun", type='SUN')
sun_data.energy = 1.6
sun = bpy.data.objects.new("CheckSun", sun_data)
sun.rotation_euler = (math.radians(55), 0, math.radians(35))
scene.collection.objects.link(sun)

def look_at(target):
    d = (cam.location - Vector(target))
    cam.rotation_euler = d.to_track_quat('Z', 'Y').to_euler()

center = (0.0, 0.0, 0.85)
dist = 3.6
views = {
    "front": (center[0], center[1] - dist, center[2]),
    "side": (center[0] + dist, center[1], center[2]),
    "back": (center[0], center[1] + dist, center[2]),
}

def reset_keys():
    for kb in sk.key_blocks:
        kb.value = 0.0

for name, loc in views.items():
    reset_keys()
    cam.location = loc
    look_at(center)
    scene.render.filepath = os.path.join(OUT, "check_%s.png" % name)
    bpy.ops.render.render(write_still=True)
    print("RENDER", name)

exprs = {
    "smile": {"Smile": 1.0, "Cheek_Raise": 0.5},
    "mouth_open": {"Mouth_Open": 1.0, "Jaw_Open": 0.7},
    "blink": {"Blink_Both": 1.0},
}
for name, vals in exprs.items():
    reset_keys()
    for k, v in vals.items():
        sk.key_blocks[k].value = v
    cam.location = views["front"]
    look_at(center)
    scene.render.filepath = os.path.join(OUT, "expr_%s.png" % name)
    bpy.ops.render.render(write_still=True)
    print("RENDER_EXPR", name)

print("RENDER_DONE", OUT)
