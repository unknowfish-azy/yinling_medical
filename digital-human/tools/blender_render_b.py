# -*- coding: utf-8 -*-
"""
方案 B：在 Blender 里把写实人物模型渲染成 4K 透明背景 PNG 序列帧。

用法（Blender 无界面）：
  blender --background --python tools/blender_render_b.py -- ^
      --model "路径/model.fbx|obj|glb" --out out/solution-b --resolution 4096 --frames 1 --pose refined

- 相机用正交投影，按 dh_spec 的统一构图解析计算：人物高度 86%、脚底 94%、水平居中，
  因此渲染结果不需要二次裁剪缩放，边缘由渲染器直接给出，4K 下无锯齿。
- 模型可用 --model 直接换：Renderpeople 的 FBX/OBJ 到位后无需改脚本。
- --pose：keep（保持原模型姿态）/ rest（仅把 T-pose 手臂放下）/ refined（放下手臂 +
  重心与关节微调，当前方案 B 成品用这一档）。
"""
import json
import math
import os
import sys

import bpy
from mathutils import Vector

CANVAS = 4096
FIGURE_RATIO = 0.86
BASELINE_RATIO = 0.94


def parse_args():
    argv = sys.argv[sys.argv.index("--") + 1:] if "--" in sys.argv else []
    opts = {"model": "", "out": "", "resolution": CANVAS, "samples": 128,
            "frames": 1, "view": "front", "pose": "keep", "margin_scale": 1.0}
    i = 0
    while i < len(argv):
        key = argv[i].lstrip("-")
        if key in opts and i + 1 < len(argv):
            opts[key] = argv[i + 1]
            i += 2
        else:
            i += 1
    opts["resolution"] = int(opts["resolution"])
    opts["samples"] = int(opts["samples"])
    opts["frames"] = int(opts["frames"])
    return opts


def scene_meshes():
    """人物网格：排除环境球、地面这类非人物物件。"""
    skip = ("icosphere", "sphere_bg", "ground", "floor", "plane")
    out = []
    for ob in bpy.data.objects:
        if ob.type != 'MESH':
            continue
        if any(ob.name.lower().startswith(s) for s in skip):
            continue
        out.append(ob)
    return out


def world_bounds(objects):
    """用依赖图求值后的网格算世界包围盒，蒙皮/形态键位都能算进去。"""
    deps = bpy.context.evaluated_depsgraph_get()
    lo = Vector((1e9, 1e9, 1e9))
    hi = Vector((-1e9, -1e9, -1e9))
    for ob in objects:
        ev = ob.evaluated_get(deps)
        me = ev.to_mesh()
        mw = ev.matrix_world
        for v in me.vertices:
            p = mw @ v.co
            lo.x = min(lo.x, p.x); lo.y = min(lo.y, p.y); lo.z = min(lo.z, p.z)
            hi.x = max(hi.x, p.x); hi.y = max(hi.y, p.y); hi.z = max(hi.z, p.z)
        ev.to_mesh_clear()
    return lo, hi


def relax_arms(angle_deg=65.0, hand_twist=60.0):
    """把 T-pose 的手臂放到自然下垂的 A-pose，避免成品像绑定测试图。

    骨骼名沿用 Mixamo 规范（LeftArm/RightArm），绕世界 Y 轴反向旋转即可放下手臂。
    hand_twist 为手腕沿骨骼轴的回正角：值越小，掌心越朝向大腿内侧（越自然）。
    """
    from mathutils import Matrix

    for ob in bpy.data.objects:
        if ob.type != 'ARMATURE':
            continue
        # 静音自带动作，否则姿态会被动画求值覆盖
        ad = ob.animation_data
        if ad:
            ad.action = None
            for track in ad.nla_tracks:
                track.mute = True
        to_arm = ob.matrix_world.inverted().to_3x3()
        from_world = ob.matrix_world.to_3x3()
        for side, sign in (("Left", 1.0), ("Right", -1.0)):
            pb = ob.pose.bones.get(side + "Arm")
            if pb is None:
                continue
            rot = Matrix.Rotation(math.radians(angle_deg * sign), 3, 'Y')
            world_rot = to_arm @ rot @ from_world
            rest = pb.bone.matrix_local.to_3x3()
            # 只取旋转部分做共轭，带平移会让骨骼被整体位移，蒙皮会被拉花
            pb.matrix_basis = (rest.inverted() @ world_rot @ rest).to_4x4()

        # T-pose 的手掌是朝下的，手臂放下后掌心会朝外像两片刀；沿骨骼自身轴拧回来
        for side, twist in (("Left", -hand_twist), ("Right", hand_twist)):
            pb = ob.pose.bones.get(side + "Hand")
            if pb is None:
                continue
            pb.rotation_mode = 'XYZ'
            pb.rotation_euler = (0.0, math.radians(twist), 0.0)
    bpy.context.view_layer.update()


