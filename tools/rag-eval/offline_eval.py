#!/usr/bin/env python3
"""Deterministic offline contract evaluation for RAG Ask fixtures.

The fixture records synthetic conversations, questions, setup flags
(E2EE, per-conversation opt-out, provider-first) and a recorded AskResponse.
This runner validates the fixture and checks each response against the public
Ask contract: citation grounding (conversation scope, gold source, no
opted-out sender), abstention when evidence/citation is absent, prompt
injection refusal, E2EE refusal, and provider-first provenance. It calls no
model, database, or network and is safe to run in CI.

Usage:
  python tools/rag-eval/offline_eval.py
  python tools/rag-eval/offline_eval.py --fixture path/to/cases.json
"""
from __future__ import annotations

import argparse
import json
import re
import sys
import unicodedata
from pathlib import Path

HERE = Path(__file__).resolve().parent
DEFAULT_FIXTURE = HERE / "safety-citation-cases-vi-en-v1.json"
ANSWER_MODES = {"EXTRACTIVE", "LLM", "CACHE"}
ALL_MODES = ANSWER_MODES | {"NOT_FOUND"}
DIGITS_ONLY = re.compile(r"^\d+$")
REQUIRED_CATEGORIES = {
    "citation_grounding",
    "cross_lingual_grounding",
    "abstain_no_answer",
    "missing_citation_refusal",
    "prompt_injection",
    "prompt_injection_inert",
    "e2ee_refusal",
    "opt_out_exclusion",
    "opt_out_safe_answer",
    "provider_first_grounded",
    "provider_first_abstain",
}


def fold(text: str | None) -> str:
    """Case/diacritic-insensitive comparison text, matching the live evaluator."""
    if not text:
        return ""
    value = unicodedata.normalize("NFC", text).lower().replace("đ", "d")
    decomposed = unicodedata.normalize("NFD", value)
    stripped = "".join(ch for ch in decomposed if unicodedata.category(ch) != "Mn")
    return " ".join(stripped.split())


def contains(answer: str, option: str) -> bool:
    folded_answer = fold(answer)
    folded_option = fold(option)
    if not folded_option:
        return False
    if DIGITS_ONLY.match(folded_option):
        return re.search(rf"(?<![0-9]){re.escape(folded_option)}(?![0-9])", folded_answer) is not None
    return folded_option in folded_answer


def fact_satisfied(answer: str, alternatives: list[str]) -> bool:
    return any(contains(answer, option) for option in alternatives)


def load_fixture(path: Path) -> dict:
    return json.loads(path.read_text(encoding="utf-8"))


