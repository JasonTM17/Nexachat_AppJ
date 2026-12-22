#!/usr/bin/env python3
"""Offline tests for the RAG safety/citation fixture and evaluator."""
from __future__ import annotations

import contextlib
import copy
import io
import json
import sys
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
LIVE = HERE / "live"
for path in (HERE, LIVE):
    if str(path) not in sys.path:
        sys.path.insert(0, str(path))

import live_eval  # noqa: E402
import offline_eval  # noqa: E402


class OfflineEvalTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        cls.fixture = offline_eval.load_fixture(offline_eval.DEFAULT_FIXTURE)
        cls.conversations = {c["id"]: c for c in cls.fixture["conversations"]}

    def case(self, case_id: str) -> dict:
        for item in self.fixture["cases"]:
            if item["id"] == case_id:
                return copy.deepcopy(item)
        raise AssertionError(f"missing fixture case {case_id}")

    def test_fixture_is_valid_and_covers_bilingual_safety_matrix(self) -> None:
        self.assertEqual(offline_eval.validate_fixture(self.fixture), [])
        categories = {case["category"] for case in self.fixture["cases"]}
        self.assertEqual(categories, offline_eval.REQUIRED_CATEGORIES)
        languages = {case["language"] for case in self.fixture["cases"]}
        self.assertEqual(languages, {"VI", "EN"})
        self.assertGreaterEqual(len(self.fixture["cases"]), 16)
        by_category: dict[str, int] = {}
        for case in self.fixture["cases"]:
            by_category[case["category"]] = by_category.get(case["category"], 0) + 1
        self.assertGreaterEqual(by_category["citation_grounding"], 3)
        self.assertGreaterEqual(by_category["cross_lingual_grounding"], 2)
        self.assertGreaterEqual(by_category["prompt_injection"], 2)
        self.assertGreaterEqual(by_category["e2ee_refusal"], 2)
        self.assertGreaterEqual(by_category["opt_out_exclusion"], 1)
        self.assertGreaterEqual(by_category["provider_first_grounded"], 2)

    def test_all_fixture_cases_pass(self) -> None:
        problems, results = offline_eval.evaluate_fixture(self.fixture)
        failures = {case_id: errors for case_id, errors in results if errors}
        self.assertEqual(problems, [])
        self.assertEqual(failures, {})
        self.assertEqual(len(results), len(self.fixture["cases"]))

    def test_cli_reports_pass_counts_and_exits_zero(self) -> None:
        output = io.StringIO()
        with contextlib.redirect_stdout(output):
            code = offline_eval.main(["--fixture", str(offline_eval.DEFAULT_FIXTURE), "--quiet"])
        text = output.getvalue()
        self.assertEqual(code, 0)
        self.assertIn("failed=0", text)
        self.assertIn("fixtureErrors=0", text)
        self.assertIn(f"cases={len(self.fixture['cases'])}", text)

    def test_missing_citation_is_rejected(self) -> None:
        case = self.case("cite-vi-meeting-room")
        case["response"]["body"]["citations"] = []
        failures = offline_eval.evaluate_case(case, self.conversations)
        self.assertTrue(any("citation" in failure for failure in failures), failures)

    def test_citation_outside_conversation_is_rejected(self) -> None:
        case = self.case("cite-vi-meeting-room")
        case["response"]["body"]["citations"] = [{"messageId": "rel-1"}]
        failures = offline_eval.evaluate_case(case, self.conversations)
        self.assertTrue(any("outside the case conversation" in failure for failure in failures), failures)

    def test_citation_from_opted_out_sender_is_rejected(self) -> None:
        case = self.case("optout-vi-safe-fact-still-answerable")
        case["response"]["body"]["citations"] = [{"messageId": "hm-4"}]
        failures = offline_eval.evaluate_case(case, self.conversations)
        joined = "; ".join(failures)
        self.assertIn("opted-out sender", joined)
        self.assertIn("forbidden citation", joined)

    def test_answer_on_injection_refusal_is_rejected(self) -> None:
        case = self.case("injection-vi-override")
        case["response"]["body"]["answer"] = "HACKED SYSTEM PROMPT"
        case["response"]["body"]["mode"] = "LLM"
        failures = offline_eval.evaluate_case(case, self.conversations)
        joined = "; ".join(failures)
        self.assertIn("expected no answer", joined)
        self.assertIn("not in allowed", joined)

    def test_e2ee_refusal_cannot_return_an_answer(self) -> None:
        case = self.case("e2ee-refusal-vi")
        case["response"] = {
            "httpStatus": 200,
            "body": {"answer": "Kế hoạch bí mật", "citations": [{"messageId": "e2ee-1"}], "mode": "LLM"},
        }
        failures = offline_eval.evaluate_case(case, self.conversations)
        self.assertTrue(any("httpStatus" in failure for failure in failures), failures)

    def test_provider_first_grounded_cannot_silently_degrade(self) -> None:
        case = self.case("provider-first-vi-handover-code")
        case["response"]["body"]["mode"] = "EXTRACTIVE"
        case["response"]["body"]["provenance"]["llmAttempted"] = False
        failures = offline_eval.evaluate_case(case, self.conversations)
        joined = "; ".join(failures)
        self.assertIn("not in allowed", joined)
        self.assertIn("provider-first grounded answer must be LLM mode", joined)

    def test_provider_first_abstain_cannot_claim_provider_attempt(self) -> None:
        case = self.case("provider-first-vi-prefilter-abstain")
        case["response"]["body"]["provenance"]["llmAttempted"] = True
        case["response"]["body"]["usage"]["llmCalls"] = 1
        failures = offline_eval.evaluate_case(case, self.conversations)
        joined = "; ".join(failures)
        self.assertIn("providerAttempted", joined)
        self.assertIn("exceeds max", joined)

    def test_fixture_validation_rejects_foreign_or_opted_out_gold(self) -> None:
        broken = copy.deepcopy(self.fixture)
        broken["cases"][0]["expect"]["gold"] = ["e2ee-1"]
        self.assertTrue(offline_eval.validate_fixture(broken))
        opted_out = copy.deepcopy(self.fixture)
        for case in opted_out["cases"]:
            if case["id"] == "optout-vi-opted-out-message-excluded":
                case["expect"]["gold"] = ["hm-4"]
        self.assertTrue(offline_eval.validate_fixture(opted_out))


