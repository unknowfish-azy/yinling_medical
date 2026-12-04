# -*- coding: utf-8 -*-
"""生成药盒照片核验评测集（文本层），输出到 src/main/resources/evaluation/ocr-verify-set.json

为什么是"文本层"而不是 100 张图片：
线上判定的最后一步是"OCR 文字 vs 计划药名"的相似度（见 OcrTextMatcher），
阈值调高调低影响的就是这一步。用标注好的文字对可以把这一步的漏检率/误判率
跑成可复现的回归，而真实照片只额外引入 OCR 识别误差。
真实照片的评测集模板见同目录 photo-manifest.csv，采集后由 run-photo-check 接管
（当前脚本不伪造图片，避免"用合成图证明识别率"这种自证）。

用法：python scripts/ocr-benchmark/build_set.py
"""
import csv
import json
import os

# (通用名, 商品名, 规格, 类别) —— 取自 src/main/java/com/example/ylysh/catalog/DrugCatalog.java
DRUGS = [
    ("华法林", "", "2.5mg", "抗凝"),
    ("阿司匹林", "拜阿司匹灵", "100mg", "抗血小板"),
    ("氯吡格雷", "波立维", "75mg", "抗血小板"),
    ("利伐沙班", "拜瑞妥", "10mg", "抗凝"),
    ("达比加群酯", "泰毕全", "110mg", "抗凝"),
    ("替格瑞洛", "倍林达", "90mg", "抗血小板"),
    ("二甲双胍", "格华止", "0.5g", "降糖"),
    ("格列美脲", "亚莫利", "2mg", "降糖"),
    ("格列齐特", "达美康", "30mg", "降糖"),
    ("格列本脲", "优降糖", "2.5mg", "降糖"),
    ("阿卡波糖", "拜唐苹", "50mg", "降糖"),
    ("西格列汀", "捷诺维", "100mg", "降糖"),
    ("美托洛尔", "倍他乐克", "25mg", "降压"),
    ("比索洛尔", "康忻", "5mg", "降压"),
    ("地高辛", "", "0.25mg", "强心"),
    ("胺碘酮", "可达龙", "0.2g", "抗心律失常"),
    ("硝苯地平", "拜新同", "30mg", "降压"),
    ("氨氯地平", "络活喜", "5mg", "降压"),
    ("非洛地平", "波依定", "5mg", "降压"),
    ("尼莫地平", "尼膜同", "30mg", "改善脑循环"),
    ("缬沙坦", "代文", "80mg", "降压"),
    ("氯沙坦", "科素亚", "50mg", "降压"),
    ("厄贝沙坦", "安博维", "150mg", "降压"),
    ("卡托普利", "开博通", "25mg", "降压"),
    ("依那普利", "依苏", "10mg", "降压"),
    ("培哚普利", "雅施达", "4mg", "降压"),
    ("氢氯噻嗪", "", "25mg", "利尿"),
    ("呋塞米", "速尿", "20mg", "利尿"),
    ("螺内酯", "安体舒通", "20mg", "利尿"),
    ("单硝酸异山梨酯", "欣康", "20mg", "抗心绞痛"),
    ("阿托伐他汀", "立普妥", "20mg", "调脂"),
    ("辛伐他汀", "舒降之", "20mg", "调脂"),
    ("瑞舒伐他汀", "可定", "10mg", "调脂"),
    ("奥美拉唑", "洛赛克", "20mg", "抑酸"),
    ("泮托拉唑", "潘妥洛克", "40mg", "抑酸"),
    ("铝碳酸镁", "达喜", "0.5g", "抗酸"),
    ("多奈哌齐", "安理申", "5mg", "认知改善"),
    ("美金刚", "易倍申", "10mg", "认知改善"),
    ("左乙拉西坦", "开浦兰", "0.5g", "抗癫痫"),
    ("左甲状腺素", "优甲乐", "50μg", "甲状腺"),
]

