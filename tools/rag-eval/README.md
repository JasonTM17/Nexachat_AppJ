# RAG evaluation

`run-benchmark.sh` runs `RagBenchmarkEvaluationTest`.
The benchmark uses 32 synthetic Vietnamese and English conversations and covers
192 lookup questions, 192 augmented lookup questions, 192 questions without
evidence, and 96 distractor questions from similar conversations. It prints
recall@3/@5, MRR, citation validity,
the share of requests answered with zero LLM calls, and the input-character
reduction against the whole-window baseline.

The benchmark needs no database and no external key; it uses the offline
lexical embedding provider.

## Representative Vietnamese and English slices

The v1 manifests freeze synthetic conversations, question IDs and expected
message IDs. The development and holdout fixtures cover edited messages, sender
nicknames, unaccented Vietnamese, long histories, ambiguous questions, missing
evidence and similar conversations. A deterministic seed controls generated
history. Only the holdout command opens both manifests to check they are disjoint.

```shell
mvn -o -B -f server/pom.xml test -Dtest=RagRepresentativeSliceEvaluationTest
mvn -o -B -f server/pom.xml test -Dtest=RagHoldoutSliceEvaluationTest
```

Surefire's default discovery includes the development slice and excludes holdout.
Holdout reports quality metrics and checks the corpus separation and source scope.
Capture the base revision, manifest SHA-256 values, seed, profile and log for
each comparison. Version a new fixture when the frozen questions or gold sources
need to change. [Development manifest](../../server/src/test/resources/rag/eval/dev/v1/manifest.json) · [Holdout manifest](../../server/src/test/resources/rag/eval/holdout/v1/manifest.json)

- Recall@3, Recall@5 and MRR use the first gold message in the ranked retrieval results for answerable questions. The historical `answerEligibleHitsAt5` metric uses the MMR order from a diagnostic retrieval that requires evidence. `admittedGold` measures gold-source membership in the actual Ask lookup's candidate list. `groundedGold` requires the score, coverage and a usable extracted span. `goldInPrompt` measures which cases put the gold source in the actual retrieval's bounded provider context.
- An answer counts as supported when it contains the expected fact and cites a gold source. Citation validity checks the conversation, message visibility and sequence of each returned citation.
- A negative case must return `NOT_FOUND`, an empty citation list and no answer or simulated provider call. The opt-out case also expects the context omission indicator.
- The zero-LLM rate counts requests that never reached the simulated answer provider. The fixture returns a controlled error for either the general or the named-speaker route. The evaluation uses an in-memory index and lexical embeddings, so these runs measure local behavior on synthetic fixtures.

## Offline safety, citation and provider-first cases

`offline_eval.py` validates and scores `safety-citation-cases-vi-en-v1.json`: 17
deterministic bilingual cases covering citation grounding, cross-lingual
answers, abstention when the context lacks a citation, prompt-injection refusal,
inert poison messages, E2EE refusal, per-conversation opt-out exclusion, and
provider-first grounding/abstention. It checks the recorded Ask response
(`mode`, `notFoundReason`, citations, `contextOmitted`, provenance and usage),
rejects citations outside the conversation or from an opted-out sender, requires
a gold-source citation for supported answers, and rejects forbidden answer or
citation leaks. It needs no model, database, or key.

```shell
python tools/rag-eval/offline_eval.py
python -m unittest discover -s tools/rag-eval -p "test_offline_eval.py" -v
```

The unit tests cover fixture integrity, scorer negative mutations (missing,
foreign, or opted-out citations; an answer on an injection refusal; an E2EE answer
leak; provider-first degradation), and the live corpus/scorer contract.
`live/corpus-vi-v1.json` also includes Vietnamese and English injection questions
and a missing-approval negative question; `live_eval.py` scores injection refusals
with `PROMPT_INJECTION` and expects zero citations from negative cases. Live
execution remains manual.

## Current baseline

The benchmark and development slice passed on 2026-12-03 at base
`26405797037d`. To reproduce those two suites:

```shell
mvn -o -B -f server/pom.xml '-Dtest=RagBenchmarkEvaluationTest,RagRepresentativeSliceEvaluationTest' test
```

| Slice | Observed result |
| --- | --- |
| 192 lookup questions | Recall@3, Recall@5, MRR and citation validity all 1.00. The measured routes avoided the LLM 85.0% of the time. Mean input was 1,582.9 characters versus 7,594.0 for the whole window, a 79.2% reduction. |
| 192 augmented lookups | Recall@3, Recall@5 and MRR all 1.00. All 192 questions were answered with a gold citation. |
| Missing evidence and distractors | All 192 questions without evidence and all 96 distractor questions returned `NOT_FOUND` with zero LLM calls and zero citations. |
| Representative development slice v1, seed `26112601` | All 11 answerable questions had a supported answer. All 6 negative questions abstained. No source-scope violations or simulated provider calls were observed. |
