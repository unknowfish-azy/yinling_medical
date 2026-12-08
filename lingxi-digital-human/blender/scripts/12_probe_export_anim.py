# 探测：正确绑定 obj / shape_keys 的 animation_data.action_slot 后，BROADCAST 导出全部 clip
import bpy, os, json, struct

obj = bpy.data.objects["DH_ElderFemale"]
sk = obj.data.shape_keys
out_dir = os.path.join(os.path.dirname(bpy.data.filepath), "probe_export")
os.makedirs(out_dir, exist_ok=True)

def count_anims(path):
    fs = open(path, "rb")
    try:
        fs.read(12); n = struct.unpack("<i", fs.read(4))[0]; fs.read(4); raw = fs.read(n)
    finally:
        fs.close()
    j = json.loads(raw.decode("utf-8"))
    res = []
    for a in j.get("animations", []):
        res.append((a.get("name"), len(a.get("channels", []))))
    return res

idle = bpy.data.actions["Idle_Breathing"]
s_obj = [s for s in idle.slots if s.target_id_type == "OBJECT"][0]
s_key = [s for s in idle.slots if s.target_id_type == "KEY"][0]

obj.animation_data_clear()
ad = obj.animation_data_create()
ad.action = idle
ad.action_slot = s_obj
print("obj action_slot:", ad.action_slot.identifier if ad.action_slot else None)

if sk.animation_data:
    sk.animation_data_clear()
sk_ad = sk.animation_data_create()
sk_ad.action = idle
sk_ad.action_slot = s_key
print("sk action_slot:", sk_ad.action_slot.identifier if sk_ad.action_slot else None)

for o in bpy.data.objects:
    o.select_set(o.name == "DH_ElderFemale")
bpy.context.view_layer.objects.active = obj

p = os.path.join(out_dir, "broadcast_bound.glb")
try:
    bpy.ops.export_scene.gltf(
        filepath=p, export_format='GLB', use_selection=True,
        export_animations=True, export_animation_mode='BROADCAST',
        export_materials='NONE', export_morph=False, export_apply=True)
    print("broadcast_bound ->", count_anims(p))
except Exception as e:
    import traceback; traceback.print_exc()
print("PROBE_EXPORT_DONE")
