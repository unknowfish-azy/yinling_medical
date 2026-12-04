#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""照片核验 · 图像层评测（第一步：真实照片 -> OCR 文字）

职责边界：本脚本只做「读图 -> OCR -> 落一份 JSON」，**不做判定**。
判定仍然交给 Java 侧的 OcrTextMatcher，保证线上、文本层回归、图像层评测
用的是同一套相似度与阈值，不会出现两套规则各说各话。

为什么要分成两步：
  Python 的图像/OCR 生态成熟（Pillow + tesseract），Java 侧不该为了评测引入依赖；
  但判定规则已经在 Java 里，重复实现一遍迟早会漂移。于是把「识别」和「判定」拆开，
  中间用一份 JSON 交接。

前提：
  1. 按 photo-manifest.csv 采集真实照片，放到 scripts/ocr-benchmark/photos/
  2. pip install pillow pytesseract；并安装 tesseract（含 chi_sim 语言包）

没有照片或没有 OCR 引擎时，脚本会明确打印 SKIP 并**不产出任何指标**——
用合成图自证识别率没有意义，宁可不给数字。
"""
import csv
import json
import os
import sys

BASE = os.path.dirname(os.path.abspath(__file__))
MANIFEST = os.path.join(BASE, "photo-manifest.csv")
OUTPUT = os.path.join(BASE, "image-ocr-results.json")


def load_rows():
    if not os.path.isfile(MANIFEST):
        print("SKIP 找不到 photo-manifest.csv")
        return []
    with open(MANIFEST, encoding="utf-8-sig") as handle:
        return [row for row in csv.DictReader(handle) if (row.get("caseId") or "").strip()]


def main():
    rows = load_rows()
    if not rows:
        return 0

    existing = []
    missing = []
    for row in rows:
        path = os.path.join(BASE, row["photoFile"].replace("/", os.sep))
        if os.path.isfile(path) and os.path.getsize(path) > 0:
            existing.append((row, path))
        else:
            missing.append(row["caseId"])

    print("清单 %d 条，已采集照片 %d 张，缺少 %d 张" % (len(rows), len(existing), len(missing)))
    if not existing:
        print("SKIP 未采集到任何真实照片，不生成指标。")
        print("     采集方法见 README：photos/ 目录 + photo-manifest.csv 的 truth 列。")
        print("     缺少示例：" + ", ".join(missing[:8]))
        return 0

    try:
        from PIL import Image  # noqa: F401
        import pytesseract
    except Exception as exc:  # pragma: no cover - 环境相关
        print("SKIP 缺少 OCR 依赖（pillow / pytesseract）：%s" % exc)
        print("     图像层评测需要真实 OCR 引擎，不在无引擎环境下给假数据。")
        return 0

    results = []
    for row, path in existing:
        try:
            text = pytesseract.image_to_string(path, lang="chi_sim+eng")
            lines = [line.strip() for line in text.splitlines() if line.strip()]
            results.append({
                "caseId": row["caseId"],
                "expectedDrug": row.get("expectedDrug", ""),
                "truth": (row.get("truth") or "").strip(),
                "variant": row.get("variant", ""),
                "ocrLines": lines,
            })
        except Exception as exc:  # pragma: no cover
            print("WARN %s OCR 失败：%s" % (row["caseId"], exc))

    if not results:
        print("SKIP 所有照片都 OCR 失败，未生成结果")
        return 0

    with open(OUTPUT, "w", encoding="utf-8") as handle:
        json.dump(results, handle, ensure_ascii=False, indent=2)
    print("已写出 %s（%d 条）" % (os.path.basename(OUTPUT), len(results)))
    print("下一步：mvn -Dtest=OcrImageLayerBenchmarkTest test")
    return 0


if __name__ == "__main__":
    sys.exit(main())
