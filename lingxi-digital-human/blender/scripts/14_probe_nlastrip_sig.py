# 探测 NlaStrips.new 的参数签名
import bpy
obj = bpy.data.objects["DH_ElderFemale"]
ad = obj.animation_data_create()
tr = ad.nla_tracks.new()
act = bpy.data.actions[0]
print("track:", tr, "strips:", tr.strips)
try:
    s = tr.strips.new(act.name, 1, act)
    print("ok name,action ->", s, "name", s.name, "action", s.action.name if s.action else None,
          "start", getattr(s, "frame_start", "?"), "end", getattr(s, "frame_end", "?"),
          "slot", s.action_slot.identifier if getattr(s, "action_slot", None) else None)
    print("strip attrs:", [p.identifier for p in type(s).bl_rna.properties])
except Exception as e:
    import traceback; traceback.print_exc()
print("PROBE_SIG_DONE")