# 商品名不含通用名的组合：字面比对必然偏低，用于检验"别名归一"是否生效
BRAND_ONLY = [
    ("阿司匹林", "拜阿司匹灵", "100mg"),
    ("二甲双胍", "格华止", "0.5g"),
    ("氯吡格雷", "波立维", "75mg"),
    ("氨氯地平", "络活喜", "5mg"),
    ("缬沙坦", "代文", "80mg"),
    ("美托洛尔", "倍他乐克", "25mg"),
    ("硝苯地平", "拜新同", "30mg"),
    ("厄贝沙坦", "安博维", "150mg"),
    ("胺碘酮", "可达龙", "0.2g"),
    ("格列美脲", "亚莫利", "2mg"),
]

# OCR 单字错误：形近字替换，模拟药盒字体模糊
TYPO = [
    ("阿司匹林", "阿司匹材", "100mg"),
    ("二甲双胍", "二甲双瓜", "0.5g"),
    ("氨氯地平", "氨氯地乎", "5mg"),
    ("硝苯地平", "硝苯地乎", "30mg"),
    ("缬沙坦", "缬沙垣", "80mg"),
    ("美托洛尔", "美托洛而", "25mg"),
    ("格列美脲", "格列美尿", "2mg"),
    ("阿卡波糖", "阿卡波塘", "50mg"),
    ("辛伐他汀", "辛伐他叮", "20mg"),
    ("奥美拉唑", "奥美拉坐", "20mg"),
]

# 不同药（难例）：同类别、名字共享"地平/洛尔/沙坦/他汀"等后缀
DIFFICULT = [
    ("硝苯地平", "氨氯地平"), ("氨氯地平", "非洛地平"), ("美托洛尔", "比索洛尔"),
    ("缬沙坦", "氯沙坦"), ("氯沙坦", "厄贝沙坦"), ("依那普利", "培哚普利"),
    ("阿托伐他汀", "辛伐他汀"), ("辛伐他汀", "瑞舒伐他汀"), ("格列美脲", "格列齐特"),
    ("格列齐特", "格列本脲"), ("奥美拉唑", "泮托拉唑"), ("多奈哌齐", "美金刚"),
    ("呋塞米", "螺内酯"), ("氢氯噻嗪", "呋塞米"), ("利伐沙班", "达比加群酯"),
    ("氯吡格雷", "替格瑞洛"), ("阿司匹林", "氯吡格雷"), ("左乙拉西坦", "卡马西平"),
    ("头孢呋辛", "头孢克肟"), ("阿莫西林", "头孢克肟"),
]

# 不同药（易例）：跨类别，字面几乎不重叠
CROSS = [
    ("二甲双胍", "氨氯地平"), ("阿司匹林", "奥美拉唑"), ("华法林", "维生素"),
    ("地高辛", "铝碳酸镁"), ("螺内酯", "左甲状腺素"), ("阿卡波糖", "布洛芬"),
    ("多奈哌齐", "头孢呋辛"), ("单硝酸异山梨酯", "多潘立酮"), ("胺碘酮", "碳酸钙"),
    ("西格列汀", "美托洛尔"), ("非洛地平", "甲钴胺"), ("尼莫地平", "蒙脱石散"),
    ("卡托普利", "对乙酰氨基酚"), ("培哚普利", "阿奇霉素"), ("瑞舒伐他汀", "塞来昔布"),
    ("左乙拉西坦", "甲硝唑"), ("美金刚", "雷贝拉唑"), ("替格瑞洛", "双氯芬酸"),
    ("达比加群酯", "乳果糖"), ("利伐沙班", "坦索罗辛"),
]

# 不可读：少于 2 个汉字，OCR 只认到英文/数字（药盒背面、反光、模糊）
UNREADABLE = [
    ["100mg 12s", "Bayer AG"],
    ["RX ONLY", "LOT 20250311"],
    ["30 TABLETS", "NDC 1234-5678"],
    ["10ml", "STERILE"],
    ["Batch No. A2503", "EXP 2028-03"],
    ["5mg x 28", "Pfizer"],
    ["H20030001", "OTC"],
    ["COATED TABLET", "60 T"],
    ["2.5mg", "Po/Pr"],
    ["NDC 0597-0138-30", "Rx"],
    ["100 IU/ml", "3ml"],
    ["0.5g", "20 SACHETS"],
    ["AstraZeneca", "20260401"],
    ["TAB 10mg", "Mfd. 2025"],
    ["SIGMA", "REF 30412"],
]


