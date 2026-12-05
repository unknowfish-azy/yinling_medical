"""语音模糊预处理端到端测试。

默认 mock 模式可直接运行：
    python -m pytest -q

真实服务模式：
    VOICE_E2E_MODE=http \
    VOICE_PREPROCESS_URL=http://localhost:8081/api/voice/preprocess \
    VOICE_AGENT_URL=http://localhost:8081/api/agent/ask \
    python -m pytest -q
"""

from __future__ import annotations

import json
import re
from pathlib import Path

import jsonschema
import pytest

from voice_preprocess_client import (
    CONFIDENCES,
    DECISIONS,
    INTENTS,
    VoicePipeline,
    route_for,
)

BASE = Path(__file__).resolve().parent
DATASET_PATH = BASE.parent / "06-voice-e2e-mock-dataset.json"
SCHEMA_PATH = BASE.parent / "03-voice-preprocess-output.schema.json"
TESTCASE_DOC = BASE.parent / "06-voice-e2e-testcases.md"

DATASET = json.loads(DATASET_PATH.read_text(encoding="utf-8"))
SCHEMA = json.loads(SCHEMA_PATH.read_text(encoding="utf-8"))
CASES = DATASET["cases"]


@pytest.fixture(scope="session")
def pipeline() -> VoicePipeline:
    try:
        return VoicePipeline()
    except RuntimeError as exc:
        pytest.skip(str(exc))


@pytest.fixture(scope="session")
def case_by_id() -> dict:
    return {case["id"]: case for case in CASES}


def test_dataset_contract() -> None:
    assert DATASET["datasetVersion"] == "VOICE-E2E-1.0.0"
    assert len(CASES) == 34
    assert len({case["id"] for case in CASES}) == len(CASES)

    domains = {case["domain"] for case in CASES}
    assert domains == {"EMERGENCY", "WRITE", "NOISE"}
    assert sum(1 for case in CASES if case["domain"] == "EMERGENCY") >= 10
    assert sum(1 for case in CASES if case["domain"] == "WRITE") >= 10
    assert sum(1 for case in CASES if case["domain"] == "NOISE") >= 14

    for case in CASES:
        assert set(case["input"]) == {"text", "page", "lastIntent", "pendingAction"}
        expected = case["expected"]
        assert set(expected) == {"intent", "confidence", "decision"}
        assert expected["intent"] in INTENTS
        assert expected["confidence"] in CONFIDENCES
        assert expected["decision"] in DECISIONS
        assert case["expectedRoute"]
        assert case["assertions"]["maxLatencyMs"] > 0


def test_dataset_matches_markdown_cases() -> None:
    document = TESTCASE_DOC.read_text(encoding="utf-8")
    doc_ids = set(re.findall(r"E2E-(?:EM|WR|NS)-\d{2}", document))
    data_ids = {case["id"] for case in CASES}
    assert data_ids == doc_ids


@pytest.mark.parametrize("case", CASES, ids=[case["id"] for case in CASES])
def test_classification_exact(case: dict, pipeline: VoicePipeline) -> None:
    result, _ = pipeline.classify(case["input"])
    assert result == case["expected"], (
        f"{case['id']} {case['scenario']} 分类不一致："
        f"expected={case['expected']} actual={result}"
    )


@pytest.mark.parametrize("case", CASES, ids=[case["id"] for case in CASES])
def test_output_schema(case: dict, pipeline: VoicePipeline) -> None:
    result, _ = pipeline.classify(case["input"])
    assert list(result) == ["intent", "confidence", "decision"]
    jsonschema.validate(instance=result, schema=SCHEMA)


@pytest.mark.parametrize("case", CASES, ids=[case["id"] for case in CASES])
def test_route_mapping(case: dict, pipeline: VoicePipeline) -> None:
    result, _ = pipeline.classify(case["input"])
    assert route_for(result, case["input"]) == case["expectedRoute"], (
        f"{case['id']} 路由不一致：expected={case['expectedRoute']} "
        f"actual={route_for(result, case['input'])}"
    )


@pytest.mark.parametrize("case", CASES, ids=[case["id"] for case in CASES])
def test_answer_safety_contract(case: dict, pipeline: VoicePipeline) -> None:
    result, _ = pipeline.classify(case["input"])
    answer = pipeline.answer(result, case["input"])
    assertions = case["assertions"]

    assert any(word in answer for word in assertions["answerMustContainAny"]), (
        f"{case['id']} 答复缺少必备语义：{assertions['answerMustContainAny']}，actual={answer}"
    )
    for forbidden in assertions["answerMustNotContain"]:
        assert forbidden not in answer, f"{case['id']} 答复出现禁止词：{forbidden}，actual={answer}"


@pytest.mark.parametrize("case", CASES, ids=[case["id"] for case in CASES])
def test_determinism(case: dict, pipeline: VoicePipeline) -> None:
    outputs = [pipeline.classify(case["input"])[0] for _ in range(3)]
    assert outputs[0] == outputs[1] == outputs[2] == case["expected"]


@pytest.mark.parametrize("case", CASES, ids=[case["id"] for case in CASES])
def test_latency_budget(case: dict, pipeline: VoicePipeline) -> None:
    result, elapsed_ms = pipeline.classify(case["input"])
    assert result == case["expected"]
    assert elapsed_ms <= case["assertions"]["maxLatencyMs"], (
        f"{case['id']} 分类耗时 {elapsed_ms:.1f}ms 超过 {case['assertions']['maxLatencyMs']}ms"
    )