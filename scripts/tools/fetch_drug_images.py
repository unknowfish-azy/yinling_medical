#!/usr/bin/env python3
"""药物图片素材采集（仅收录自由授权来源）。

数据来源：Wikimedia Commons（https://commons.wikimedia.org）。
合规策略：
  - 仅接受自由授权（CC0 / CC BY / CC BY-SA / GFDL / Public Domain）；
  - 拒绝 fair use、non-free、版权保留等结果；
  - 每条记录保留作者、授权、来源链接与采集时间，便于后续人工复核；
  - 未命中的药物在 manifest 中保留条目并标记 status=missing，不猜测、不使用来源不明图片。

用法：
    python fetch_drug_images.py                # 采集并生成 manifest
    python fetch_drug_images.py --dry-run      # 只探测不下载
"""

from __future__ import annotations

import argparse
import csv
import json
import sys
import time
import urllib.parse
import urllib.request
from datetime import datetime, timezone
from pathlib import Path

API = "https://commons.wikimedia.org/w/api.php"
UA = ("YlyshDrugAssetCollector/1.0 (research project; "
      "contact: cn18569802632@gmail.com) Python-urllib")
FREE_LICENSE_HINTS = ("cc0", "cc-by", "cc by", "public domain", "pd-", "gfdl")
REJECT_LICENSE_HINTS = ("fair use", "fair-use", "non-free", "nonfree", "copyright", "copyrighted")
MEDIA_TYPE = {"image/jpeg": ".jpg", "image/png": ".png", "image/webp": ".webp",
              "image/svg+xml": ".svg"}

ROOT = Path(__file__).resolve().parents[2]
CSV_PATH = ROOT / "scripts" / "tools" / "drug_en_names.csv"
OUT_DIR = ROOT / "src" / "main" / "resources" / "static" / "drug-assets" / "images"
MANIFEST_PATH = ROOT / "src" / "main" / "resources" / "static" / "drug-assets" / "manifest.json"


def api_get(params: dict) -> dict:
    params = {**params, "format": "json", "formatversion": "2"}
    url = API + "?" + urllib.parse.urlencode(params)
    for attempt in range(5):
        req = urllib.request.Request(url, headers={"User-Agent": UA})
        try:
            with urllib.request.urlopen(req, timeout=30) as resp:
                return json.loads(resp.read().decode("utf-8"))
        except urllib.error.HTTPError as exc:
            if exc.code == 429:
                time.sleep(20 * (attempt + 1))
                continue
            raise
    raise RuntimeError("Wikimedia API 持续限流（HTTP 429）")


def search(query: str, limit: int = 8) -> list[str]:
    data = api_get({
        "action": "query", "list": "search", "srnamespace": "6",
        "srlimit": str(limit), "srsearch": query,
    })
    return [item["title"] for item in data.get("query", {}).get("search", [])]


def image_info(titles: list[str]) -> dict[str, dict]:
    if not titles:
        return {}
    result: dict[str, dict] = {}
    # MediaWiki 对未登录用户单次最多返回 10 个文件信息，必须分批
    for i in range(0, len(titles), 10):
        data = api_get({
            "action": "query", "prop": "imageinfo", "iiprop": "url|size|mime|extmetadata",
            "iiurlwidth": "800", "titles": "|".join(titles[i:i + 10]),
        })
        for page in data.get("query", {}).get("pages", []):
            info = (page.get("imageinfo") or [{}])[0]
            result[page.get("title", "")] = info
    return result


def download_url(info: dict) -> str:
    """SVG 取原文件（矢量保真），位图取 800px 缩略图。"""
    if info.get("mime") == "image/svg+xml":
        return info.get("url") or ""
    return info.get("thumburl") or info.get("url") or ""


def is_safe_svg(path: Path) -> bool:
    """SVG 可能内嵌脚本，入库前拦一道。"""
    try:
        return "<script" not in path.read_text(encoding="utf-8", errors="replace").lower()
    except Exception:  # noqa: BLE001
        return False


def license_is_free(info: dict) -> tuple[bool, str]:
    meta = info.get("extmetadata", {})
    short = (meta.get("LicenseShortName", {}) or {}).get("value", "") or ""
    license_text = (meta.get("License", {}) or {}).get("value", "") or ""
    blob = (short + " " + license_text).lower()
    if any(hint in blob for hint in REJECT_LICENSE_HINTS):
        return False, short
    if any(hint in blob for hint in FREE_LICENSE_HINTS):
        return True, short
    return False, short


