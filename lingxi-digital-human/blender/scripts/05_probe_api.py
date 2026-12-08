# 探测 Blender 5.3 的 slotted action / shape key / glTF 导出 API（在 working 副本上试验）
import bpy, inspect

print("=== ACTION API ===")
act = bpy.data.actions.new("PROBE_ACT")
print("action attrs:", [a for a in dir(act) if 'slot' in a.lower() or 'layer' in a.lower()])
try:
    slot = act.slots.new(id_type='OBJECT')
    print("slot ok:", slot, type(slot))
except Exception as e:
    print("slot.new err:", e)
try:
    layer = act.layers.new("ProbeLayer")
    print("layer ok:", layer)
    strip = layer.strips.new(channelbag_type='OBJECT')
    print("strip ok:", strip)
    cb = strip.channelbag(slot)
    print("channelbag ok:", cb)
    fc = cb.fcurves.new(data_path="location", index=1)
    fc.keyframe_points.add(2)
    fc.keyframe_points[0].co = (1.0, 0.0)
    fc.keyframe_points[1].co = (30.0, 0.05)
    print("fcurve ok:", fc.data_path, len(fc.keyframe_points))
except Exception as e:
    print("layer/strip err:", repr(e))

obj = bpy.data.objects.get("DH_ElderFemale")
print("obj anim_data:", obj.animation_data)
try:
    obj.animation_data_create()
    obj.animation_data.action = act
    print("assign action ok")
    try:
        obj.animation_data.action_slot = slot
        print("assign slot ok")
    except Exception as e:
        print("assign slot err:", repr(e))
    try:
        obj.keyframe_insert('location', frame=5)
        print("keyframe_insert ok")
    except Exception as e:
        print("keyframe_insert err:", repr(e))
except Exception as e:
    print("anim assign err:", repr(e))

print("=== SHAPE KEY API ===")
try:
    kb = obj.shape_key_add(name="PROBE_KEY", from_mix=False)
    print("shape_key_add ok:", kb.name, "count", len(kb.data))
    kb.data[0].co = kb.data[0].co + __import__('mathutils').Vector((0, 0, 0.001))
    print("set co ok")
    obj.shape_key_remove(kb)
    print("remove ok")
except Exception as e:
    print("shape key err:", repr(e))

print("=== EXPORT PARAMS ===")
try:
    props = bpy.ops.export_scene.gltf.get_rna_type().properties
    names = [p.identifier for p in props]
    print("export params:", names)
except Exception as e:
    print("export params err:", repr(e))

print("=== ACTION SLOT ASSIGN VIA UI ===")
try:
    print("action_slots:", [s.identifier for s in obj.animation_data.action_slots])
except Exception as e:
    print("action_slots err:", repr(e))
print("PROBE_DONE")
