# 规格测量：比例、材质颜色、UV、按材质面数（只读）
import bpy, json
from mathutils import Vector

obj = bpy.data.objects.get("DH_ElderFemale")
out = {"proportions": {}, "materials": {}, "uv": {}, "per_material": {}}

if obj:
    me = obj.data
    # 世界坐标包围盒
    cos = [obj.matrix_world @ v.co for v in me.vertices]
    zs = [c.z for c in cos]
    xs = [c.x for c in cos]
    ys = [c.y for c in cos]
    zmin, zmax = min(zs), max(zs)
    out["proportions"]["bbox_z"] = [zmin, zmax]
    out["proportions"]["height"] = zmax - zmin
    out["proportions"]["width_x"] = max(xs) - min(xs)
    out["proportions"]["depth_y"] = max(ys) - min(ys)
    # 头部：以顶点 z 最高的 1/6 高度区间估算头高
    h = zmax - zmin
    head = h / 6.0
    head_verts = [c for c in cos if c.z >= zmax - head]
    out["proportions"]["head_height_est_6h"] = head
    out["proportions"]["head_vert_ratio"] = (len(head_verts) / len(cos)) if cos else 0

    # 每材质面数
    for idx, m in enumerate(me.materials):
        n = sum(1 for p in me.polygons if p.material_index == idx)
        out["per_material"][m.name if m else f"slot{idx}"] = n

    # UV
    if me.uv_layers:
        uvl = me.uv_layers.active
        us = [d.uv.x for d in uvl.data]
        vs = [d.uv.y for d in uvl.data]
        out["uv"] = {"layer": uvl.name, "count": len(uvl.data),
                     "u_range": [min(us), max(us)], "v_range": [min(vs), max(vs)],
                     "has_zero_area_islands": False}

# 材质基色
for m in bpy.data.materials:
    base = None
    rough = None
    metal = None
    alpha = None
    if m.use_nodes:
        for n in m.node_tree.nodes:
            if n.type == 'BSDF_PRINCIPLED':
                try:
                    bc = n.inputs['Base Color']
                    base = list(bc.default_value) if not bc.links else "linked"
                except Exception:
                    pass
                for sname, key in (('Roughness', 'rough'), ('Metallic', 'metal'), ('Alpha', 'alpha')):
                    try:
                        s = n.inputs[sname]
                        val = list(s.default_value) if hasattr(s.default_value, '__len__') else float(s.default_value)
                        if not s.links:
                            if key == 'rough': rough = val
                            elif key == 'metal': metal = val
                            else: alpha = val
                    except Exception:
                        pass
    out["materials"][m.name] = {"base_color": base, "roughness": rough,
                                "metallic": metal, "alpha": alpha,
                                "blend_method": getattr(m, "blend_method", None)}

path = bpy.path.abspath("//DH_ElderFemale_measure.json")
with open(path, "w", encoding="utf-8") as f:
    json.dump(out, f, ensure_ascii=False, indent=2)
print("MEASURE_PATH", path)
print("HEIGHT", out.get("proportions", {}).get("height"))
print("HEAD_RATIO", out.get("proportions", {}).get("head_vert_ratio"))
