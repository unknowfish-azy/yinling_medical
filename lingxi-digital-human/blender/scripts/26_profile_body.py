# 输出身体宽度/厚度随高度分布，用于确定头、颈、肩、躯干、四肢的分段与过渡带
import bpy
from mathutils import Vector

obj = bpy.data.objects["DH_ElderFemale"]
me = obj.data
mw = obj.matrix_world
basis = me.shape_keys.key_blocks["Basis"]

# 头部（皮肤+头发）在 z>1.20 的最低点，用来确定头底/颈顶
head_z = [1e9, -1e9]
for p in me.polygons:
    nm = me.materials[p.material_index].name if me.materials[p.material_index] else ""
    if nm not in ("MAT_DH_Skin", "MAT_DH_Hair"):
        continue
    for vi in p.vertices:
        w = mw @ basis.data[vi].co
        if w.z > 1.20:
            head_z[0] = min(head_z[0], w.z)
            head_z[1] = max(head_z[1], w.z)
print("HEAD_Z_RANGE", ["%.4f" % v for v in head_z])

# 每 0.04m 高度带的宽度（皮肤+衣物+四肢，全部材质）
BAND = 0.04
prof = {}
for i in range(len(me.vertices)):
    w = mw @ basis.data[i].co
    b = int(w.z / BAND)
    s = prof.setdefault(b, {"n": 0, "x": 0.0, "y": 0.0})
    s["n"] += 1
    s["x"] = max(s["x"], abs(w.x))
    s["y"] = max(s["y"], abs(w.y))
for b in sorted(prof):
    s = prof[b]
    print("BAND z=%.2f n=%d max|x|=%.4f max|y|=%.4f" % (b * BAND, s["n"], s["x"], s["y"]))

# 关键高度：肩（最宽的上部）、腰、髋、膝、踝
print("PROFILE_DONE")