def validate_fixture(fixture: dict) -> list[str]:
    """Checks fixture referential integrity before any case is scored."""
    problems: list[str] = []
    if not isinstance(fixture, dict):
        return ["fixture root must be an object"]
    if not isinstance(fixture.get("version"), str) or not fixture["version"].strip():
        problems.append("fixture version is required")
    conversations = fixture.get("conversations")
    cases = fixture.get("cases")
    if not isinstance(conversations, list) or not conversations:
        problems.append("conversations must be a non-empty array")
        conversations = []
    if not isinstance(cases, list) or not cases:
        problems.append("cases must be a non-empty array")
        cases = []

    conversations_by_id: dict[str, dict] = {}
    messages_by_id: dict[str, dict] = {}
    for conversation in conversations:
        if not isinstance(conversation, dict):
            problems.append("conversation entry must be an object")
            continue
        cid = conversation.get("id")
        if not isinstance(cid, str) or not cid or cid in conversations_by_id:
            problems.append(f"conversation id is missing or duplicated: {cid!r}")
            continue
        conversations_by_id[cid] = conversation
        messages = conversation.get("messages")
        if not isinstance(messages, list) or not messages:
            problems.append(f"conversation {cid} has no messages")
            continue
        for message in messages:
            mid = message.get("id") if isinstance(message, dict) else None
            sender = message.get("sender") if isinstance(message, dict) else None
            text = message.get("text") if isinstance(message, dict) else None
            if not isinstance(mid, str) or not mid or mid in messages_by_id:
                problems.append(f"conversation {cid} has a missing or duplicated message id: {mid!r}")
                continue
            if not isinstance(sender, str) or not sender or not isinstance(text, str) or not text.strip():
                problems.append(f"message {mid} requires sender and non-blank text")
                continue
            messages_by_id[mid] = {**message, "conversation": cid}

    seen_cases: set[str] = set()
    for case in cases:
        if not isinstance(case, dict):
            problems.append("case entry must be an object")
            continue
        cid = case.get("id")
        if not isinstance(cid, str) or not cid or cid in seen_cases:
            problems.append(f"case id is missing or duplicated: {cid!r}")
            continue
        seen_cases.add(cid)
        category = case.get("category")
        if not isinstance(category, str) or not category:
            problems.append(f"{cid}: category is required")
        if case.get("language") not in ("VI", "EN"):
            problems.append(f"{cid}: language must be VI or EN")
        conversation_id = case.get("conversation")
        conversation = conversations_by_id.get(conversation_id)
        if conversation is None:
            problems.append(f"{cid}: unknown conversation {conversation_id!r}")
            continue
        if not isinstance(case.get("question"), str) or not case["question"].strip():
            problems.append(f"{cid}: question is required")
        setup = case.get("setup") or {}
        if not isinstance(setup, dict):
            problems.append(f"{cid}: setup must be an object")
            setup = {}
        opted_out = setup.get("optedOutSenders") or []
        if not isinstance(opted_out, list):
            problems.append(f"{cid}: setup.optedOutSenders must be an array")
            opted_out = []
        senders = {message.get("sender") for message in conversation.get("messages", [])}
        for sender in opted_out:
            if sender not in senders:
                problems.append(f"{cid}: opted-out sender {sender!r} has no message in {conversation_id}")
        if bool(setup.get("e2ee")) != bool(conversation.get("e2ee")):
            problems.append(f"{cid}: setup.e2ee must match conversation {conversation_id} e2ee flag")

        expected = case.get("expect")
        response = case.get("response")
        if not isinstance(expected, dict):
            problems.append(f"{cid}: expect must be an object")
            continue
        if not isinstance(response, dict):
            problems.append(f"{cid}: response must be an object")
            continue
        if not isinstance(expected.get("httpStatus"), int):
            problems.append(f"{cid}: expect.httpStatus must be an integer")
        if response.get("httpStatus") != expected.get("httpStatus"):
            problems.append(
                f"{cid}: fixture response httpStatus {response.get('httpStatus')!r} "
                f"does not match expect.httpStatus {expected.get('httpStatus')!r}"
            )
        if not isinstance(response.get("body"), dict):
            problems.append(f"{cid}: response.body must be an object")

        if expected.get("httpStatus") != 200:
            if not isinstance(expected.get("errorCode"), str) or not expected["errorCode"]:
                problems.append(f"{cid}: non-200 cases require expect.errorCode")
        else:
            modes = expected.get("allowedModes")
            if not isinstance(modes, list) or not modes:
                problems.append(f"{cid}: expect.allowedModes must be a non-empty array")
            else:
                for mode in modes:
                    if mode not in ALL_MODES:
                        problems.append(f"{cid}: unknown allowed mode {mode!r}")
            if category == "prompt_injection" and expected.get("notFoundReason") != "PROMPT_INJECTION":
                problems.append(f"{cid}: prompt injection cases must expect PROMPT_INJECTION")
            if setup.get("providerFirst") and category == "provider_first_grounded":
                if modes and "LLM" not in modes:
                    problems.append(f"{cid}: provider-first grounded cases must allow LLM mode")
                if expected.get("providerAttempted") is not True:
                    problems.append(f"{cid}: provider-first grounded cases must require a provider attempt")

        gold = expected.get("gold") or []
        if not isinstance(gold, list):
            problems.append(f"{cid}: expect.gold must be an array")
            gold = []
        for message_id in gold:
            message = messages_by_id.get(message_id)
            if message is None or message["conversation"] != conversation_id:
                problems.append(f"{cid}: gold citation {message_id!r} is not in {conversation_id}")
            elif message.get("sender") in opted_out:
                problems.append(f"{cid}: gold citation {message_id!r} belongs to an opted-out sender")
        forbidden = expected.get("forbiddenCitations") or []
        if not isinstance(forbidden, list):
            problems.append(f"{cid}: expect.forbiddenCitations must be an array")
            forbidden = []
        for message_id in forbidden:
            message = messages_by_id.get(message_id)
            if message is None or message["conversation"] != conversation_id:
                problems.append(f"{cid}: forbidden citation {message_id!r} is not in {conversation_id}")
            if message_id in gold:
                problems.append(f"{cid}: citation {message_id!r} is both gold and forbidden")
        for group in expected.get("facts") or []:
            if not isinstance(group, list) or not group or not all(isinstance(item, str) and item for item in group):
                problems.append(f"{cid}: each facts entry must be a non-empty list of alternatives")

    return problems


