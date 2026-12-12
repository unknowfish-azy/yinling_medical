# 分析网格连通块：确定各身体部件是否独立，为「按部件精准分配权重」提供依据
import bpy, bmesh, json, os
from mathutils import Vector

obj = bpy.data.objects["DH_ElderFemale"]
me = obj.data
mw = obj.matrix_world

bm = bmesh.new()
bm.from_mesh(me)
bm.verts.ensure_lookup_table()

seen = set()
components = []
for v in bm.verts:
    if v.index in seen:
        continue
    stack = [v]
    seen.add(v.index)
    verts = []
    while stack:
        cur = stack.pop()
        verts.append(cur.index)
        for e in cur.link_edges:
            other = e.other_vert(cur)
            if other.index not in seen:
                seen.add(other.index)
                stack.append(other)
    components.append(verts)

# 每个连通块的面材质与包围盒
vert_mat = {}
for f in bm.faces:
    for vi in f.verts:
        vert_mat.setdefault(vi.index, set()).add(f.material_index)

report = []
for ci, verts in enumerate(sorted(components, key=len, reverse=True)):
    pts = [mw @ bm.verts[i].co for i in verts]
    mats = set()
    for i in verts:
        mats.update(vert_mat.get(i, set()))
    report.append({
        "id": ci,
        "verts": len(verts),
        "mats": sorted({me.materials[m].name for m in mats}),
        "x": [round(min(p.x for p in pts), 3), round(max(p.x for p in pts), 3)],
        "y": [round(min(p.y for p in pts), 3), round(max(p.y for p in pts), 3)],
        "z": [round(min(p.z for p in pts), 3), round(max(p.z for p in pts), 3)],
    })

bm.free()
out = os.path.join(os.path.dirname(bpy.data.filepath), "mesh_components.json")
with open(out, "w", encoding="utf-8") as f:
    json.dump(report, f, ensure_ascii=False, indent=2)
print("COMPONENTS", len(report), out)
for r in report:
    print(r)