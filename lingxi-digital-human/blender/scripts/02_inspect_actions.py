# 只读：导出现有 action 的驱动对象、数据路径与数值范围
import bpy, json

out = []
for a in bpy.data.actions:
    rec = {"name": a.name, "frame_range": list(a.frame_range), "tracks": []}
    for layer in a.layers:
        for strip in layer.strips:
            for slot in a.slots:
                try:
                    cb = strip.channelbag(slot)
                except Exception:
                    cb = None
                if cb is None:
                    continue
                for fc in cb.fcurves:
                    vals = [round(k.co.y, 4) for k in fc.keyframe_points]
                    rec["tracks"].append({
                        "data_path": fc.data_path,
                        "array_index": fc.array_index,
                        "points": len(fc.keyframe_points),
                        "min": min(vals) if vals else None,
                        "max": max(vals) if vals else None,
                    })
    out.append(rec)

path = bpy.path.abspath("//DH_ElderFemale_actions.json")
with open(path, "w", encoding="utf-8") as f:
    json.dump(out, f, ensure_ascii=False, indent=2)
print("ACTIONS_PATH", path)
for r in out:
    print(r["name"], "tracks=", len(r["tracks"]))
    for t in r["tracks"]:
        print("   ", t["data_path"], "idx", t["array_index"], "pts", t["points"], "min", t["min"], "max", t["max"])
