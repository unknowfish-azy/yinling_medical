# 探测：ACTIONS 模式 + NLA 轨道（obj 与 shape_keys 各一条）导出 9 段动画
import bpy, os, json, struct

obj = bpy.data.objects["DH_ElderFemale"]
sk = obj.data.shape_keys
out_dir = os.path.join(os.path.dirname(bpy.data.filepath), "probe_export")
os.makedirs(out_dir, exist_ok=True)

def clear_nla(ad):
    for t in list(ad.nla_tracks):
        ad.nla_tracks.remove(t)

if obj.animation_data is None:
    obj.animation_data_create()
clear_nla(obj.animation_data)
if sk.animation_data is None:
    sk.animation_data_create()
clear_nla(sk.animation_data)

for act in bpy.data.actions:
    s_obj = [s for s in act.slots if s.target_id_type == "OBJECT"][0]
    s_key = [s for s in act.slots if s.target_id_type == "KEY"][0]

    tr_o = obj.animation_data.nla_tracks.new()
    tr_o.name = act.name
    st_o = tr_o.strips.new(act.name, 1, act)
    st_o.frame_end = 120
    st_o.action_slot = s_obj

    tr_k = sk.animation_data.nla_tracks.new()
    tr_k.name = act.name
    st_k = tr_k.strips.new(act.name, 1, act)
    st_k.frame_end = 120
    st_k.action_slot = s_key

print("obj tracks:", [t.name for t in obj.animation_data.nla_tracks])
print("key tracks:", [t.name for t in sk.animation_data.nla_tracks])
print("strip sample:", [(s.name, s.action.name, round(s.frame_start), round(s.frame_end),
                         s.action_slot.identifier if s.action_slot else None)
                        for t in obj.animation_data.nla_tracks[:2] for s in t.strips])

def count_anims(path):
    fs = open(path, "rb")
    try:
        fs.read(12); n = struct.unpack("<i", fs.read(4))[0]; fs.read(4); raw = fs.read(n)
    finally:
        fs.close()
    j = json.loads(raw.decode("utf-8"))
    return [(a.get("name"), len(a.get("channels", []))) for a in j.get("animations", [])]

for o in bpy.data.objects:
    o.select_set(o.name == "DH_ElderFemale")
bpy.context.view_layer.objects.active = obj
p = os.path.join(out_dir, "nla_actions.glb")
try:
    bpy.ops.export_scene.gltf(
        filepath=p, export_format='GLB', use_selection=True,
        export_animations=True, export_animation_mode='ACTIONS',
        export_materials='NONE', export_morph=False, export_apply=True)
    print("nla_actions ->", count_anims(p))
except Exception:
    import traceback; traceback.print_exc()
print("PROBE_NLA_DONE")