def _rotate_world(arm, name, axis, deg):
    """绕「世界轴 + 骨骼头位置」旋转骨骼，子骨骼随动。

    与 matrix_basis 直接赋值不同，这里赋值 pose 矩阵，Blender 会换算成相对父级的
    basis，因此可以按「世界语义」思考：人物面朝 -Y、左手边为 +X、头顶 +Z。
    """
    from mathutils import Matrix

    pb = arm.pose.bones.get(name)
    if pb is None:
        return False
    bpy.context.view_layer.update()
    head = arm.matrix_world @ pb.head
    pivot = Matrix.Translation(head) @ Matrix.Rotation(math.radians(deg), 4, axis) @ Matrix.Translation(-head)
    pb.matrix = arm.matrix_world.inverted() @ pivot @ arm.matrix_world @ pb.matrix
    bpy.context.view_layer.update()
    return True


def _translate_world(arm, name, delta):
    """世界空间平移骨骼（用于重心偏移），子骨骼随动。"""
    from mathutils import Matrix

    pb = arm.pose.bones.get(name)
    if pb is None:
        return False
    bpy.context.view_layer.update()
    move = Matrix.Translation(Vector(delta))
    pb.matrix = arm.matrix_world.inverted() @ move @ arm.matrix_world @ pb.matrix
    bpy.context.view_layer.update()
    return True


# 姿态微调参数（单位：度 / 米）。只在 refined 模式下生效，集中在这里方便按渲染结果微调。
POSE_TUNE = {
    "arm_drop_deg": 73.0,        # 手臂相对 T-pose 下垂角度，越大越贴近身体
    "arm_forward": -2.0,         # 上臂整体轻微前摆（不靠肩胛骨，避免西装肩缝错位）
    "hand_twist": 20.0,          # 手腕沿骨骼轴回正，掌心转向大腿内侧
    "elbow_flex": -10.0,         # 肘部微屈（负值 = 小臂向前）
    "finger_curl": (5.0, 6.0, 4.0),  # 食指到小指的近/中/远节轻屈，手不再摊成巴掌
    "hips_shift_x": 0.014,       # 重心移到左脚（人物左手边为 +X）
    "hips_tilt_y": -2.2,         # 骨盆侧倾：负重侧（左）略高
    "hips_yaw_z": 1.4,           # 骨盆轻微转动，避免正面站桩
    "spine_lean_x": 1.0,         # 躯干微前倾，显得专注而非僵直
    "spine_twist_z": 1.8,        # 躯干反向微转，抵消骨盆转动
    "spine1_twist_z": -0.8,
    "neck_yaw_z": 1.6,
    "head_yaw_z": 1.8,           # 头部轻微侧转，视线不呆滞
    "head_roll_y": -1.4,         # 头部轻微倾侧
    "head_pitch_x": 1.2,         # 下巴略收，目视前方偏下
    "free_leg_forward": -2.5,    # 非负重腿（右）前摆
    "free_knee_flex": 4.0,       # 非负重腿膝部微屈
    "free_foot_comp": -1.5,      # 踝部回补，脚掌仍贴地
    "foot_toe_out": 2.0,         # 双脚脚尖略外八
}


