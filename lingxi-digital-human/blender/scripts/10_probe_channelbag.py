# 探测：slotted action channelbag 创建与形态键/物体轨道归属（Blender 5.3）
import bpy

def dump(act):
    out = []
    for lay in act.layers:
        for st in lay.strips:
            for cb in st.channelbags:
                for fc in cb.fcurves:
                    out.append((cb.slot.identifier, cb.slot.target_id_type, fc.data_path, fc.array_index))
    return out

obj = bpy.data.objects["DH_ElderFemale"]
me = obj.data
sk = me.shape_keys
kb = sk.key_blocks['Mouth_Open']

# 路径 A：channelbag(slot, ensure=True) 手动建槽
actA = bpy.data.actions.new("PROBE_A")
s_obj = actA.slots.new(id_type='OBJECT', name="OBJ")
s_key = actA.slots.new(id_type='KEY', name="KEY")
lay = actA.layers.new("L")
strip = lay.strips.new(type='KEYFRAME')
try:
    cb_key = strip.channelbag(s_key, ensure=True)
    print("ensure=True ->", cb_key)
    fc = cb_key.fcurves.new(data_path='key_blocks["Mouth_Open"].value', index=0)
    fc.keyframe_points.add(2)
    fc.keyframe_points[0].co = (1.0, 0.0)
    fc.keyframe_points[1].co = (10.0, 1.0)
    cb_obj = strip.channelbag(s_obj, ensure=True)
    fc2 = cb_obj.fcurves.new(data_path='rotation_euler', index=2)
    fc2.keyframe_points.add(2)
    fc2.keyframe_points[0].co = (1.0, 0.0)
    fc2.keyframe_points[1].co = (20.0, 0.06)
    print("A dump:", dump(actA))
except Exception:
    import traceback; traceback.print_exc()

# 路径 B：逐 action 切换 ad.action，验证形态键是否跟随到各 action
obj.animation_data_clear()
acts = {}
for nm, kf in (("PROBE_B1", [(1.0, 0.0), (10.0, 1.0)]), ("PROBE_B2", [(1.0, 0.0), (10.0, 0.6)])):
    act = bpy.data.actions.new(nm)
    obj.animation_data_create().action = act
    kb.value = kf[-1][1]
    try:
        sk.keyframe_insert('key_blocks["Mouth_Open"].value', frame=kf[0][0])
    except Exception as e:
        print("B keyframe_insert err:", e)
    acts[nm] = act
print("B1 dump:", dump(acts["PROBE_B1"]))
print("B2 dump:", dump(acts["PROBE_B2"]))
print("key anim data action:", sk.animation_data.action.name if sk.animation_data else None)
print("obj anim data action:", obj.animation_data.action.name if obj.animation_data else None)
print("PROBE_CB_DONE")