def case(case_id, kind, variant, expected, lines, note=""):
    return {
        "id": case_id,
        "kind": kind,          # same / different / unreadable
        "variant": variant,    # 便于分组看指标
        "expected": expected,
        "lines": lines,
        "note": note,
    }


def build():
    cases = []
    n = 0

    def add(**kwargs):
        nonlocal n
        n += 1
        cases.append(case("OCR-%03d" % n, **kwargs))

    # 1) 完全一致 25 例：药盒正面同时印商品名与通用名
    for generic, brand, strength, _ in DRUGS[:25]:
        head = ("%s %s片 %s" % (brand, generic, strength)) if brand else ("%s片 %s" % (generic, strength))
        add(kind="same", variant="exact", expected="%s片" % generic,
            lines=[head, "国药准字 H20030001"], note="正面清晰，通用名可读")

    # 2) 只印商品名 10 例：字面不像但同成分
    for generic, brand, strength in BRAND_ONLY:
        add(kind="same", variant="brand_only", expected="%s片" % generic,
            lines=[brand, strength], note="只印商品名，需靠药品词典归一")

    # 3) 单字 OCR 错误 10 例
    for generic, typo, strength in TYPO:
        add(kind="same", variant="typo", expected="%s片" % generic,
            lines=["%s片" % typo, strength], note="形近字误识别，仍是同一药")

    # 4) 同类别不同药 20 例（难例）
    for expected, wrong in DIFFICULT:
        add(kind="different", variant="same_class", expected="%s片" % expected,
            lines=["%s片" % wrong, "国药准字 H20100001"], note="同类药，名字共享后缀")

    # 5) 跨类别不同药 20 例（易例）
    for expected, wrong in CROSS:
        add(kind="different", variant="cross_class", expected="%s片" % expected,
            lines=["%s片 10mg" % wrong, "国药准字 H19990001"], note="完全不同的药")

    # 6) 不可读 15 例
    for lines in UNREADABLE:
        add(kind="unreadable", variant="blurred", expected="阿司匹林肠溶片",
            lines=lines, note="只识别到英文/数字，应提示重拍而不是判吃错药")

    return {
        "version": "ocr-verify-1.0",
        "createdAt": "2026-11-14",
        "desc": "药盒照片核验评测集（文本层）。kind=same 表示同一成分（含商品名、形近字），"
                "different 表示不同药，unreadable 表示识别不到汉字。"
                "判定与线上一致：OcrTextMatcher.bestScore + care.photo.* 阈值。",
        "thresholds": {"match": 0.62, "review": 0.38},
        "counts": {
            "same": sum(1 for c in cases if c["kind"] == "same"),
            "different": sum(1 for c in cases if c["kind"] == "different"),
            "unreadable": sum(1 for c in cases if c["kind"] == "unreadable"),
        },
        "cases": cases,
    }


def write_photo_manifest(path, data):
    """真实照片清单模板：字段与文本集对齐，采集后可直接对照"""
    with open(path, "w", newline="", encoding="utf-8-sig") as handle:
        writer = csv.writer(handle)
        writer.writerow(["caseId", "photoFile", "expectedDrug", "planDosage",
                         "truth", "variant", "collectedBy", "collectedAt", "remark"])
        for item in data["cases"]:
            writer.writerow([item["id"], "photos/%s.jpg" % item["id"], item["expected"], "",
                             item["kind"], item["variant"], "", "", item["note"]])


if __name__ == "__main__":
    root = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
    data = build()
    out = os.path.join(root, "src", "main", "resources", "evaluation", "ocr-verify-set.json")
    with open(out, "w", encoding="utf-8") as handle:
        json.dump(data, handle, ensure_ascii=False, indent=2)
    manifest = os.path.join(os.path.dirname(os.path.abspath(__file__)), "photo-manifest.csv")
    write_photo_manifest(manifest, data)
    print("写入 %s：%d 例 %s" % (out, len(data["cases"]), data["counts"]))
    print("写入 %s（真实照片采集清单模板）" % manifest)