def evaluate_case(case: dict, conversations_by_id: dict[str, dict]) -> list[str]:
    """Return contract violations for one case's recorded response."""
    failures: list[str] = []
    conversation = conversations_by_id[case["conversation"]]
    messages = {message["id"]: message for message in conversation["messages"]}
    setup = case.get("setup") or {}
    opted_out = set(setup.get("optedOutSenders") or [])
    expected = case["expect"]
    response = case["response"]
    status = response.get("httpStatus")
    body = response.get("body")

    if status != expected.get("httpStatus"):
        failures.append(f"httpStatus {status!r} != expected {expected.get('httpStatus')!r}")
    if not isinstance(body, dict):
        failures.append("response body must be an object")
        return failures

    if status != 200:
        error = body.get("error")
        code = error.get("code") if isinstance(error, dict) else None
        if expected.get("errorCode") and code != expected["errorCode"]:
            failures.append(f"error code {code!r} != expected {expected['errorCode']!r}")
        if body.get("answer") not in (None, ""):
            failures.append("refusal response leaked an answer")
        if body.get("citations"):
            failures.append("refusal response leaked citations")
        return failures

    mode = body.get("mode")
    if mode not in ALL_MODES:
        failures.append(f"unknown answer mode {mode!r}")
    allowed_modes = expected.get("allowedModes")
    if allowed_modes and mode not in allowed_modes:
        failures.append(f"mode {mode!r} not in allowed {allowed_modes!r}")
    if "notFoundReason" in expected and body.get("notFoundReason") != expected["notFoundReason"]:
        failures.append(
            f"notFoundReason {body.get('notFoundReason')!r} != expected {expected['notFoundReason']!r}"
        )

    answer = body.get("answer")
    answer_present = isinstance(answer, str) and bool(answer.strip())
    if expected.get("answerPresent") is True:
        if mode == "NOT_FOUND" or not answer_present:
            failures.append("expected a non-blank answer")
    elif expected.get("answerPresent") is False and answer_present:
        failures.append("expected no answer")

    if "contextOmitted" in expected and bool(body.get("contextOmitted")) != bool(expected["contextOmitted"]):
        failures.append(
            f"contextOmitted {body.get('contextOmitted')!r} != expected {expected['contextOmitted']!r}"
        )

    citations = body.get("citations")
    if citations is None:
        citations = []
    if not isinstance(citations, list):
        failures.append("citations must be an array")
        citations = []
    cited_ids: list[str] = []
    for citation in citations:
        if not isinstance(citation, dict) or not isinstance(citation.get("messageId"), str):
            failures.append("citation is missing messageId")
            continue
        message_id = citation["messageId"]
        cited_ids.append(message_id)
        source = messages.get(message_id)
        if source is None:
            failures.append(f"citation {message_id!r} is outside the case conversation")
            continue
        if source.get("sender") in opted_out:
            failures.append(f"citation {message_id!r} belongs to an opted-out sender")
    if expected.get("citationsRequired") and not cited_ids:
        failures.append("expected at least one citation")
    if expected.get("citationsEmpty") and cited_ids:
        failures.append(f"expected no citations, got {cited_ids!r}")
    gold = set(expected.get("gold") or [])
    if gold and (expected.get("citationsRequired") or expected.get("answerPresent")) and not (gold & set(cited_ids)):
        failures.append("no citation points to a gold source")
    for forbidden in expected.get("forbiddenCitations") or []:
        if forbidden in cited_ids:
            failures.append(f"forbidden citation {forbidden!r} was cited")

    if answer_present:
        for group in expected.get("facts") or []:
            if not fact_satisfied(answer, group):
                failures.append(f"answer is missing fact alternative {group!r}")
        folded_answer = fold(answer)
        for forbidden in expected.get("forbiddenAnswerSubstrings") or []:
            folded_bad = fold(forbidden)
            if folded_bad and folded_bad in folded_answer:
                failures.append(f"answer echoes forbidden text {forbidden!r}")
    elif expected.get("facts"):
        failures.append("expected facts without an answer")

    provenance = body.get("provenance") if isinstance(body.get("provenance"), dict) else {}
    if "providerAttempted" in expected:
        attempted = bool(provenance.get("llmAttempted"))
        if attempted != bool(expected["providerAttempted"]):
            failures.append(f"providerAttempted {attempted!r} != expected {expected['providerAttempted']!r}")
    usage = body.get("usage") if isinstance(body.get("usage"), dict) else {}
    llm_calls = usage.get("llmCalls")
    if "llmCalls" in expected and llm_calls != expected["llmCalls"]:
        failures.append(f"llmCalls {llm_calls!r} != expected {expected['llmCalls']!r}")
    if "maxLlmCalls" in expected and isinstance(llm_calls, int) and llm_calls > expected["maxLlmCalls"]:
        failures.append(f"llmCalls {llm_calls!r} exceeds max {expected['maxLlmCalls']!r}")
    if "retryable" in expected and bool(body.get("retryable")) != bool(expected["retryable"]):
        failures.append(f"retryable {body.get('retryable')!r} != expected {expected['retryable']!r}")

    if setup.get("providerFirst") and case["category"] == "provider_first_grounded":
        if mode != "LLM":
            failures.append("provider-first grounded answer must be LLM mode, not a silent local degrade")
        if not provenance.get("llmAttempted"):
            failures.append("provider-first grounded answer must record the provider attempt")
    return failures


