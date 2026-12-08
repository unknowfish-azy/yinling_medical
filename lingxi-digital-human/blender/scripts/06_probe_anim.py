# 探测：导出动画枚举、当前 anim_data、shape key 关键帧写法
import bpy

props = bpy.ops.export_scene.gltf.get_rna_type().properties
for key in ('export_animation_mode', 'export_materials', 'export_morph', 'export_skins', 'export_apply'):
    p = props.get(key)
    if p is not None:
        try:
            print(key, "=>", [i.identifier for i in p.enum_items])
        except Exception as e:
            print(key, "enum err", repr(e))

obj = bpy.data.objects.get("DH_ElderFemale")
ad = obj.animation_data
print("anim_data:", ad)
if ad is None:
    ad = obj.animation_data_create()
    print("created anim_data:", ad)
if ad:
    print("action:", ad.action)
    print("nla_tracks:", [t.name for t in ad.nla_tracks])

# 试验 shape key 关键帧
act = bpy.data.actions.new("PROBE_SK")
ad.action = act
try:
    obj.keyframe_insert('key_blocks["Mouth_Open"].value', frame=1)
    obj.keyframe_insert('key_blocks["Mouth_Open"].value', frame=10)
    print("sk keyframe_insert ok")
except Exception as e:
    print("sk keyframe_insert err:", repr(e))
for layer in act.layers:
    for strip in layer.strips:
        for slot in act.slots:
            try:
                cb = strip.channelbag(slot)
                if cb:
                    for fc in cb.fcurves:
                        print("fc:", fc.data_path, fc.array_index, [(round(k.co.x,1), round(k.co.y,3)) for k in fc.keyframe_points])
            except Exception as e:
                print("cb err", repr(e))

# 试验物体 transform 关键帧
try:
    obj.keyframe_insert('rotation_euler', index=0, frame=5)
    obj.keyframe_insert('rotation_euler', index=0, frame=20)
    print("obj keyframe_insert ok")
except Exception as e:
    print("obj keyframe_insert err:", repr(e))

for layer in act.layers:
    for strip in layer.strips:
        for slot in act.slots:
            try:
                cb = strip.channelbag(slot)
                if cb:
                    for fc in cb.fcurves:
                        print("fc2:", fc.data_path, fc.array_index, [(round(k.co.x,1), round(k.co.y,3)) for k in fc.keyframe_points])
            except Exception:
                pass
print("PROBE2_DONE")
