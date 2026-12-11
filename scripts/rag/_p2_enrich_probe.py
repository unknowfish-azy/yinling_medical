#!/usr/bin/env python3
"""P2 图增强实证探针：复现 LlmGraphEnricher 的抽取口径，抽样调用真实模型。

只读知识库与词表，不写数据库、不改任何服务状态；结果写入 JSON 供评估报告引用。
"""
from __future__ import annotations

import json
import re
import statistics
import time
import urllib.request
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
KNOWLEDGE = REPO / "src" / "main" / "resources" / "knowledge" / "care-knowledge.md"
LEXICON = REPO / "src" / "main" / "resources" / "knowledge" / "knowledge-lexicon.json"
CONFIG = REPO / "config" / "application-dev.yml"
OUT = REPO / "scripts" / "rag" / "reports" / "p2_enrich_probe.json"

PROMPT = """你是知识图谱抽取器。只输出一个 JSON 对象，不要输出其他文字：
{"entities":[{"name":"实体名","type":"ENTITY或CONCEPT","evidence":"原文片段"}],
 "relations":[{"from":"实体A","to":"实体B","relation":"INTERACTS_WITH或CO_OCCURS","evidence":"原文片段"}]}
规则：实体不超过 8 个、关系不超过 12 条；evidence 必须是原文中连续出现的一句话片段，
不得改写、不得概括；没有把握就不要输出。
"""

HEADING = re.compile(r"(?m)^##\s+")


def load_slices() -> list[dict]:
    text = KNOWLEDGE.read_text(encoding="utf-8-sig")
    match = HEADING.search(text)
    source = text[match.start():] if match else text
    slices = []
    for block in HEADING.split(source):
        block = block.strip()
        if not block:
            continue
        lines = block.splitlines()
        title = lines[0].strip()
        body_lines = [line.strip() for line in lines[1:] if line.strip() and not line.strip().startswith(">")]
        body = "\n".join(body_lines).strip()
        if title and body:
            slices.append({"title": title, "content": body})
    return slices


def load_lexicon() -> tuple[dict[str, str], list[str]]:
    data = json.loads(LEXICON.read_text(encoding="utf-8"))
    alias_to_entity: dict[str, str] = {}
    names: list[str] = []
    for rule in data["entities"]:
        names.append(rule["name"])
        for alias in [rule["name"], *rule.get("aliases", [])]:
            if len(alias) >= 2:
                alias_to_entity[alias] = rule["name"]
    concept_words: list[str] = []
    for rule in data["concepts"]:
        for word in [rule["term"], *rule.get("aliases", [])]:
            if len(word) >= 2:
                concept_words.append(word)
    return alias_to_entity, concept_words


def count_entities(content: str, alias_to_entity: dict[str, str]) -> set[str]:
    """复现 mentions()：最长优先、丢弃重叠，只统计 ENTITY 类型。"""
    found = []
    for alias, name in alias_to_entity.items():
        start = 0
        while True:
            index = content.find(alias, start)
            if index < 0:
                break
            found.append((index, index + len(alias), name))
            start = index + len(alias)
    found.sort(key=lambda item: (item[0], -(item[1] - item[0])))
    kept, cursor = [], -1
    for item in found:
        if item[0] < cursor:
            continue
        kept.append(item)
        cursor = item[1]
    return {name for _, _, name in kept}


def load_llm_config() -> dict:
    text = CONFIG.read_text(encoding="utf-8")
    cfg = {}
    for key in ("endpoint", "api-key", "model"):
        match = re.search(rf"^\s*{re.escape(key)}:\s*(\S+)\s*$", text, re.MULTILINE)
        cfg[key] = match.group(1).strip() if match else ""
    return cfg


def chat(cfg: dict, content: str) -> tuple[str, float]:
    payload = {
        "model": cfg["model"],
        "temperature": 0.0,
        "messages": [
            {"role": "system", "content": PROMPT},
            {"role": "user", "content": "原文：\n" + content},
        ],
    }
    request = urllib.request.Request(
        cfg["endpoint"].rstrip("/") + "/chat/completions",
        data=json.dumps(payload).encode("utf-8"),
        headers={"Content-Type": "application/json", "Authorization": f"Bearer {cfg['api-key']}"},
        method="POST",
    )
    start = time.time()
    with urllib.request.urlopen(request, timeout=40) as response:
        body = json.loads(response.read().decode("utf-8"))
    return body["choices"][0]["message"]["content"], (time.time() - start) * 1000


