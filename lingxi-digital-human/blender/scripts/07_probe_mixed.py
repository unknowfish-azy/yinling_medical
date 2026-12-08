# 探测：同一 action 混合 KEY 与 OBJECT 轨道；strips.new 参数
import bpy

obj = bpy.data.objects["DH_ElderFemale"]
ad = obj.animation_data_create()

act = bpy.data.actions.new("PROBE_MIX")
ad.action = act
print("slots after assign:", [s.identifier for s in act.slots])

# shape key 关键帧（Key 数据块）
try:
    obj.data.shape_keys.keyframe_insert('key_blocks["Mouth_Open"].value', frame=1)
    obj.data.shape_keys.keyframe_insert('key_blocks["Mouth_Open"].value', frame=10)
    print("sk insert ok")
except Exception as e:
    print("sk insert err:", repr(e))
print("slots now:", [s.identifier for s in act.slots])

# 物体 transform 关键帧
try:
    obj.keyframe_insert('rotation_euler', index=0, frame=5)
    print("obj insert ok")
except Exception as e:
    print("obj insert err:", repr(e))
print("slots final:", [s.identifier for s in act.slots])

for layer in act.layers:
    print("layer:", layer.name)
    for strip in layer.strips:
        print("  strip:", strip.name, "channelbags:", len(strip.channelbags))
        for cb in strip.channelbags:
            print("    cb slot:", cb.slot.identifier if cb.slot else None,
                  "fcurves:", [(fc.data_path, fc.array_index) for fc in cb.fcurves])

# strips.new 签名
try:
    print("ActionStrips.new doc:", bpy.types.ActionStrips.new.__doc__)
except Exception as e:
    print("doc err", repr(e))
print("PROBE3_DONE")
