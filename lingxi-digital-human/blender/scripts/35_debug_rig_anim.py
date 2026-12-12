# 调试：确认 NLA / action 槽位能否驱动骨骼，打印关键骨骼旋转与网格包围盒
import bpy, math
from mathutils import Vector

rig = bpy.data.objects["DH_ElderFemale_Rig"]
obj = bpy.data.objects["DH_ElderFemale"]
sk = obj.data.shape_keys

print("NLA tracks rig:", [(t.name, t.mute) for t in rig.animation_data.nla_tracks])
print("NLA tracks keys:", [(t.name, t.mute) for t in sk.animation_data.nla_tracks])

# 方案 A：NLA solo
for id_data in (rig, sk):
    for t in id_data.animation_data.nla_tracks:
        t.mute = t.name != "Nod"
bpy.context.scene.frame_set(10)
bpy.context.view_layer.update()
print("NLA head quat:", [round(v, 4) for v in rig.pose.bones["head"].rotation_quaternion])
print("NLA head euler:", [round(math.degrees(v), 2) for v in rig.pose.bones["head"].rotation_euler])

# 方案 B：直接挂 action + 槽位
act = bpy.data.actions["Nod"]
s_obj = next(s for s in act.slots if s.target_id_type == "OBJECT")
s_key = next(s for s in act.slots if s.target_id_type == "KEY")
for id_data, slot in ((rig, s_obj), (sk, s_key)):
    for t in id_data.animation_data.nla_tracks:
        t.mute = True
    id_data.animation_data.action = act
    id_data.animation_data.action_slot = slot
bpy.context.scene.frame_set(10)
bpy.context.view_layer.update()
print("ACT head euler:", [round(math.degrees(v), 2) for v in rig.pose.bones["head"].rotation_euler])
print("ACT head quat:", [round(v, 4) for v in rig.pose.bones["head"].rotation_quaternion])

# 网格形变后包围盒（有骨骼时用 evaluated mesh）
deps = bpy.context.evaluated_depsgraph_get()
eo = obj.evaluated_get(deps)
tmp = eo.to_mesh()
zs = [ (obj.matrix_world @ v.co).z for v in tmp.vertices]
print("evaluated z range", round(min(zs), 4), round(max(zs), 4))
eo.to_mesh_clear()

# 网格体重心变化：Nod 帧 10 与帧 1 的差异（判断是否真的动了）
def centroid(frame):
    bpy.context.scene.frame_set(frame)
    bpy.context.view_layer.update()
    deps = bpy.context.evaluated_depsgraph_get()
    eo = obj.evaluated_get(deps)
    tmp = eo.to_mesh()
    c = Vector((0, 0, 0))
    for v in tmp.vertices:
        c += obj.matrix_world @ v.co
    c /= len(tmp.vertices)
    eo.to_mesh_clear()
    return c

c1 = centroid(1)
c10 = centroid(10)
print("centroid f1", [round(v, 4) for v in c1], "f10", [round(v, 4) for v in c10], "delta", round((c10 - c1).length, 5))
print("DEBUG_DONE")