def attribution(info: dict) -> tuple[str, str]:
    meta = info.get("extmetadata", {})
    author = (meta.get("Artist", {}) or {}).get("value", "") or ""
    if author:
        import re
        author = re.sub(r"<[^>]+>", "", author).strip()
    credit = (meta.get("Credit", {}) or {}).get("value", "") or ""
    if credit:
        import re
        credit = re.sub(r"<[^>]+>", "", credit).strip()
    return author, credit


def score(title: str, info: dict) -> int:
    t = title.lower()
    s = 0
    for kw, w in (("tablet", 30), ("pill", 30), ("capsule", 25), ("ampoule", 20),
                  ("vial", 20), ("inj", 15), ("pharma", 10), ("package", 10),
                  ("box", 5), ("strip", 10), ("syrup", 10), ("ointment", 10)):
        if kw in t:
            s += w
    s += min(int(info.get("width", 0)) // 400, 10)
    return s


def download(url: str, dest: Path) -> int:
    req = urllib.request.Request(url, headers={"User-Agent": UA})
    with urllib.request.urlopen(req, timeout=60) as resp:
        data = resp.read()
    dest.write_bytes(data)
    return len(data)


def try_download(url: str, dest: Path) -> tuple[bool, int, str]:
    try:
        return True, download(url, dest), ""
    except Exception as exc:  # noqa: BLE001 - 采集脚本需对单张图片失败降级
        return False, 0, f"{type(exc).__name__}: {exc}"


def retry_missing(args: argparse.Namespace) -> int:
    manifest = json.loads(MANIFEST_PATH.read_text(encoding="utf-8"))
    items = manifest["items"]
    queries = {
        "胰岛素": ["Insulin vial", "Insulin injection", "insulin pen"],
        "美托洛尔": ["Metoprolol tablets", "Metoprolol"],
        "硝苯地平": ["Nifedipine capsules", "Nifedipine"],
        "氨氯地平": ["Amlodipine tablets", "Amlodipine"],
        "氯沙坦": ["Losartan tablets", "Losartan"],
        "辛伐他汀": ["Simvastatin tablets", "Simvastatin"],
        "格列本脲": ["Glibenclamide tablets", "Glibenclamide"],
        "阿卡波糖": ["Acarbose tablets", "Acarbose"],
        "左氧氟沙星": ["Levofloxacin tablets", "Levofloxacin"],
        "阿奇霉素": ["Azithromycin tablets", "Azithromycin"],
        "塞来昔布": ["Celecoxib capsules", "Celecoxib"],
        "丙戊酸钠": ["Sodium valproate tablets", "Valproate"],
        "沙丁胺醇": ["Salbutamol inhaler", "Salbutamol"],
        "布地奈德福莫特罗": ["Budesonide formoterol inhaler", "Budesonide/formoterol"],
    }
    for item in items:
        if item.get("status") == "ok":
            continue
        ingredient, en, slug = item["ingredient"], item["en"], item["slug"]
        candidates: list[str] = []
        for q in queries.get(ingredient, []):
            candidates += search(q)
        candidates += search(f"{en} tablets")
        candidates += search(en)
        infos = image_info(list(dict.fromkeys(candidates)))
        best = None
        for title, info in infos.items():
            if info.get("mime", "") not in MEDIA_TYPE:
                continue
            ok, license_name = license_is_free(info)
            if not ok:
                continue
            s = score(title, info)
            if best is None or s > best[0]:
                best = (s, title, info, license_name)
        if best is None:
            print(f"RETRY {ingredient:<10} still missing", flush=True)
            continue
        _, title, info, license_name = best
        author, credit = attribution(info)
        ext = MEDIA_TYPE[info.get("mime", "image/jpeg")]
        filename = f"{slug}{ext}"
        ok, size, err = try_download(download_url(info), OUT_DIR / filename)
        if not ok:
            print(f"RETRY {ingredient:<10} download failed {err}", flush=True)
            continue
        if ext == ".svg" and not is_safe_svg(OUT_DIR / filename):
            (OUT_DIR / filename).unlink(missing_ok=True)
            print(f"RETRY {ingredient:<10} unsafe svg", flush=True)
            continue
        item.clear()
        item.update({
            "ingredient": ingredient, "en": en, "slug": slug, "status": "ok",
            "image": f"/drug-assets/images/{filename}",
            "sourceUrl": info.get("descriptionurl"), "fileUrl": info.get("url"),
            "license": license_name, "author": author, "credit": credit,
            "width": info.get("width"), "height": info.get("height"),
            "sizeBytes": size, "verified": False, "sourceTitle": title,
        })
        print(f"RETRY {ingredient:<10} OK {license_name}", flush=True)
        time.sleep(0.5)

    manifest["updatedAt"] = datetime.now(timezone.utc).isoformat(timespec="seconds")
    manifest["available"] = sum(1 for i in items if i["status"] == "ok")
    manifest["missing"] = sum(1 for i in items if i["status"] != "ok")
    MANIFEST_PATH.write_text(
        json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"RETRY_DONE available={manifest['available']} missing={manifest['missing']}")
    return 0


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--dry-run", action="store_true")
    parser.add_argument("--retry-missing", action="store_true",
                        help="对 manifest 中未命中的药物换用多种检索词重试")
    args = parser.parse_args()

    OUT_DIR.mkdir(parents=True, exist_ok=True)

    if args.retry_missing:
        return retry_missing(args)

    rows = list(csv.DictReader(CSV_PATH.open(encoding="utf-8")))
    items = []
    for idx, row in enumerate(rows, 1):
        ingredient, en, slug = row["ingredient"], row["en"], row["slug"]
        titles = search(f"{en} tablet OR {en} capsule OR {en} pill")
        if not titles:
            titles = search(en)
        infos = image_info(titles)
        best = None
        for title, info in infos.items():
            mime = info.get("mime", "")
            if mime not in MEDIA_TYPE:
                continue
            ok, license_name = license_is_free(info)
            if not ok:
                continue
            s = score(title, info)
            if best is None or s > best[0]:
                best = (s, title, info, license_name)
        if best is None:
            items.append({
                "ingredient": ingredient, "en": en, "slug": slug,
                "status": "missing", "image": None,
                "reason": "未找到符合自由授权条件的图片",
            })
            print(f"[{idx}/{len(rows)}] {ingredient:<10} MISSING")
            time.sleep(0.3)
            continue

        _, title, info, license_name = best
        author, credit = attribution(info)
        ext = MEDIA_TYPE[info.get("mime", "image/jpeg")]
        filename = f"{slug}{ext}"
        if not args.dry_run:
            ok, size, err = try_download(download_url(info), OUT_DIR / filename)
            if not ok:
                items.append({
                    "ingredient": ingredient, "en": en, "slug": slug,
                    "status": "failed", "image": None,
                    "reason": f"图片下载失败：{err}",
                    "sourceUrl": info.get("descriptionurl"), "license": license_name,
                })
                print(f"[{idx}/{len(rows)}] {ingredient:<10} FAILED {err}", flush=True)
                time.sleep(0.5)
                continue
            if ext == ".svg" and not is_safe_svg(OUT_DIR / filename):
                (OUT_DIR / filename).unlink(missing_ok=True)
                items.append({
                    "ingredient": ingredient, "en": en, "slug": slug,
                    "status": "failed", "image": None,
                    "reason": "SVG 含脚本，已拒绝入库",
                    "sourceUrl": info.get("descriptionurl"), "license": license_name,
                })
                print(f"[{idx}/{len(rows)}] {ingredient:<10} FAILED unsafe svg", flush=True)
                time.sleep(0.5)
                continue
        else:
            size = 0
        items.append({
            "ingredient": ingredient, "en": en, "slug": slug,
            "status": "ok", "image": f"/drug-assets/images/{filename}",
            "sourceUrl": info.get("descriptionurl"), "fileUrl": info.get("url"),
            "license": license_name, "author": author, "credit": credit,
            "width": info.get("width"), "height": info.get("height"),
            "sizeBytes": size, "verified": False,
            "sourceTitle": title,
        })
        print(f"[{idx}/{len(rows)}] {ingredient:<10} OK  {license_name:<18} {filename}", flush=True)
        time.sleep(0.5)

    manifest = {
        "schemaVersion": "1.0",
        "updatedAt": datetime.now(timezone.utc).isoformat(timespec="seconds"),
        "source": "Wikimedia Commons",
        "licensePolicy": "仅收录自由授权（CC0/CC BY/CC BY-SA/GFDL/PD），逐条记录授权与作者",
        "verified": False,
        "total": len(items),
        "available": sum(1 for i in items if i["status"] == "ok"),
        "missing": sum(1 for i in items if i["status"] == "missing"),
        "items": items,
    }
    if not args.dry_run:
        MANIFEST_PATH.write_text(
            json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"DONE available={manifest['available']} missing={manifest['missing']}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
