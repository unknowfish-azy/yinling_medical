#!/usr/bin/env python3
"""把新增知识主题的同义词与实体写入检索词表。"""
import json
from pathlib import Path

PATH = Path(__file__).resolve().parents[2] / "src" / "main" / "resources" / "knowledge" / "knowledge-lexicon.json"

SYNONYMS = {
    "腿抽筋": ["低钾", "电解质"],
    "看东西发黄": ["地高辛", "黄绿视"],
    "看东西发绿": ["地高辛", "黄绿视"],
    "黄绿视": ["地高辛"],
    "黑便": ["消化道出血"],
    "柏油便": ["消化道出血"],
    "说胡话": ["谵妄"],
    "突然糊涂": ["谵妄"],
    "漏尿": ["尿失禁"],
    "尿裤子": ["尿失禁"],
    "脚烂": ["糖尿病足"],
    "打呼噜": ["睡眠呼吸暂停"],
    "憋醒": ["睡眠呼吸暂停"],
    "耳背": ["听力下降"],
    "听不清": ["听力下降"],
    "眼睛花": ["视力下降"],
    "皮肤痒": ["瘙痒"],
    "晕倒": ["晕厥"],
    "肌肉疼": ["他汀", "肌肉疼痛"],
    "造影": ["造影剂", "二甲双胍"],
    "绿叶菜": ["华法林", "维生素K"],
    "预先交代": ["预立医疗"],
    "要不要抢救": ["预立医疗", "安宁疗护"],
    "用药复核": ["多重用药", "药师"],
    "中风有什么前兆": ["卒中", "信号"],
    "中风前兆有哪些": ["卒中", "信号"],
    "脑梗有什么表现": ["卒中", "信号"],
}

ENTITIES = [
    {"name": "维生素K", "aliases": ["维生素K", "绿叶菜"], "weight": 20},
    {"name": "地高辛", "aliases": ["地高辛", "黄绿视"], "weight": 24},
    {"name": "左甲状腺素", "aliases": ["左甲状腺素", "优甲乐"], "weight": 24},
    {"name": "阿仑膦酸钠", "aliases": ["阿仑膦酸钠", "福善美"], "weight": 24},
    {"name": "氯吡格雷", "aliases": ["氯吡格雷", "波立维"], "weight": 24},
    {"name": "利尿剂", "aliases": ["利尿剂", "呋塞米", "速尿"], "weight": 22},
    {"name": "他汀", "aliases": ["他汀", "阿托伐他汀", "瑞舒伐他汀"], "weight": 22},
    {"name": "晕厥", "aliases": ["晕厥", "晕倒", "黑蒙"], "weight": 22},
    {"name": "脓毒症", "aliases": ["脓毒症", "败血症", "感染性休克"], "weight": 24},
    {"name": "消化道出血", "aliases": ["消化道出血", "黑便", "柏油便", "呕血"], "weight": 24},
    {"name": "谵妄", "aliases": ["谵妄", "说胡话", "突然糊涂"], "weight": 24},
    {"name": "糖尿病足", "aliases": ["糖尿病足", "脚烂", "足溃疡"], "weight": 24},
    {"name": "尿失禁", "aliases": ["尿失禁", "漏尿", "尿裤子"], "weight": 22},
    {"name": "睡眠呼吸暂停", "aliases": ["睡眠呼吸暂停", "打呼噜", "憋醒"], "weight": 24},
    {"name": "多重用药", "aliases": ["多重用药", "用药复核", "处方精简"], "weight": 22},
    {"name": "听力下降", "aliases": ["听力下降", "耳背", "听不清"], "weight": 20},
    {"name": "视力下降", "aliases": ["视力下降", "眼睛花", "看不清"], "weight": 20},
    {"name": "瘙痒", "aliases": ["瘙痒", "皮肤痒"], "weight": 18},
    {"name": "预立医疗", "aliases": ["预立医疗", "预立医嘱", "要不要抢救"], "weight": 20},
]


def main() -> int:
    data = json.loads(PATH.read_text(encoding="utf-8"))
    synonyms = data.setdefault("synonyms", {})
    for key, values in SYNONYMS.items():
        merged = synonyms.get(key, [])
        for value in values:
            if value not in merged:
                merged.append(value)
        synonyms[key] = merged

    entities = data.setdefault("entities", [])
    by_name = {item["name"]: item for item in entities if isinstance(item, dict) and "name" in item}
    added = 0
    for item in ENTITIES:
        if item["name"] in by_name:
            target = by_name[item["name"]]
            aliases = target.setdefault("aliases", [])
            for alias in item["aliases"]:
                if alias not in aliases:
                    aliases.append(alias)
        else:
            entities.append(item)
            added += 1

    data["version"] = "1.6"
    data["note"] = data.get("note", "") + " 2026-12-05 增补卒中前兆口语说法，避免被房颤/急救条目抢首位。"
    PATH.write_text(json.dumps(data, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"SYNONYMS={len(synonyms)} ENTITIES={len(entities)} ENTITIES_ADDED={added} VERSION={data['version']}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())