# Stage 0：模型结构审计（只读）
# 用途：统计网格、面数、UV、材质、动作，导出 JSON，不做任何修改。
import bpy, json, os, sys

def tris(obj):
    deps = bpy.context.evaluated_depsgraph_get()
    eo = obj.evaluated_get(deps)
    try:
        me = eo.to_mesh()
    except Exception:
        return -1
    try:
        me.calc_loop_triangles()
        return len(me.loop_triangles)
    except Exception:
        return -1
    finally:
        try:
            eo.to_mesh_clear()
        except Exception:
            pass

out = {
    "file": bpy.data.filepath,
    "objects": [],
    "materials": [],
    "actions": [],
    "images": [],
}
for o in bpy.data.objects:
    rec = {
        "name": o.name,
        "type": o.type,
        "vertices": len(o.data.vertices) if o.type == 'MESH' else None,
        "faces": len(o.data.polygons) if o.type == 'MESH' else None,
        "triangles": tris(o) if o.type == 'MESH' else None,
        "uv_layers": [u.name for u in o.data.uv_layers] if o.type == 'MESH' else [],
        "dimensions": list(o.dimensions) if o.type == 'MESH' else None,
        "location": list(o.location),
        "rotation_mode": o.rotation_mode,
        "shape_keys": [k.name for k in o.data.shape_keys.key_blocks] if (o.type == 'MESH' and o.data.shape_keys) else [],
        "materials": [m.name if m else None for m in o.data.materials] if o.type == 'MESH' else [],
        "armature_bones": len(o.data.bones) if o.type == 'ARMATURE' else None,
        "parent": o.parent.name if o.parent else None,
    }
    out["objects"].append(rec)

for m in bpy.data.materials:
    if not m.use_nodes:
        out["materials"].append({"name": m.name, "nodes": "no-nodes"})
        continue
    nt = m.node_tree
    by_type = {}
    for n in nt.nodes:
        by_type.setdefault(n.type, []).append(n.name)
    uv_nodes = []
    for n in nt.nodes:
        if n.type in ('UV_MAP', 'UVMAP'):
            uv_nodes.append({"node": n.name, "layer": getattr(n, "uv_map", "")})
    tex_nodes = []
    for n in nt.nodes:
        if n.type == 'TEX_IMAGE':
            tex_nodes.append({"node": n.name, "image": n.image.name if n.image else None})
    out["materials"].append({
        "name": m.name,
        "nodes": by_type,
        "uv_nodes": uv_nodes,
        "texture_nodes": tex_nodes,
        "pbr": [{"node": n.name, "input": s.name,
                 "default": (list(s.default_value) if hasattr(s.default_value, '__len__')
                             else float(s.default_value) if isinstance(s.default_value, (int, float)) else None)}
                for n in nt.nodes if n.type == 'BSDF_PRINCIPLED'
                for s in n.inputs if s.name in ('Base Color', 'Roughness', 'Metallic',
                                                'Specular IOR Level', 'Specular', 'Alpha')
                and s.links == []],
        "alpha_blend_method": getattr(m, "blend_method", None),
    })

def action_fcurve_count(a):
    """Blender 5.x 分层动作（Action Layers）兼容统计 fcurve 数。"""
    total = 0
    try:
        if hasattr(a, "fcurves") and not isinstance(getattr(a, "fcurves", None), (list, tuple)):
            pass
    except Exception:
        pass
    try:
        for layer in a.layers:
            for strip in layer.strips:
                for slot in a.slots:
                    try:
                        cb = strip.channelbag(slot)
                        if cb is not None:
                            total += len(cb.fcurves)
                    except Exception:
                        continue
    except Exception:
        pass
    if total == 0 and hasattr(a, "fcurves"):
        try:
            total = len(a.fcurves)
        except Exception:
            total = 0
    return total


for a in bpy.data.actions:
    out["actions"].append({"name": a.name, "frame_range": list(a.frame_range),
                           "fcurves": action_fcurve_count(a),
                           "slots": [getattr(s, "identifier", "?") for s in a.slots]})

for im in bpy.data.images:
    out["images"].append({"name": im.name, "size": list(im.size), "packed": im.packed_file is not None})

out["total_triangles"] = sum(r["triangles"] for r in out["objects"] if r["triangles"] and r["triangles"] > 0)

# 与当前打开文件同目录输出（审计副本写入 source/，不污染 working/）
path = bpy.path.abspath("//DH_ElderFemale_audit.json")
with open(path, "w", encoding="utf-8") as f:
    json.dump(out, f, ensure_ascii=False, indent=2)
print("AUDIT_JSON_PATH", path)
print("AUDIT_TOTAL_TRIANGLES", out["total_triangles"])
print("AUDIT_OBJECTS", len(out["objects"]))
