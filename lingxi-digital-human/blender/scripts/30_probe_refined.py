# 量化测量精修后模型的关键体型指标，用于判断是否接近正常人体工学比例
import bpy, os, json
from mathutils import Vector

obj = bpy.data.objects["DH_ElderFemale"]
me = obj.data
mw = obj.matrix_world
basis = me.shape_keys.key_blocks["Basis"]

V = [mw @ basis.data[i].co for i in range(len(me.vertices))]
mat_of = {}
for p in me.polygons:
    for vi in p.vertices:
        mat_of[vi] = me.materials[p.material_index].name if me.materials[p.material_index] else ""

zmin = min(v.z for v in V)
zmax = max(v.z for v in V)
H = zmax - zmin

def band(lo, hi, mats=None):
    return [v for i, v in enumerate(V) if lo <= v.z < hi and (mats is None or mat_of.get(i) in mats)]

HEAD = ("MAT_DH_Skin", "MAT_DH_Hair")
head = band(1.24, zmax + 1e-6, HEAD)
head_h = (max(v.z for v in head) - min(v.z for v in head)) if head else 0
head_w = 2 * max((abs(v.x) for v in head), default=0)

def max_abs_x(lo, hi, mats=None):
    b = band(lo, hi, mats)
    return 2 * max((abs(v.x) for v in b), default=0)

shoulder_w = max_abs_x(1.00, 1.28)
chest_w = max_abs_x(0.88, 1.05)
waist_w = max_abs_x(0.72, 0.88)
hip_w = max_abs_x(0.60, 0.72)
thigh_w = max_abs_x(0.36, 0.60)
knee_w = max_abs_x(0.20, 0.36)
ankle_w = max_abs_x(0.02, 0.20)
hand_w = max_abs_x(0.56, 0.80, ("MAT_DH_Skin",))

# 腿粗（单腿）：取左右两组在 z 0.30~0.55 的横向跨度
legs = band(0.30, 0.55)
legR = [v.x for v in legs if v.x > 0.02]
legL = [v.x for v in legs if v.x < -0.02]
leg_w = 0.0
if legR and legL:
    leg_w = 0.5 * ((max(legR) - min(legR)) + (max(legL) - min(legL)))

res = {
    "height": round(H, 4),
    "head_height": round(head_h, 4),
    "head_body_ratio": round(H / head_h, 2) if head_h else 0,
    "head_width": round(head_w, 4),
    "widths": {
        "shoulder_1.00-1.28": round(shoulder_w, 4),
        "chest_0.88-1.05": round(chest_w, 4),
        "waist_0.72-0.88": round(waist_w, 4),
        "hip_0.60-0.72": round(hip_w, 4),
        "thigh_0.36-0.60": round(thigh_w, 4),
        "knee_0.20-0.36": round(knee_w, 4),
        "ankle_0.02-0.20": round(ankle_w, 4),
        "hand_0.56-0.80": round(hand_w, 4),
        "single_leg_0.30-0.55": round(leg_w, 4),
    },
    "ratio_to_height": {
        "head": round(head_w / H, 4),
        "shoulder": round(shoulder_w / H, 4),
        "hip": round(hip_w / H, 4),
        "hand": round(hand_w / H, 4),
    },
}
print(json.dumps(res, ensure_ascii=False, indent=2))
with open(os.path.join(os.path.dirname(bpy.data.filepath), "DH_ElderFemale_metrics.json"), "w", encoding="utf-8") as f:
    json.dump(res, f, ensure_ascii=False, indent=2)
print("PROBE_DONE")
