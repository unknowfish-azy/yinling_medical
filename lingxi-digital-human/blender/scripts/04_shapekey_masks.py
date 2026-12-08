# 只读：从现有 shape key 的位移反推眼/眉/嘴/颊顶点遮罩
import bpy, json
from mathutils import Vector

obj = bpy.data.objects["DH_ElderFemale"]
me = obj.data
mw = obj.matrix_world
ks = me.shape_keys
basis = ks.key_blocks["Basis"]

def world_co(i):
    return mw @ me.vertices[i].co

masks = {}
for name in ks.key_blocks.keys():
    if name == "Basis":
        continue
    kb = ks.key_blocks[name]
    idxs = []
    deltas = []
    for i, vt in enumerate(kb.data):
        d = vt.co - basis.data[i].co
        if d.length > 1e-5:
            idxs.append(i)
            deltas.append((d.x, d.y, d.z))
    if not idxs:
        masks[name] = {"count": 0}
        continue
    pts = [world_co(i) for i in idxs]
    xs = [p.x for p in pts]; ys = [p.y for p in pts]; zs = [p.z for p in pts]
    # 位移主方向
    import statistics
    dx = [d[0] for d in deltas]; dy = [d[1] for d in deltas]; dz = [d[2] for d in deltas]
    masks[name] = {
        "count": len(idxs),
        "bbox_x": [round(min(xs),4), round(max(xs),4)],
        "bbox_y": [round(min(ys),4), round(max(ys),4)],
        "bbox_z": [round(min(zs),4), round(max(zs),4)],
        "center": [round((min(xs)+max(xs))/2,4), round((min(ys)+max(ys))/2,4), round((min(zs)+max(zs))/2,4)],
        "delta_mean": [round(statistics.mean(dx),4), round(statistics.mean(dy),4), round(statistics.mean(dz),4)],
        "delta_max_abs": [round(max(abs(v) for v in dx),4), round(max(abs(v) for v in dy),4), round(max(abs(v) for v in dz),4)],
        "vertex_indices": idxs[:20],
    }
    print(name, "count", len(idxs), "center", masks[name]["center"],
          "dmean", masks[name]["delta_mean"], "dmax", masks[name]["delta_max_abs"])

path = bpy.path.abspath("//DH_ElderFemale_masks.json")
with open(path, "w", encoding="utf-8") as f:
    json.dump(masks, f, ensure_ascii=False, indent=2)
print("MASKS_PATH", path)