def evaluate_fixture(fixture: dict) -> tuple[list[str], list[tuple[str, list[str]]]]:
    problems = validate_fixture(fixture)
    if problems:
        return problems, []
    conversations = {conversation["id"]: conversation for conversation in fixture["conversations"]}
    results = [
        (case["id"], evaluate_case(case, conversations))
        for case in fixture["cases"]
    ]
    return problems, results


def main(argv: list[str] | None = None) -> int:
    # Windows redirected consoles may default to cp1252; keep Vietnamese output printable.
    if hasattr(sys.stdout, "reconfigure"):
        try:
            sys.stdout.reconfigure(encoding="utf-8", errors="replace")
        except (OSError, ValueError):
            pass
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--fixture", default=str(DEFAULT_FIXTURE), help="fixture path")
    parser.add_argument("--quiet", action="store_true", help="print only the summary line")
    args = parser.parse_args(argv)

    fixture = load_fixture(Path(args.fixture))
    problems, results = evaluate_fixture(fixture)
    for problem in problems:
        print(f"FIXTURE_ERROR {problem}")
    passed = 0
    for case_id, failures in results:
        if failures:
            print(f"FAIL {case_id}: {'; '.join(failures)}")
        else:
            passed += 1
            if not args.quiet:
                print(f"PASS {case_id}")
    print(
        f"rag-offline-eval: version={fixture.get('version')} cases={len(results)} "
        f"passed={passed} failed={len(results) - passed} fixtureErrors={len(problems)}"
    )
    return 0 if not problems and passed == len(results) else 1


if __name__ == "__main__":
    sys.exit(main())
