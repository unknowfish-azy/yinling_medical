# 检查 working/DH_ElderFemale.blend 的网格与形态键分布，为体型比例调整提供基准数据
import bpy, os, json
from mathutils import Vector

BLEND = bpy.data.filepath
obj = bpy.data.objects["DH_ElderFemale"]
me = obj.data
mw = obj.matrix_world
basis = me.shape_keys.key_blocks["Basis"]

print("OBJECT", obj.name, "dim", list(obj.dimensions))
print("VERTS", len(me.vertices), "POLYS", len(me.polygons))
print("MATERIALS", [m.name if m else None for m in me.materials])
print("SHAPE_KEYS", [k.name for k in me.shape_keys.key_blocks])

# 每个材质区域的顶点分布（世界坐标，基于 Basis）
mat_stats = {}
for p in me.polygons:
    nm = me.materials[p.material_index].name if me.materials[p.material_index] else "?"
    s = mat_stats.setdefault(nm, {"n": 0, "z": [1e9, -1e9], "x": [1e9, -1e9], "y": [1e9, -1e9]})
    for vi in p.vertices:
        w = mw @ basis.data[vi].co
        s["n"] += 1
        s["z"][0] = min(s["z"][0], w.z); s["z"][1] = max(s["z"][1], w.z)
        s["x"][0] = min(s["x"][0], w.x); s["x"][1] = max(s["x"][1], w.x)
        s["y"][0] = min(s["y"][0], w.y); s["y"][1] = max(s["y"][1], w.y)

for nm, s in mat_stats.items():
    print("MAT", nm, "n=", s["n"],
          "z=[%.4f,%.4f]" % tuple(s["z"]),
          "x=[%.4f,%.4f]" % tuple(s["x"]),
          "y=[%.4f,%.4f]" % tuple(s["y"]))

# 全体顶点按高度的分位数，用于设计过渡带
zs = sorted((mw @ basis.data[i].co).z for i in range(len(me.vertices)))
n = len(zs)
print("Z_QUANT", ["%.4f" % zs[int(q * (n - 1))] for q in
                  (0.0, 0.05, 0.1, 0.2, 0.3, 0.4, 0.5, 0.6, 0.7, 0.8, 0.9, 0.95, 1.0)])
xs = sorted(abs((mw @ basis.data[i].co).x) for i in range(len(me.vertices)))
print("ABSX_QUANT", ["%.4f" % xs[int(q * (n - 1))] for q in
                     (0.0, 0.1, 0.25, 0.5, 0.75, 0.9, 0.95, 0.99, 1.0)])

# 各形态键的 delta 幅值上限
for k in me.shape_keys.key_blocks:
    if k.name == "Basis":
        continue
    mx = 0.0
    for i in range(len(me.vertices)):
        d = k.data[i].co - basis.data[i].co
        mx = max(mx, d.length)
    print("KEY", k.name, "max_delta=%.5f" % mx)
print("INSPECT_DONE")