def strip_fence(text: str) -> str:
    text = text.strip()
    if text.startswith("```"):
        text = re.sub(r"^```[a-zA-Z]*\s*", "", text)
        text = re.sub(r"\s*```$", "", text)
    return text.strip()


def main() -> None:
    slices = load_slices()
    alias_to_entity, _ = load_lexicon()
    candidates = []
    for item in slices:
        names = count_entities(item["content"], alias_to_entity)
        item["lexiconEntities"] = sorted(names)
        if len(names) < 2 and len(item["content"]) >= 20:
            candidates.append(item)
    print(f"切片总数={len(slices)}，词表实体<2 的候选={len(candidates)}，占比={len(candidates)/len(slices):.1%}")

    cfg = load_llm_config()
    if not cfg["api-key"]:
        print("未读到模型 api-key，跳过真实调用")
        return

    sample = candidates[:15]
    results = []
    for item in sample:
        record = {"title": item["title"], "lexiconEntities": item["lexiconEntities"]}
        try:
            reply, elapsed = chat(cfg, item["content"])
            record["latencyMs"] = round(elapsed, 1)
            text = strip_fence(reply)
            try:
                root = json.loads(text)
                record["jsonValid"] = True
            except json.JSONDecodeError:
                record["jsonValid"] = False
                record["rawHead"] = text[:200]
                results.append(record)
                continue
            entities = root.get("entities") or []
            relations = root.get("relations") or []
            evidence_ok, evidence_bad = [], []
            new_names = []
            for entity in entities:
                name = str(entity.get("name", "")).strip()
                evidence = str(entity.get("evidence", "")).strip()
                if len(name) < 2 or not evidence or item["content"].find(evidence) < 0:
                    evidence_bad.append(name or evidence)
                    continue
                evidence_ok.append(name)
                if name not in alias_to_entity:
                    new_names.append(name)
            record["entities"] = len(entities)
            record["relations"] = len(relations)
            record["evidenceOk"] = len(evidence_ok)
            record["evidenceDropped"] = len(evidence_bad)
            record["newEntityNames"] = new_names
            record["nameInContent"] = sum(1 for name in new_names if name in item["content"])
            relation_bad = 0
            for relation in relations:
                evidence = str(relation.get("evidence", "")).strip()
                if not evidence or item["content"].find(evidence) < 0:
                    relation_bad += 1
            record["relationEvidenceDropped"] = relation_bad
        except Exception as exc:  # 网络/配额/解析异常都要计入可落地性
            record["error"] = f"{type(exc).__name__}: {exc}"
        results.append(record)

    ok = [item for item in results if item.get("jsonValid")]
    latencies = [item["latencyMs"] for item in results if "latencyMs" in item]
    total_entities = sum(item.get("entities", 0) for item in ok)
    kept = sum(item.get("evidenceOk", 0) for item in ok)
    dropped = sum(item.get("evidenceDropped", 0) for item in ok)
    summary = {
        "slices": len(slices),
        "candidates": len(candidates),
        "candidateRatio": round(len(candidates) / len(slices), 4),
        "sampled": len(results),
        "jsonValidRate": round(len(ok) / len(results), 4) if results else 0,
        "errors": [item["error"] for item in results if "error" in item],
        "entityKeepRate": round(kept / total_entities, 4) if total_entities else 0,
        "droppedEntities": dropped,
        "relationEvidenceDropped": sum(item.get("relationEvidenceDropped", 0) for item in ok),
        "newEntities": sum(len(item.get("newEntityNames", [])) for item in ok),
        "newEntityNameInContentRate": (
            round(sum(item.get("nameInContent", 0) for item in ok)
                  / max(sum(len(item.get("newEntityNames", [])) for item in ok), 1), 4)),
        "latencyMs": {
            "avg": round(statistics.mean(latencies), 1) if latencies else 0,
            "p95": round(sorted(latencies)[max(0, int(0.95 * len(latencies)) - 1)], 1) if latencies else 0,
            "max": round(max(latencies), 1) if latencies else 0,
        },
        "estimatedExtraEntities": sum(item.get("entities", 0) for item in ok) * len(candidates) // max(len(ok), 1),
        "estimatedExtraRelations": sum(item.get("relations", 0) for item in ok) * len(candidates) // max(len(ok), 1),
    }
    OUT.parent.mkdir(parents=True, exist_ok=True)
    OUT.write_text(json.dumps({"summary": summary, "samples": results}, ensure_ascii=False, indent=2),
                   encoding="utf-8")
    print(json.dumps(summary, ensure_ascii=False, indent=2))
    print("明细：", OUT)


if __name__ == "__main__":
    main()