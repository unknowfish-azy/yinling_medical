# 只读：按材质槽统计面中心空间分布，并输出头部顶点 z 直方图，用于定位眼/眉/嘴/颊/下颌
import bpy, json
from mathutils import Vector

obj = bpy.data.objects["DH_ElderFemale"]
me = obj.data
mw = obj.matrix_world

slots = {}
for idx, m in enumerate(me.materials):
    slots[idx] = {"name": m.name if m else f"slot{idx}", "centers": []}

for p in me.polygons:
    c = mw @ p.center
    slots[p.material_index]["centers"].append((c.x, c.y, c.z))

summary = {}
for idx, s in slots.items():
    cs = s["centers"]
    if not cs:
        continue
    xs = [c[0] for c in cs]; ys = [c[1] for c in cs]; zs = [c[2] for c in cs]
    summary[s["name"]] = {
        "faces": len(cs),
        "x": [round(min(xs), 4), round(max(xs), 4)],
        "y": [round(min(ys), 4), round(max(ys), 4)],
        "z": [round(min(zs), 4), round(max(zs), 4)],
        "center": [round((min(xs)+max(xs))/2, 4), round((min(ys)+max(ys))/2, 4), round((min(zs)+max(zs))/2, 4)],
    }

# 头部顶点 z 直方图（按 0.02m 分桶）
head_bins = {}
for v in me.vertices:
    c = mw @ v.co
    if c.z >= 1.35:
        b = round(c.z, 2)
        head_bins[b] = head_bins.get(b, 0) + 1

# 眼睛候选：x 分布在两侧、z 在头部中上、材质为 Eye/EyeWhite
eye_pts = []
for idx, m in enumerate(me.materials):
    if m and m.name in ("DH_Eye", "DH_EyeWhite"):
        for p in me.polygons:
            if p.material_index == idx:
                eye_pts.append(tuple(mw @ p.center))
eye_xs = [p[0] for p in eye_pts]; eye_zs = [p[2] for p in eye_pts]; eye_ys = [p[1] for p in eye_pts]
eye = None
if eye_pts:
    eye = {"x": [round(min(eye_xs),4), round(max(eye_xs),4)],
           "y": [round(min(eye_ys),4), round(max(eye_ys),4)],
           "z": [round(min(eye_zs),4), round(max(eye_zs),4)]}

out = {"slots": summary, "head_z_hist": head_bins, "eye_region": eye}
path = bpy.path.abspath("//DH_ElderFemale_regions.json")
with open(path, "w", encoding="utf-8") as f:
    json.dump(out, f, ensure_ascii=False, indent=2)
print("REGIONS_PATH", path)
print("EYE", json.dumps(eye))
for k, v in summary.items():
    print(k, v["faces"], "x", v["x"], "y", v["y"], "z", v["z"])
