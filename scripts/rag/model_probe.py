#!/usr/bin/env python3
"""N1 模型替换标准化复测脚本。

目的：在**不改动数据库、不启动应用**的前提下，对多个候选模型跑同一批切片，
统计「JSON 合法率 / 实体保留率 / 关系保留率 / 切片产出率」，用于模型替换前后对比。

口径与生产严格对齐：
- prompt 从 ``LlmGraphEnricher.java`` 的 ``PROMPT`` 原文提取，避免两套口径漂移；
- 线索词从 ``KnowledgeGraphExtractor.java`` 的 ``INTERACTION_CUES`` 提取；
- 实体保留条件：名称长度 ≥2、evidence 是正文真子串、不在停用词表；
- 关系保留条件：两端实体均保留、evidence 是正文真子串、INTERACTS_WITH 需同句线索词。

用法：
    python scripts/rag/model_probe.py --models glm-4-flash,glm-4-air,glm-4-plus
    python scripts/rag/model_probe.py --models glm-4-air --limit 10 --concurrency 4

仅依赖标准库；凭据从本机 ``config/application-dev.yml`` 读取，不写入报告。
"""

from __future__ import annotations

import argparse
import json
import re
import sys
import time
import unicodedata
import urllib.request
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
CONFIG = REPO / "config" / "application-dev.yml"
ENRICHER = REPO / "src/main/java/com/example/ylysh/service/knowledge/graph/LlmGraphEnricher.java"
EXTRACTOR = REPO / "src/main/java/com/example/ylysh/service/knowledge/graph/KnowledgeGraphExtractor.java"
KNOWLEDGE = REPO / "src/main/resources/knowledge/care-knowledge.md"
OUT_DIR = REPO / "scripts/rag/reports"

STOP_WORDS = {
    "医生", "医嘱", "剂量", "不适", "服药", "下次服药", "口服药", "保健品",
    "注意事项", "家属", "患者", "老人", "护理", "治疗", "时间", "情况", "问题",
}

# 输出上限：8 实体 + 12 关系的 JSON 远超 500 token，过小会把 JSON 截断导致解析失败
MAX_TOKENS = 1500


def normalize(text: str) -> str:
    return unicodedata.normalize("NFKC", (text or "").strip()).replace(" ", "")


def load_credentials() -> tuple[str, str]:
    """从本地 dev 配置读取端点与密钥；文件缺失时直接报错，避免静默使用错配置。"""
    if not CONFIG.exists():
        raise SystemExit(f"缺少本地配置：{CONFIG}")
    text = CONFIG.read_text(encoding="utf-8")
    endpoint = re.search(r"endpoint:\s*(\S+)", text)
    api_key = re.search(r"api-key:\s*(\S+)", text)
    if not endpoint or not api_key:
        raise SystemExit("配置中缺少 agent.llm.endpoint 或 api-key")
    return endpoint.group(1).rstrip("/"), api_key.group(1)


def load_prompt() -> str:
    text = ENRICHER.read_text(encoding="utf-8")
    match = re.search(r'PROMPT = """(.*?)"""', text, re.S)
    if not match:
        raise SystemExit("无法从 LlmGraphEnricher 提取 PROMPT")
    lines = [line.strip() for line in match.group(1).splitlines()]
    return "\n".join(line for line in lines if line)


def load_cues() -> list[str]:
    text = EXTRACTOR.read_text(encoding="utf-8")
    match = re.search(r"INTERACTION_CUES = List\.of\((.*?)\);", text, re.S)
    if not match:
        return ["同服", "联用", "合用", "相互作用", "相互影响", "加重", "增加风险"]
    return re.findall(r'"([^"]+)"', match.group(1))


def load_chunks(limit: int) -> list[tuple[str, str]]:
    """按与 Java 切片器一致的标题切分，取正文长度 60~200 的前 N 条固定样本。"""
    text = KNOWLEDGE.read_text(encoding="utf-8-sig")
    start = text.find("##")
    source = text[start:] if start >= 0 else text
    chunks: list[tuple[str, str]] = []
    for block in re.split(r"(?m)^##\s+", source):
        block = block.strip()
        if not block:
            continue
        lines = block.splitlines()
        title = lines[0].strip()
        body = "\n".join(lines[1:]).strip()
        if title and 30 <= len(body) <= 600:
            chunks.append((title, body))
        if len(chunks) >= limit:
            break
    if not chunks:
        raise SystemExit("未解析到可用切片")
    return chunks


def call_model(endpoint: str, api_key: str, model: str, content: str, prompt: str,
               timeout: float) -> dict:
    payload = json.dumps({
        "model": model,
        "temperature": 0,
        "max_tokens": MAX_TOKENS,
        "messages": [
            {"role": "system", "content": prompt},
            {"role": "user", "content": content},
        ],
    }).encode("utf-8")
    request = urllib.request.Request(
        f"{endpoint}/chat/completions", data=payload,
        headers={"Content-Type": "application/json", "Authorization": f"Bearer {api_key}"},
        method="POST")
    started = time.time()
    try:
        with urllib.request.urlopen(request, timeout=timeout) as response:
            body = json.loads(response.read().decode("utf-8"))
        text = body["choices"][0]["message"]["content"]
        return {"ok": True, "text": text, "latency_ms": int((time.time() - started) * 1000)}
    except Exception as exc:  # 网络/配额/鉴权都按单条失败处理，不中断整批复测
        return {"ok": False, "error": str(exc)[:200], "latency_ms": int((time.time() - started) * 1000)}