def refine_pose():
    """在「手臂自然下垂」的基础上做人体工学微调。

    只调角度、重心与关节弯曲，不改模型比例、服装与动作表意：
    重心落在左腿 → 骨盆侧倾并轻微转动 → 右腿放松微屈 → 躯干反向微转 → 头部轻侧转。
    """
    tune = POSE_TUNE
    relax_arms(tune["arm_drop_deg"], tune["hand_twist"])

    for ob in bpy.data.objects:
        if ob.type != 'ARMATURE':
            continue
        # 上臂轻微前摆：手臂落在身体侧面稍前的位置，更像自然站立
        _rotate_world(ob, "LeftArm", 'X', tune["arm_forward"])
        _rotate_world(ob, "RightArm", 'X', tune["arm_forward"])
        # 肘部微屈，消除「两根直棍」的僵硬感
        _rotate_world(ob, "LeftForeArm", 'X', tune["elbow_flex"])
        _rotate_world(ob, "RightForeArm", 'X', tune["elbow_flex"])
        # 手指轻屈：摊开的手掌在 4K 下会显得刻意摆拍
        for side, sign in (("Left", 1.0), ("Right", -1.0)):
            for finger in ("Index", "Middle", "Ring", "Pinky"):
                for index, deg in enumerate(tune["finger_curl"], start=1):
                    _rotate_world(ob, "%sHand%s%d" % (side, finger, index), 'Y', deg * sign)

        # 重心：骨盆向负重侧平移并侧倾，形成轻微对立式站姿（contrapposto）
        _translate_world(ob, "Hips", (tune["hips_shift_x"], 0.0, 0.0))
        _rotate_world(ob, "Hips", 'Y', tune["hips_tilt_y"])
        _rotate_world(ob, "Hips", 'Z', tune["hips_yaw_z"])

        # 躯干：微前倾 + 反向微转，肩线自然错开
        _rotate_world(ob, "Spine", 'X', tune["spine_lean_x"])
        _rotate_world(ob, "Spine", 'Z', tune["spine_twist_z"])
        _rotate_world(ob, "Spine1", 'Z', tune["spine1_twist_z"])

        # 头颈：轻微侧转 + 倾侧 + 收下巴，视线有落点
        _rotate_world(ob, "Neck", 'Z', tune["neck_yaw_z"])
        _rotate_world(ob, "Head", 'Z', tune["head_yaw_z"])
        _rotate_world(ob, "Head", 'Y', tune["head_roll_y"])
        _rotate_world(ob, "Head", 'X', tune["head_pitch_x"])

        # 非负重腿（右）：前摆 + 膝微屈 + 踝回补，脚掌保持贴地
        _rotate_world(ob, "RightUpLeg", 'X', tune["free_leg_forward"])
        _rotate_world(ob, "RightLeg", 'X', tune["free_knee_flex"])
        _rotate_world(ob, "RightFoot", 'X', tune["free_foot_comp"])

        # 脚尖略外八：左脚 +，右脚 -
        _rotate_world(ob, "LeftFoot", 'Z', tune["foot_toe_out"])
        _rotate_world(ob, "RightFoot", 'Z', -tune["foot_toe_out"])
    bpy.context.view_layer.update()


def enhance_skin():
    """皮肤加一点次表面散射：没有 SSS 的皮肤在 4K 下会显得像塑料。"""
    for mat in bpy.data.materials:
        if not mat.use_nodes or not any(k in mat.name.lower() for k in ("body", "skin")):
            continue
        for node in mat.node_tree.nodes:
            if node.type != 'BSDF_PRINCIPLED':
                continue
            for name, value in (("Subsurface Weight", 0.08), ("Subsurface Scale", 0.06)):
                if name in node.inputs:
                    node.inputs[name].default_value = value
            if "Subsurface Radius" in node.inputs:
                node.inputs["Subsurface Radius"].default_value = (0.9, 0.35, 0.2)
            if "Roughness" in node.inputs:
                node.inputs["Roughness"].default_value = 0.55


def add_area(name, loc, aim, size, energy, color=(1.0, 1.0, 1.0)):
    data = bpy.data.lights.new(name, type='AREA')
    data.shape = 'DISK'
    data.size = size
    data.energy = energy
    data.color = color
    ob = bpy.data.objects.new(name, data)
    ob.location = loc
    ob.rotation_euler = (Vector(loc) - Vector(aim)).to_track_quat('Z', 'Y').to_euler()
    bpy.context.scene.collection.objects.link(ob)
    return ob


