#!/usr/bin/env python3
"""graph_quality_test.py 的单元测试：覆盖正常流程、异常分支与边界场景。"""
from __future__ import annotations

import json
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import graph_quality_test as gqt  # noqa: E402


def complete_path(title: str) -> dict:
    return {
        "complete": True,
        "steps": [
            {"from": "entity:甲", "relation": "CO_OCCURS", "to": "entity:乙",
             "chunkKey": title, "snippet": "原文片段", "offsetStart": 0, "offsetEnd": 4},
            {"from": "entity:乙", "relation": "mentions", "to": gqt.CHUNK_PREFIX + title,
             "chunkKey": title, "snippet": "原文片段", "offsetStart": 0, "offsetEnd": 4},
        ],
    }


def hit_data(title: str) -> dict:
    return {"chunks": [{"title": title, "paths": [complete_path(title)]}]}


class FakeResponse:
    def __init__(self, payload: dict):
        self._body = json.dumps(payload).encode("utf-8")

    def read(self) -> bytes:
        return self._body

    def __enter__(self):
        return self

    def __exit__(self, *args):
        return False


class FakeClient:
    """按问题返回预置检索结果，记录调用次数。"""

    def __init__(self, results: dict[str, dict]):
        self.results = results
        self.calls: list[str] = []

    def search(self, question: str) -> tuple[dict, float]:
        self.calls.append(question)
        return self.results.get(question, {"chunks": []}), 1.0


class CorpusFixture:
    """临时语料与用例文件。"""

    def __init__(self, titles: list[str]):
        self._tmp = tempfile.TemporaryDirectory()
        root = Path(self._tmp.name)
        self.corpus = root / "care-knowledge.md"
        self.corpus.write_text("\n".join(f"## {title}\n正文内容。\n" for title in titles),
                               encoding="utf-8")

    def __enter__(self) -> "CorpusFixture":
        return self

    def __exit__(self, *args):
        self._tmp.cleanup()


