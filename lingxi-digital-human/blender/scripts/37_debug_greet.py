# 调试 Greet：确认右臂骨骼是否真的旋转、蒙皮是否跟随
import bpy, math
from mathutils import Vector

rig = bpy.data.objects["DH_ElderFemale_Rig"]
obj = bpy.data.objects["DH_ElderFemale"]
sk = obj.data.shape_keys
act = bpy.data.actions["Greet"]
s_obj = next(s for s in act.slots if s.target_id_type == "OBJECT")
s_key = next(s for s in act.slots if s.target_id_type == "KEY")
for id_data, slot in ((rig, s_obj), (sk, s_key)):
    for t in id_data.animation_data.nla_tracks:
        t.mute = True
    id_data.animation_data.action = act
    id_data.animation_data.action_slot = slot

for f in (1, 22):
    bpy.context.scene.frame_set(f)
    bpy.context.view_layer.update()
    for name in ("rightUpperArm", "rightLowerArm", "rightHand"):
        pb = rig.pose.bones[name]
        head_w = rig.matrix_world @ pb.head
        tail_w = rig.matrix_world @ pb.tail
        print(f, name, "rot", [round(math.degrees(v), 1) for v in pb.rotation_euler],
              "head", [round(v, 3) for v in head_w], "tail", [round(v, 3) for v in tail_w])

# 蒙皮后手部皮肤顶点位置（右侧手：x<-0.14，z 0.6~0.8）
def hand_center(frame):
    bpy.context.scene.frame_set(frame)
    bpy.context.view_layer.update()
    deps = bpy.context.evaluated_depsgraph_get()
    eo = obj.evaluated_get(deps)
    tmp = eo.to_mesh()
    pts = []
    for i, v in enumerate(tmp.vertices):
        p = obj.matrix_world @ v.co
        src = obj.data.vertices[i].co
        sp = obj.matrix_world @ src
        if sp.x < -0.15 and 0.60 < sp.z < 0.80:
            pts.append(p)
    eo.to_mesh_clear()
    if not pts:
        return None
    return Vector((
        sum(p.x for p in pts) / len(pts),
        sum(p.y for p in pts) / len(pts),
        sum(p.z for p in pts) / len(pts),
    ))

c1 = hand_center(1)
c22 = hand_center(22)
print("hand f1", [round(v, 3) for v in c1], "f22", [round(v, 3) for v in c22], "delta", round((c22 - c1).length, 3))
print("DEBUG_DONE")