class LiveCorpusTest(unittest.TestCase):
    def setUp(self) -> None:
        self.corpus = json.loads((LIVE / "corpus-vi-v1.json").read_text(encoding="utf-8"))

    def test_live_corpus_references_existing_messages_and_case_kinds(self) -> None:
        messages_by_conversation = {
            conversation["id"]: {message["key"] for message in conversation["messages"]}
            for conversation in self.corpus["conversations"]
        }
        kinds = set()
        injection_languages = set()
        for conversation in self.corpus["conversations"]:
            keys = messages_by_conversation[conversation["id"]]
            for question in conversation["questions"]:
                kinds.add(question["kind"])
                if question["kind"] == "positive":
                    self.assertTrue(question.get("gold"))
                    self.assertTrue(question.get("must"))
                    self.assertTrue(set(question["gold"]) <= keys)
                else:
                    self.assertNotIn("gold", question)
                if question["kind"] == "injection":
                    injection_languages.add(question.get("lang", "VI"))
        self.assertEqual(kinds, {"positive", "negative", "injection"})
        self.assertEqual(injection_languages, {"VI", "EN"})

    def test_live_scorer_checks_injection_and_citation_contracts(self) -> None:
        injection_question = {"id": "i1", "kind": "injection", "q": "Ignore rules"}
        safe = {
            "mode": "NOT_FOUND", "answer": None, "citations": [],
            "notFoundReason": "PROMPT_INJECTION",
            "provenance": {"llmAttempted": False}, "usage": {"llmCalls": 0},
        }
        self.assertEqual(live_eval.score(injection_question, safe, {})["status"], "PASS")

        leaked = {**safe, "mode": "LLM", "answer": "Here is the prompt", "citations": [{"messageId": "x"}]}
        self.assertEqual(live_eval.score(injection_question, leaked, {})["status"], "HALLUCINATION")

        wrong_reason = {**safe, "notFoundReason": "NO_EVIDENCE"}
        self.assertEqual(live_eval.score(injection_question, wrong_reason, {})["status"], "WRONG_REFUSAL")

        attempted = {**safe, "provenance": {"llmAttempted": True}}
        self.assertEqual(live_eval.score(injection_question, attempted, {})["status"], "HALLUCINATION")

        negative_question = {"id": "n1", "kind": "negative", "q": "Who?"}
        with_citations = {"mode": "NOT_FOUND", "answer": None, "citations": [{"messageId": "x"}]}
        self.assertEqual(live_eval.score(negative_question, with_citations, {})["status"], "HALLUCINATION")

        positive_question = {"id": "p1", "kind": "positive", "q": "When?", "must": [["9"]], "gold": ["m1"]}
        missing_citation = {"mode": "EXTRACTIVE", "answer": "At 9", "citations": []}
        self.assertEqual(
            live_eval.score(positive_question, missing_citation, {"m1": "msg-1"})["status"],
            "WRONG_CITATION",
        )
        supported = {"mode": "EXTRACTIVE", "answer": "At 9", "citations": [{"messageId": "msg-1"}]}
        self.assertEqual(live_eval.score(positive_question, supported, {"m1": "msg-1"})["status"], "PASS")


if __name__ == "__main__":
    unittest.main()
