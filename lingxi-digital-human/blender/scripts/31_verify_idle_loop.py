# 验证待机动作循环连续性（首尾值 + 切线）与导出 GLB 结构
import bpy, os, json, struct

IDLE_FRAMES = 288
act = bpy.data.actions.get("Idle_Breathing")
assert act is not None, "缺少 Idle_Breathing 动作"

def all_fcurves(action):
    """兼容传统 action 与 Blender 4.4+ 的 slotted action"""
    if hasattr(action, "fcurves") and action.fcurves is not None:
        try:
            return list(action.fcurves)
        except AttributeError:
            pass
    out = []
    for layer in action.layers:
        for strip in layer.strips:
            for cb in strip.channelbags:
                out.extend(cb.fcurves)
    return out


fcurves = all_fcurves(act)
max_val_diff = 0.0
max_tan_diff = 0.0
worst = None
for fc in fcurves:
    v0, v1 = fc.evaluate(0.0), fc.evaluate(float(IDLE_FRAMES))
    d = abs(v1 - v0)
    if d > max_val_diff:
        max_val_diff, worst = d, fc.data_path
    # 切线：取首帧与末帧关键点的左右切线
    k0 = fc.keyframe_points[0]
    k1 = fc.keyframe_points[-1]
    td = abs(k0.handle_left[1] - k0.handle_right[1]) + abs(k1.handle_left[1] - k1.handle_right[1])
    max_tan_diff = max(max_tan_diff, td)

print("IDLE_TRACKS %d" % len(fcurves))
print("LOOP_MAX_VAL_DIFF %.6f (%s)" % (max_val_diff, worst))
print("LOOP_TANGENT_JITTER %.6f" % max_tan_diff)

# ---- GLB 结构检查 ----
GLB = os.path.join(os.path.dirname(bpy.data.filepath), "export", "DH_ElderFemale.glb")
with open(GLB, "rb") as f:
    data = f.read()
magic, ver, length = struct.unpack_from("<III", data, 0)
assert magic == 0x46546C67, "不是 GLB"
off = 12
js = None
while off < length:
    clen, ctype = struct.unpack_from("<II", data, off)
    chunk = data[off + 8: off + 8 + clen]
    if ctype == 0x4E4F534A:
        js = json.loads(chunk.decode("utf-8"))
    off += 8 + clen

glb = {
    "bytes": len(data),
    "meshes": len(js.get("meshes", [])),
    "morph_targets_per_mesh": [len(m["primitives"][0].get("targets", [])) for m in js.get("meshes", [])],
    "animations": [a.get("name") for a in js.get("animations", [])],
    "animation_channels": [len(a.get("channels", [])) for a in js.get("animations", [])],
    "materials": len(js.get("materials", [])),
    "nodes": len(js.get("nodes", [])),
    "skins": len(js.get("skins", [])),
}
print("GLB " + json.dumps(glb, ensure_ascii=False))
print("VERIFY_DONE")