class CaseLoadingTest(unittest.TestCase):
    def test_default_cases_are_fixed(self) -> None:
        cases = gqt.default_cases()
        self.assertEqual(13, len(cases))
        self.assertEqual(10, sum(1 for case in cases if not case.negative))
        self.assertEqual(3, sum(1 for case in cases if case.negative))
        self.assertEqual("c1", cases[0].id)
        self.assertEqual("n3", cases[-1].id)

    def test_load_cases_json(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            file = Path(tmp) / "cases.json"
            file.write_text(json.dumps([{"id": "x", "question": "问", "expectedTitle": "答"}]),
                             encoding="utf-8")
            cases = gqt.load_cases(str(file))
        self.assertEqual(1, len(cases))
        self.assertEqual("答", cases[0].expected_title)

    def test_load_cases_jsonl(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            file = Path(tmp) / "cases.jsonl"
            file.write_text('{"id":"x","question":"问","expectedTitle":"答"}\n\n', encoding="utf-8")
            cases = gqt.load_cases(str(file))
        self.assertEqual(1, len(cases))
        self.assertEqual("x", cases[0].id)

    def test_load_cases_missing_file_raises(self) -> None:
        with self.assertRaises(OSError):
            gqt.load_cases(str(Path(tempfile.gettempdir()) / "not-exist-cases.json"))


class CorpusTest(unittest.TestCase):
    def test_load_corpus_titles(self) -> None:
        with CorpusFixture(["甲", "乙", "丙"]) as fixture:
            titles = gqt.load_corpus_titles(fixture.corpus)
        self.assertEqual(["甲", "乙", "丙"], titles)

    def test_load_corpus_with_bom(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            file = Path(tmp) / "c.md"
            file.write_bytes(b"\xef\xbb\xbf## \xe7\x94\xb2\n\xe6\xad\xa3\xe6\x96\x87\n")
            titles = gqt.load_corpus_titles(file)
        self.assertEqual(["甲"], titles)

    def test_load_corpus_empty(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            file = Path(tmp) / "c.md"
            file.write_text("", encoding="utf-8")
            self.assertEqual([], gqt.load_corpus_titles(file))

    def test_load_corpus_missing_file_raises(self) -> None:
        with self.assertRaises(OSError):
            gqt.load_corpus_titles(Path(tempfile.gettempdir()) / "not-exist-corpus.md")

    def test_validate_cases(self) -> None:
        cases = [gqt.Case("a", "问", "甲"), gqt.Case("b", "问", "不存在"), gqt.Case("n", "负", "")]
        self.assertEqual(["不存在"], gqt.validate_cases(cases, ["甲", "乙"]))
        self.assertEqual([], gqt.validate_cases(cases[:1], ["甲"]))


class MetricTest(unittest.TestCase):
    def test_percentile(self) -> None:
        self.assertEqual(0.0, gqt.percentile([], 95))
        self.assertEqual(5.0, gqt.percentile([5.0], 95))
        self.assertEqual(95.0, gqt.percentile(list(range(1, 101)), 95))

    def test_is_traceable_valid(self) -> None:
        self.assertTrue(gqt.is_traceable([{"paths": [complete_path("甲")]}]))

    def test_is_traceable_empty(self) -> None:
        self.assertFalse(gqt.is_traceable([]))

    def test_is_traceable_missing_paths(self) -> None:
        self.assertFalse(gqt.is_traceable([{"title": "甲", "paths": []}]))

    def test_is_traceable_incomplete_path(self) -> None:
        path = complete_path("甲")
        path["complete"] = False
        self.assertFalse(gqt.is_traceable([{"paths": [path]}]))

    def test_is_traceable_missing_chunk_key(self) -> None:
        path = complete_path("甲")
        path["steps"][0]["chunkKey"] = " "
        self.assertFalse(gqt.is_traceable([{"paths": [path]}]))

    def test_is_traceable_missing_snippet(self) -> None:
        path = complete_path("甲")
        path["steps"][0]["snippet"] = ""
        self.assertFalse(gqt.is_traceable([{"paths": [path]}]))

    def test_is_traceable_last_step_not_chunk(self) -> None:
        path = complete_path("甲")
        path["steps"][-1]["to"] = "entity:乙"
        self.assertFalse(gqt.is_traceable([{"paths": [path]}]))

    def test_is_traceable_path_without_steps(self) -> None:
        path = complete_path("甲")
        path["steps"] = []
        self.assertFalse(gqt.is_traceable([{"paths": [path]}]))

    def test_run_case_positive_hit(self) -> None:
        client = FakeClient({"问": hit_data("甲")})
        result = gqt.run_case(client, gqt.Case("a", "问", "甲"), 3)
        self.assertTrue(result.hit)
        self.assertFalse(result.invalid)
        self.assertTrue(result.answered)
        self.assertTrue(result.traceable)
        self.assertEqual(["甲"], result.chunk_titles)

    def test_run_case_positive_miss_outside_top_n(self) -> None:
        data = {"chunks": [{"title": "其他", "paths": [complete_path("其他")]}]}
        client = FakeClient({"问": data})
        result = gqt.run_case(client, gqt.Case("a", "问", "甲"), 3)
        self.assertFalse(result.hit)
        self.assertFalse(result.invalid)

    def test_run_case_negative_clean(self) -> None:
        client = FakeClient({"问": {"chunks": []}})
        result = gqt.run_case(client, gqt.Case("n", "问", ""), 3)
        self.assertFalse(result.invalid)
        self.assertFalse(result.answered)
        self.assertFalse(result.traceable)

    def test_run_case_negative_invalid(self) -> None:
        client = FakeClient({"问": hit_data("甲")})
        result = gqt.run_case(client, gqt.Case("n", "问", ""), 3)
        self.assertTrue(result.invalid)
        self.assertTrue(result.answered)

    def test_run_case_error(self) -> None:
        class Boom:
            def search(self, question: str):
                raise RuntimeError("网络异常")

        result = gqt.run_case(Boom(), gqt.Case("a", "问", "甲"), 3)
        self.assertTrue(result.invalid)
        self.assertIn("网络异常", result.error)
        self.assertFalse(result.answered)

    def test_compute_metrics(self) -> None:
        results = [
            gqt.CaseResult("a", "问", "甲", False, hit=True, answered=True, traceable=True,
                           latency_ms=10.0, chunk_titles=["甲"], paths=[complete_path("甲")]),
            gqt.CaseResult("b", "问", "乙", False, hit=False, invalid=True, latency_ms=20.0),
            gqt.CaseResult("n", "问", "", True, invalid=False, latency_ms=30.0),
        ]
        metrics = gqt.compute_metrics(results)
        self.assertEqual(0.5, metrics["hitAt3"])
        self.assertEqual(1, metrics["invalid"])
        self.assertEqual(round(1 / 3, 4), metrics["invalidRetrievalRate"])
        self.assertEqual(1.0, metrics["traceableRate"])
        self.assertEqual(1.0, metrics["pathCompleteness"])
        self.assertEqual(1, metrics["pathsTotal"])
        self.assertEqual(1, metrics["pathsEndAtChunk"])
        self.assertEqual(30.0, metrics["latencyMs"]["p95"])

    def test_compute_metrics_empty(self) -> None:
        metrics = gqt.compute_metrics([])
        self.assertEqual(0.0, metrics["hitAt3"])
        self.assertEqual(0.0, metrics["invalidRetrievalRate"])
        self.assertEqual(0.0, metrics["traceableRate"])
        self.assertEqual(0.0, metrics["latencyMs"]["p95"])

    def test_compute_path_metrics_incomplete(self) -> None:
        bad = complete_path("甲")
        bad["complete"] = False
        results = [gqt.CaseResult("a", "问", "甲", False, paths=[complete_path("甲"), bad])]
        completeness, total, complete, end_at_chunk = gqt.compute_path_metrics(results)
        self.assertEqual(0.5, completeness)
        self.assertEqual(2, total)
        self.assertEqual(1, complete)
        self.assertEqual(2, end_at_chunk)

    def test_evaluate_pass(self) -> None:
        metrics = {"hitAt3": 0.8, "pathCompleteness": 1.0, "invalidRetrievalRate": 0.2,
                   "traceableRate": 1.0, "latencyMs": {"p95": 50.0}}
        passed, failures = gqt.evaluate(metrics, gqt.Thresholds())
        self.assertTrue(passed)
        self.assertEqual([], failures)

    def test_evaluate_fail(self) -> None:
        metrics = {"hitAt3": 0.5, "pathCompleteness": 0.5, "invalidRetrievalRate": 0.5,
                   "traceableRate": 0.5, "latencyMs": {"p95": 500.0}}
        passed, failures = gqt.evaluate(metrics, gqt.Thresholds())
        self.assertFalse(passed)
        self.assertEqual(5, len(failures))

    def test_compare_reports(self) -> None:
        current = {"hitAt3": 0.9, "pathCompleteness": 1.0, "invalidRetrievalRate": 0.0,
                   "traceableRate": 1.0, "latencyMs": {"p95": 40.0}}
        baseline = {"metrics": {"hitAt3": 0.7, "pathCompleteness": 0.9, "invalidRetrievalRate": 0.1,
                                "traceableRate": 0.9, "latencyMs": {"p95": 60.0}}}
        comparison = gqt.compare_reports(current, baseline)
        self.assertEqual(0.2, comparison["hitAt3"]["delta"])
        self.assertTrue(comparison["hitAt3"]["better"])
        self.assertEqual(-20.0, comparison["p95Ms"]["delta"])
        self.assertTrue(comparison["p95Ms"]["better"])
        self.assertTrue(comparison["invalidRetrievalRate"]["better"])

    def test_compare_reports_missing_baseline(self) -> None:
        current = {"hitAt3": 0.9, "latencyMs": {"p95": 40.0}}
        comparison = gqt.compare_reports(current, {})
        self.assertIsNone(comparison["hitAt3"]["delta"])
        self.assertIsNone(comparison["hitAt3"]["better"])

    def test_build_report(self) -> None:
        cases = gqt.default_cases()
        results = [gqt.CaseResult("c1", "问", "甲", False)]
        report = gqt.build_report("rule", results, cases, ["甲"], gqt.Thresholds(),
                                  "http://x", [], None)
        self.assertEqual("rule", report["mode"])
        self.assertTrue(report["passed"])
        self.assertEqual(13, report["cases"]["total"])
        self.assertEqual(10, report["corpus"]["goldTitles"])
        self.assertIsNone(report["comparison"])


class HttpClientTest(unittest.TestCase):
    def test_search_success(self) -> None:
        captured = {}

        def opener(request, timeout=None):
            captured["url"] = request.full_url
            captured["auth"] = request.get_header("Authorization")
            captured["timeout"] = timeout
            return FakeResponse({"code": 0, "data": {"chunks": []}})

        client = gqt.HttpGraphClient("http://127.0.0.1:8080/", "tok", timeout=2.5,
                                     hops=3, limit=5, opener=opener)
        data, latency = client.search("抗凝药出血时怎么办")
        self.assertEqual({"chunks": []}, data)
        self.assertIn("q=%E6%8A%97%E5%87%9D", captured["url"])
        self.assertIn("hops=3", captured["url"])
        self.assertIn("limit=5", captured["url"])
        self.assertEqual("Bearer tok", captured["auth"])
        self.assertEqual(2.5, captured["timeout"])
        self.assertGreaterEqual(latency, 0.0)

    def test_search_failure_code(self) -> None:
        def opener(request, timeout=None):
            return FakeResponse({"code": 1, "message": "未登录"})

        client = gqt.HttpGraphClient("http://x", opener=opener)
        with self.assertRaises(RuntimeError):
            client.search("问")

    def test_search_bad_json(self) -> None:
        class RawResponse:
            def read(self):
                return b"not-json"

            def __enter__(self):
                return self

            def __exit__(self, *args):
                return False

        client = gqt.HttpGraphClient("http://x", opener=lambda request, timeout=None: RawResponse())
        with self.assertRaises(json.JSONDecodeError):
            client.search("问")


class MainTest(unittest.TestCase):
    def _corpus_titles(self) -> list[str]:
        return [case.expected_title for case in gqt.default_cases() if not case.negative]

    def _pass_client(self) -> FakeClient:
        results = {}
        for case in gqt.default_cases():
            results[case.question] = hit_data(case.expected_title) if not case.negative else {"chunks": []}
        return FakeClient(results)

    def test_main_pass(self) -> None:
        with CorpusFixture(self._corpus_titles()) as fixture, tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp) / "report.json"
            with mock.patch.object(gqt, "HttpGraphClient", lambda *a, **k: self._pass_client()):
                code = gqt.main(["--corpus", str(fixture.corpus), "--out", str(out), "--mode", "rule"])
            self.assertEqual(0, code)
            report = json.loads(out.read_text(encoding="utf-8"))
            self.assertTrue(report["passed"])
            self.assertEqual(10, report["corpus"]["slices"])

    def test_main_threshold_fail(self) -> None:
        with CorpusFixture(self._corpus_titles()) as fixture, tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp) / "report.json"
            empty = FakeClient({})
            with mock.patch.object(gqt, "HttpGraphClient", lambda *a, **k: empty):
                code = gqt.main(["--corpus", str(fixture.corpus), "--out", str(out)])
            self.assertEqual(1, code)
            report = json.loads(out.read_text(encoding="utf-8"))
            self.assertFalse(report["passed"])
            self.assertTrue(report["failures"])

    def test_main_missing_corpus(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            code = gqt.main(["--corpus", str(Path(tmp) / "missing.md"), "--out", str(Path(tmp) / "r.json")])
        self.assertEqual(2, code)

    def test_main_empty_corpus(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            corpus = Path(tmp) / "c.md"
            corpus.write_text("", encoding="utf-8")
            code = gqt.main(["--corpus", str(corpus), "--out", str(Path(tmp) / "r.json")])
        self.assertEqual(2, code)

    def test_main_bad_cases_file(self) -> None:
        with CorpusFixture(self._corpus_titles()) as fixture, tempfile.TemporaryDirectory() as tmp:
            cases = Path(tmp) / "cases.json"
            cases.write_text("{bad json", encoding="utf-8")
            code = gqt.main(["--corpus", str(fixture.corpus), "--cases", str(cases),
                             "--out", str(Path(tmp) / "r.json")])
        self.assertEqual(2, code)

    def test_main_missing_gold_title(self) -> None:
        with CorpusFixture(["只有甲"]) as fixture, tempfile.TemporaryDirectory() as tmp:
            code = gqt.main(["--corpus", str(fixture.corpus), "--out", str(Path(tmp) / "r.json")])
        self.assertEqual(1, code)

    def test_main_compare_bad_file(self) -> None:
        with CorpusFixture(self._corpus_titles()) as fixture, tempfile.TemporaryDirectory() as tmp:
            with mock.patch.object(gqt, "HttpGraphClient", lambda *a, **k: self._pass_client()):
                code = gqt.main(["--corpus", str(fixture.corpus),
                                 "--out", str(Path(tmp) / "r.json"),
                                 "--compare", str(Path(tmp) / "missing.json")])
        self.assertEqual(2, code)

    def test_main_compare_success(self) -> None:
        with CorpusFixture(self._corpus_titles()) as fixture, tempfile.TemporaryDirectory() as tmp:
            baseline = Path(tmp) / "base.json"
            baseline.write_text(json.dumps({"metrics": {"hitAt3": 0.5, "pathCompleteness": 1.0,
                                                         "invalidRetrievalRate": 0.0, "traceableRate": 1.0,
                                                         "latencyMs": {"p95": 99.0}}}), encoding="utf-8")
            out = Path(tmp) / "report.json"
            with mock.patch.object(gqt, "HttpGraphClient", lambda *a, **k: self._pass_client()):
                code = gqt.main(["--corpus", str(fixture.corpus), "--out", str(out),
                                 "--compare", str(baseline)])
            self.assertEqual(0, code)
            report = json.loads(out.read_text(encoding="utf-8"))
            self.assertEqual(0.5, report["comparison"]["hitAt3"]["delta"])


if __name__ == "__main__":
    unittest.main()