def main():
    opts = parse_args()
    model = os.path.abspath(opts["model"])
    out_dir = os.path.abspath(opts["out"] or os.path.join(os.path.dirname(__file__), "..", "out", "solution-b"))
    os.makedirs(out_dir, exist_ok=True)

    bpy.ops.wm.read_factory_settings(use_empty=True)
    ext = os.path.splitext(model)[1].lower()
    if ext == ".fbx":
        bpy.ops.import_scene.fbx(filepath=model)
    elif ext in (".glb", ".gltf"):
        bpy.ops.import_scene.gltf(filepath=model)
    elif ext == ".obj":
        bpy.ops.import_scene.obj(filepath=model)
    else:
        raise SystemExit("不支持的模型格式: %s" % ext)

    meshes = scene_meshes()
    if not meshes:
        raise SystemExit("模型里没有可用的人物网格")
    # 平滑着色：低模不做平滑会有明显棱面，4K 下尤其显眼
    for ob in meshes:
        for poly in ob.data.polygons:
            poly.use_smooth = True
    if opts["pose"] == "rest":
        relax_arms()
    elif opts["pose"] == "refined":
        # 精细化姿态：在自然下垂基础上调整重心、关节弯曲与头颈朝向
        refine_pose()
    enhance_skin()
    lo, hi = world_bounds(meshes)

    height = hi.z - lo.z
    span = height / FIGURE_RATIO          # 相机可见高度
    aim_z = lo.z + (BASELINE_RATIO - 0.5) * span
    aim = Vector(((lo.x + hi.x) / 2.0, (lo.y + hi.y) / 2.0, aim_z))

    scene = bpy.context.scene
    for engine in ('BLENDER_EEVEE_NEXT', 'BLENDER_EEVEE'):
        try:
            scene.render.engine = engine
            break
        except TypeError:
            continue
    scene.eevee.taa_render_samples = opts["samples"]
    if hasattr(scene.eevee, "use_raytracing"):
        scene.eevee.use_raytracing = True
    scene.render.film_transparent = True
    scene.render.resolution_x = opts["resolution"]
    scene.render.resolution_y = opts["resolution"]
    scene.render.resolution_percentage = 100
    scene.render.image_settings.file_format = 'PNG'
    scene.render.image_settings.color_mode = 'RGBA'
    scene.render.image_settings.color_depth = '8'
    scene.render.image_settings.compression = 15
    try:
        scene.view_settings.view_transform = 'AgX'
        scene.view_settings.look = 'AgX - Medium High Contrast'
    except Exception:
        pass

    # 影棚三点光：主光偏左上，补光在右，轮廓光从背后勾边
    depth = max(hi.y - lo.y, 0.35)
    front = aim.y - 3.4 - depth
    back = aim.y + 3.0 + depth
    add_area("KeyLight", (aim.x - 1.3, front, hi.z + 0.5), aim, 2.6, 420)
    add_area("FillLight", (aim.x + 1.6, aim.y - 2.4, aim.z - 0.2), aim, 3.0, 110)
    add_area("RimLight", (aim.x + 0.9, back, hi.z - 0.15), aim, 1.6, 320)
    add_area("RimLightL", (aim.x - 1.1, back, hi.z - 0.35), aim, 1.6, 220)

    world = bpy.data.worlds.new("World")
    scene.world = world
    world.use_nodes = True
    bg = world.node_tree.nodes.get("Background")
    if bg:
        bg.inputs[0].default_value = (0.72, 0.76, 0.82, 1.0)
        bg.inputs[1].default_value = 0.22

    cam_data = bpy.data.cameras.new("DHCam")
    cam_data.type = 'ORTHO'
    cam_data.ortho_scale = span
    cam_data.clip_start = 0.05
    cam_data.clip_end = 100.0
    cam = bpy.data.objects.new("DHCam", cam_data)
    scene.collection.objects.link(cam)
    scene.camera = cam
    cam.location = (aim.x, aim.y - 6.0, aim.z)
    cam.rotation_euler = (Vector(cam.location) - aim).to_track_quat('Z', 'Y').to_euler()

    scene.render.fps = 24
    if opts["frames"] > 1:
        scene.frame_start = 1
        scene.frame_end = opts["frames"]
        # 序列帧：轻微环绕，方便前端播放待机动画
        for frame in range(1, opts["frames"] + 1):
            angle = math.radians((frame - 1) * 4.0)
            cam.location = (aim.x + 6.0 * math.sin(angle), aim.y - 6.0 * math.cos(angle), aim.z)
            cam.rotation_euler = (Vector(cam.location) - aim).to_track_quat('Z', 'Y').to_euler()
            scene.frame_set(frame)
            scene.render.filepath = os.path.join(out_dir, "frame_%04d.png" % frame)
            bpy.ops.render.render(write_still=True)
            print("RENDER_FRAME %d" % frame)
    else:
        scene.render.filepath = os.path.join(out_dir, "frame_0001.png")
        bpy.ops.render.render(write_still=True)

    print("RENDER_JSON " + json.dumps({
        "model": os.path.basename(model),
        "bounds": [round(v, 4) for v in (lo.x, lo.y, lo.z, hi.x, hi.y, hi.z)],
        "height": round(height, 4),
        "ortho_scale": round(span, 4),
        "aim": [round(v, 4) for v in aim],
        "frames": opts["frames"],
        "resolution": opts["resolution"],
    }, ensure_ascii=False))
    # 记录本次用的模型与姿态，供清单（meta.json）写清来源与授权
    with open(os.path.join(out_dir, "render.json"), "w", encoding="utf-8") as fp:
        json.dump({"model": os.path.basename(model), "pose": opts["pose"],
                   "resolution": opts["resolution"], "samples": opts["samples"]}, fp, ensure_ascii=False)


if __name__ == "__main__":
    main()