def parse_json(text: str) -> dict | None:
    raw = text.strip()
    if raw.startswith("```"):
        raw = re.sub(r"^```[a-zA-Z]*\s*", "", raw)
        raw = re.sub(r"\s*```$", "", raw)
    left, right = raw.find("{"), raw.rfind("}")
    if left < 0 or right <= left:
        return None
    try:
        return json.loads(raw[left:right + 1])
    except json.JSONDecodeError:
        return None


def judge(item: dict, content: str, cues: list[str]) -> tuple[int, int, int, int]:
    """返回 (实体返回数, 实体保留数, 关系返回数, 关系保留数)。"""
    entities = item.get("entities") or []
    relations = item.get("relations") or []
    kept: dict[str, str] = {}
    for entity in entities[:8]:
        name = normalize(str(entity.get("name", "")))
        evidence = str(entity.get("evidence", "")).strip()
        if len(name) < 2 or not evidence or evidence not in content or name in STOP_WORDS:
            continue
        kept[name] = name
    kept_relations = 0
    for relation in relations[:12]:
        source = normalize(str(relation.get("from", "")))
        target = normalize(str(relation.get("to", "")))
        evidence = str(relation.get("evidence", "")).strip()
        if source not in kept or target not in kept or source == target:
            continue
        if not evidence or evidence not in content:
            continue
        if str(relation.get("relation", "")).upper() == "INTERACTS_WITH":
            if not any(cue in evidence for cue in cues):
                continue
        kept_relations += 1
    return len(entities[:8]), len(kept), len(relations[:12]), kept_relations


def probe(model: str, chunks: list[tuple[str, str]], endpoint: str, api_key: str,
          prompt: str, cues: list[str], concurrency: int, timeout: float) -> dict:
    def one(pair: tuple[str, str]) -> dict:
        title, content = pair
        call = call_model(endpoint, api_key, model, content, prompt, timeout)
        if not call["ok"]:
            return {"title": title, "json_ok": False, "produced": False, "error": call["error"],
                    "latency_ms": call["latency_ms"], "entities": 0, "entities_kept": 0,
                    "relations": 0, "relations_kept": 0}
        item = parse_json(call["text"])
        if item is None:
            return {"title": title, "json_ok": False, "produced": False, "error": "JSON 解析失败",
                    "latency_ms": call["latency_ms"], "entities": 0, "entities_kept": 0,
                    "relations": 0, "relations_kept": 0}
        total_e, kept_e, total_r, kept_r = judge(item, content, cues)
        return {"title": title, "json_ok": True, "produced": kept_e > 0 or kept_r > 0,
                "error": "", "latency_ms": call["latency_ms"], "entities": total_e,
                "entities_kept": kept_e, "relations": total_r, "relations_kept": kept_r}

    with ThreadPoolExecutor(max_workers=max(1, concurrency)) as pool:
        rows = list(pool.map(one, chunks))

    total = len(rows)
    json_ok = sum(1 for row in rows if row["json_ok"])
    produced = sum(1 for row in rows if row["produced"])
    entities = sum(row["entities"] for row in rows)
    entities_kept = sum(row["entities_kept"] for row in rows)
    relations = sum(row["relations"] for row in rows)
    relations_kept = sum(row["relations_kept"] for row in rows)
    return {
        "model": model,
        "slices": total,
        "json_ok_rate": round(json_ok / total, 4),
        "produced_rate": round(produced / total, 4),
        "entity_keep_rate": round(entities_kept / entities, 4) if entities else 0.0,
        "relation_keep_rate": round(relations_kept / relations, 4) if relations else 0.0,
        "entities_returned": entities,
        "entities_kept": entities_kept,
        "relations_returned": relations,
        "relations_kept": relations_kept,
        "avg_latency_ms": int(sum(row["latency_ms"] for row in rows) / total),
        "errors": sorted({row["error"] for row in rows if row["error"]})[:3],
        "rows": rows,
    }


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--models", default="glm-4-flash,glm-4-air,glm-4-plus")
    parser.add_argument("--limit", type=int, default=20)
    parser.add_argument("--concurrency", type=int, default=4)
    parser.add_argument("--timeout", type=float, default=60)
    parser.add_argument("--max-tokens", type=int, default=1500)
    args = parser.parse_args()

    global MAX_TOKENS
    MAX_TOKENS = args.max_tokens

    endpoint, api_key = load_credentials()
    prompt, cues = load_prompt(), load_cues()
    chunks = load_chunks(args.limit)
    print(f"切片 {len(chunks)} 条，模型 {args.models}，并发 {args.concurrency}")

    results = []
    for model in [item.strip() for item in args.models.split(",") if item.strip()]:
        started = time.time()
        result = probe(model, chunks, endpoint, api_key, prompt, cues,
                       args.concurrency, args.timeout)
        result["wall_ms"] = int((time.time() - started) * 1000)
        results.append(result)
        print(f"[{model}] json={result['json_ok_rate']:.0%} produced={result['produced_rate']:.0%} "
              f"entity_keep={result['entity_keep_rate']:.0%} relation_keep={result['relation_keep_rate']:.0%} "
              f"avg={result['avg_latency_ms']}ms wall={result['wall_ms']}ms")
        if result["errors"]:
            print(f"  错误示例：{result['errors']}")

    OUT_DIR.mkdir(parents=True, exist_ok=True)
    stamp = datetime.now().strftime("%Y%m%d-%H%M%S")
    out = OUT_DIR / f"model_probe_{stamp}.json"
    out.write_text(json.dumps({"endpoint": endpoint, "slices": [c[0] for c in chunks],
                               "results": results}, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"报告：{out}")
    return 0 if results and any(r["produced_rate"] > 0 for r in results) else 1


if __name__ == "__main__":
    sys.exit(main())
