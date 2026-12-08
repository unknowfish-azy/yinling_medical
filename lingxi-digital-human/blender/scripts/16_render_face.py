# 面部特写渲染：核对表情键实际形变
import bpy, os, math
from mathutils import Vector

WORK = os.path.dirname(bpy.data.filepath)
OUT = os.path.abspath(os.path.join(WORK, "..", "renders"))

obj = bpy.data.objects["DH_ElderFemale"]
sk = obj.data.shape_keys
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
scene.render.resolution_y = 800
world = bpy.data.worlds.get("World") or bpy.data.worlds.new("World")
scene.world = world
world.use_nodes = True
bg = world.node_tree.nodes.get("Background")
if bg:
    bg.inputs[0].default_value = (0.93, 0.95, 0.96, 1.0)
    bg.inputs[1].default_value = 1.0

cam_data = bpy.data.cameras.new("FaceCam")
cam_data.lens = 70
cam = bpy.data.objects.new("FaceCam", cam_data)
scene.collection.objects.link(cam)
scene.camera = cam

sun_data = bpy.data.lights.new("FaceSun", type='SUN')
sun_data.energy = 1.8
sun = bpy.data.objects.new("FaceSun", sun_data)
sun.rotation_euler = (math.radians(55), 0, math.radians(30))
scene.collection.objects.link(sun)

center = Vector((0.0, 0.0, 1.47))
cam.location = center + Vector((0.0, -1.0, 0.0))
cam.rotation_euler = (cam.location - center).to_track_quat('Z', 'Y').to_euler()

def reset():
    for kb in sk.key_blocks:
        kb.value = 0.0

cases = {
    "face_neutral": {},
    "face_smile": {"Smile": 1.0, "Cheek_Raise": 0.5},
    "face_mouth_open": {"Mouth_Open": 1.0, "Jaw_Open": 0.7},
    "face_blink": {"Blink_Both": 1.0},
    "face_brow_raise": {"Brow_Raise_L": 1.0, "Brow_Raise_R": 1.0},
    "face_concerned": {"Brow_Frown": 1.0, "Brow_Raise_L": 0.25, "Brow_Raise_R": 0.25,
                       "Mouth_Close": 0.3},
}
for name, vals in cases.items():
    reset()
    for k, v in vals.items():
        sk.key_blocks[k].value = v
    scene.render.filepath = os.path.join(OUT, "%s.png" % name)
    bpy.ops.render.render(write_still=True)
    print("FACE_RENDER", name)
print("FACE_DONE")
