# 只读：检查工作副本的材质槽、形态键、动作轨道
import bpy
obj = bpy.data.objects["DH_ElderFemale"]
me = obj.data
print("MATERIAL_SLOTS", len(me.materials), [m.name if m else None for m in me.materials])
print("POLY_MAT_INDICES", sorted(set(p.material_index for p in me.polygons)))
print("KEYS", [k.name for k in me.shape_keys.key_blocks])
kd = me.shape_keys
print("KD anim_data:", kd.animation_data)
for a in bpy.data.actions:
    print("ACT", a.name, "users", a.users, "fake", a.use_fake_user, "slots", [s.identifier for s in a.slots])
    for layer in a.layers:
        for strip in layer.strips:
            for cb in strip.channelbags:
                print("   cb slot", cb.slot.identifier if cb.slot else None,
                      "fcs", [(fc.data_path, fc.array_index, len(fc.keyframe_points)) for fc in cb.fcurves])
print("PROBE_STATE_DONE")
