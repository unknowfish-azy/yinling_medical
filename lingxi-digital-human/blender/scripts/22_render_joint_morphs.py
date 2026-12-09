# 渲染核对：逐指弯曲 / 握拳 / 张手 / 腕部 / 肘部 形态键的视觉效果
import bpy

BLEND = r"e:\ICT\Medical\lingxi-digital-human\blender\working\DH_ElderFemale.blend"
OUT = r"e:\ICT\Medical\lingxi-digital-human\blender\renders"

bpy.ops.wm.open_mainfile(filepath=BLEND)
obj = bpy.data.objects["DH_ElderFemale"]
sk = obj.data.shape_keys

scene = bpy.context.scene
scene.render.engine = "BLENDER_EEVEE"
scene.render.resolution_x = 900
scene.render.resolution_y = 560
scene.render.film_transparent = False

cam_data = bpy.data.cameras.new("JointCam")
cam_data.lens = 60
cam = bpy.data.objects.new("JointCam", cam_data)
scene.collection.objects.link(cam)
scene.camera = cam

light_data = bpy.data.lights.new("JointLight", type="SUN")
light_data.energy = 2.2
light = bpy.data.objects.new("JointLight", light_data)
scene.collection.objects.link(light)
light.rotation_euler = (0.7, 0.2, 0.4)

# 正视 + 左手特写两个固定机位
def shoot(name, cam_loc, cam_rot, lens):
    cam.location = cam_loc
    cam.rotation_euler = cam_rot
    cam_data.lens = lens
    scene.render.filepath = rf"{OUT}\{name}.png"
    bpy.ops.render.render(write_still=True)


def reset():
    for kb in sk.key_blocks:
        kb.value = 0.0


VIEWS = {
    "front": ((0.0, -1.6, 0.85), (1.5708, 0.0, 0.0), 55),
    "lefthand": ((-0.24, -0.55, 0.72), (1.5708, 0.0, 0.0), 80),
}

CASES = [
    ("jm_neutral", {}),
    ("jm_grip_l", {"Hand_Grip_L": 1.0}),
    ("jm_index_curl_l", {"Finger_Index_Curl_L": 1.0}),
    ("jm_pinky_curl_r", {"Finger_Pinky_Curl_R": 1.0}),
    ("jm_open_r", {"Hand_Open_R": 1.0}),
    ("jm_wrist_flex_l", {"Wrist_Flex_L": 1.0}),
    ("jm_elbow_flex_l", {"Elbow_Flex_L": 1.0}),
]

for case_name, values in CASES:
    reset()
    for k, v in values.items():
        sk.key_blocks[k].value = v
    for view_name, (loc, rot, lens) in VIEWS.items():
        shoot(f"{case_name}_{view_name}", loc, rot, lens)

reset()
print("JOINT_RENDER_DONE")
