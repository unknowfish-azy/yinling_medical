# 探测 refined 工程的可绑定性：网格规模、包围盒、材质槽、形态键、是否已有骨架
import bpy, json, os
from mathutils import Vector

report = {"file": bpy.data.filepath, "objects": [], "armatures": []}
for obj in bpy.data.objects:
    item = {"name": obj.name, "type": obj.type}
    if obj.type == 'MESH':
        me = obj.data
        item.update({
            "verts": len(me.vertices),
            "polys": len(me.polygons),
            "materials": [m.name if m else None for m in me.materials],
            "shape_keys": len(me.shape_keys.key_blocks) if me.shape_keys else 0,
            "vertex_groups": [g.name for g in obj.vertex_groups],
            "modifiers": [m.type for m in obj.modifiers],
        })
        mw = obj.matrix_world
        pts = [mw @ v.co for v in me.vertices]
        if pts:
            item["bbox_min"] = [round(min(p[i] for p in pts), 4) for i in range(3)]
            item["bbox_max"] = [round(max(p[i] for p in pts), 4) for i in range(3)]
    if obj.type == 'ARMATURE':
        report["armatures"].append({"name": obj.name, "bones": [b.name for b in obj.data.bones]})
    report["objects"].append(item)

out = os.path.join(os.path.dirname(bpy.data.filepath), "rig_input_probe.json")
with open(out, "w", encoding="utf-8") as f:
    json.dump(report, f, ensure_ascii=False, indent=2)
print("PROBE_DONE", out)
print(json.dumps(report, ensure_ascii=False))