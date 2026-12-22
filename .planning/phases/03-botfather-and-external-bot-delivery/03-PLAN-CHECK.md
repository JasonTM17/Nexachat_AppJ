---
phase: 03-botfather-and-external-bot-delivery
iteration: 3
status: passed
reviewed_at: 2026-12-22T18:46:16Z
plans_checked: 19
blockers: 0
warnings: 0
scope: planning_only
---

# Phase 03 — Independent plan check

Current verdict: iteration3 **VERIFICATION PASSED**, zero blockers and zero warnings. All six findings are resolved. Earlier reviews below are retained as historical evidence; current review is appended at the end. This approves planning only, not execution or runtime acceptance.

## Iteration 1 — Historical review

## ISSUES FOUND

Reviewed all six plans, CONTEXT, RESEARCH, PATTERNS, approved UI-SPEC/UI-CHECK, API-SPEC, PROJECT, ROADMAP, REQUIREMENTS and config. No project AGENTS.md or local skills directory found. Static `verify.plan-structure` reports six valid plans, eighteen complete tasks and zero structural errors/warnings. No production edits, application/build/test/service/container execution or commits performed.

## Requirement coverage

| Requirement | Plans / tasks | Coverage |
|---|---|---|
| BF-01 | 01 T1–3; 04 T1–2; 05 T1–2; 06 T1,3 | Explicit registration/owner/receipt coverage |
| BF-02 | 01 T2–3; 03 T2–3; 04 T1–2; 05 T2; 06 T1,3 | Explicit token isolation/lifecycle coverage |
| BF-03 | 01 T2; 02 T1,3; 04 T2–3; 05 T2–3; 06 T1–3 | Explicit persistent command/current metadata coverage |
| BF-04 | 02 T2; 06 T1 | Explicit source/update atomicity and races |
| BF-05 | 02 T3; 03 T2–3; 06 T1–2 | Explicit bounded lease/offset/mode coverage |
| BF-06 | 03 T1–3; 04 T1–2; 05 T2; 06 T1–3 | Explicit secure durable webhook/control coverage |
| BF-07 | 02 T2–3; 06 T1–2 | Explicit source capability/restricted normal writer coverage |
| BF-08 | 04 T1–3; 05 T1–3; 06 T1,3 | Explicit native UI/state coverage; secret-editor security gap below |
| BF-09 | All plans' focused gates; 06 T1–3 | Explicit tests/examples/docs/evidence coverage |

All nine IDs occur in plan frontmatter and have concrete covering actions. Coverage is not execution approval: scope and security findings require revision.

## Plan size and dependency graph

| Plan | Tasks | Files | Wave | Dependency |
|---|---:|---:|---:|---|
| 03-01 | 3 | 28 | 1 | None |
| 03-02 | 3 | 28 | 2 | 03-01 |
| 03-03 | 3 | 25 | 3 | 03-02 |
| 03-04 | 3 | 23 | 4 | 03-03 |
| 03-05 | 3 | 34 | 5 | 03-04 |
| 03-06 | 3 | 16 | 6 | 03-05 |

Graph is acyclic with no same-wave ownership conflict. All plans exceed the checker's 15-file scope blocker threshold. Coarse project granularity explains the grouping but does not remove the execution-context risk: 03-01 T3 alone owns seventeen files across auth, identity, relationship writers, message send and real-DB tests; 03-05 T2 owns fourteen files across three management tabs, one-time receipt, secure window, clipboard and helper tests; 03-02 T2 combines new transaction dispatcher, atomic queue, restricted replies and concurrency schedules in eleven files.

## Structured issues

```yaml
issues:
  - id: PC-01
    plan: null
    plans: [03-01, 03-02, 03-03, 03-04, 03-05, 03-06]
    dimension: scope_sanity
    severity: BLOCKER
    description: "Each plan owns 16–34 files; complex auth, transaction/race and UI/secret work is compressed into single execution contexts. This exceeds the documented 15-file scope gate."
    fix_hint: "Split into sequential executable plans with at most14 unique files, preferably5–8; split 01 T3 and05 T2 internally. Preserve the complete feature scope and API-SPEC, and update dependencies, requirements, artifacts, summaries and roadmap counts. Logical six feature groups may remain as roadmap headings."
  - id: PC-02
    plan: null
    dimension: research_resolution
    severity: BLOCKER
    description: "03-RESEARCH.md still has an unqualified Open Questions section with four items lacking RESOLVED markers, including the security-sensitive managed HttpClient5 advisory/compatibility choice and an unbounded hidden-human-writer audit."
    fix_hint: "Resolve planning decisions explicitly before approval: record read-only official advisory/version disposition; separate future compile/runtime validation from open design decisions; enumerate bounded human-writer audit ownership; mark chosen bounded defaults and device acceptance disposition RESOLVED without claiming unrun validation passed. Do not run coding/build/tests during planning."
  - id: PC-03
    plan: 03-05
    task: 2
    dimension: context_compliance
    severity: BLOCKER
    description: "The action specifies FLAG_SECURE and nonrestorable cleanup for the token receipt, but does not explicitly implement the approved UI-SPEC's equivalent webhook secret editor safeguards. The secret editor must disable saved text/parent saving/autofill, own a secure window while visible, and scrub editor/draft/request references on background or failed save. Receipt-only guards do not cover this second secret surface."
    fix_hint: "Add exact secret EditText saveEnabled/freezesText/save-from-parent/autofill/suggestions rules, TokenWindowGuard ownership for the secret-editing window, background/destroy/session/success/failure clearing, and named source/helper/state acceptance tests. Coordinate transient draft handling with04 T2; preserve nonsecret draft on errors."
  - id: PC-04
    plan: 03-01
    related_plans: [03-02, 03-04, 03-05]
    dimension: cross_plan_data_contracts
    severity: WARNING
    description: "API-SPEC caps owner commands and Bot API at64KiB, but allows100 command rows with256-character descriptions and128-character suffixes. Valid multibyte descriptions/suffixes can exceed64KiB while Android pure rules accept every field. The aggregate limit is not reflected in editor validation or a full-size acceptance case."
    fix_hint: "Choose a bounded commands request limit that supports the declared maximum list (e.g.256KiB for command replacement only), or define and enforce an explicit aggregate UTF8 limit in both server and editor. Add maximum multibyte-list protocol/rules criteria. Keep webhook/source payload limits separate."
  - id: PC-05
    plan: 03-06
    task: 2
    dimension: task_completeness
    severity: WARNING
    description: "The polling example advances only contiguously completed IDs, but server TTL/DROPPED records can create legitimate numeric gaps. It does not say whether contiguous means the returned ordered prefix or arithmetic adjacency; the latter would stall after an expired/dropped missing ID."
    fix_hint: "Specify completion of the ascending returned prefix, never acknowledging a returned unprocessed update, while allowing server-omitted terminal-ID gaps. Add dropped/expired-ID gap plus lost-response/restart contract cases."
```

## Other dimensions

- Requirement coverage: PASS for nine IDs with concrete tasks; the security finding is a partial behavior gap, not a missing frontmatter ID.
- Task completeness: PASS structurally (files/action/verify/done/read_first/acceptance); substantive clarifications above remain.
- Dependencies/key links: PASS. Schema is planned in01 before real owner delivery projections; queue/poll/reply precede webhook/client; each critical UI/API/writer/worker link has an implementing action.
- Verification derivation: PASS. Must-haves are observable and supported by artifacts/gates. Real DB and synthetic HTTPS schedules are explicit; no device or full-lifecycle success is fabricated.
- Context/scope reduction: Core features retained; no hosted third-party execution/full Telegram compatibility claim. No invented D-NN decisions. Secret-editor omission requires correction.
- Architectural tier: PASS against research responsibility map; server/DB retain authority, Android handles scoped rendering.
- Nyquist: SKIPPED (`workflow.nyquist_validation=false`).
- AGENTS.md: SKIPPED (none found).
- Patterns: PASS. Actions/read_first reference actual structural analogs, and new polling/transport/receipt patterns defer to research/UI contracts.
- Threat model: All plans include trust boundaries and classified mitigations/tests. Secret-editor mitigation must be added to the UI threat coverage.
- Cross-plan API/locks: API-SPEC explicitly supersedes older research C→bot/V50/clipboard sketches; plans use User parents→bot rows→conversation, V49 all-schema timing, max two proxied send attempts preserving internal REQUIRED callers, complete installed metadata, one-time409 reconciliation, current guards before reply replay, fenced polling/webhook generations and pinned original-host TLS.

## Recommendation

Return to planner for targeted revision of PC-01–03 and clarification of PC-04–05. Recheck the revised plan set before recording Ready to execute. User scope remains planning only; no executor dispatch is authorized in this session.

## Iteration 2 — Historical review (2026-12-22T18:31:56Z)

### ISSUES FOUND

Read all nineteen current plans, revised API-SPEC and relevant revised RESEARCH dispositions. Reused unchanged approved UI/context/requirement contracts from iteration1. Static `verify.plan-structure` independently returns19 valid plans,38 complete tasks and no structural errors/warnings. Graph is01→02→…→19, with wave equal plan number; no missing/circular dependency or same-wave ownership conflict. All nine BF requirements remain assigned and concretely covered. No production edits/build/test/service/container/commit occurred.

| Logical group | Plans | Files per plan | Coverage |
|---|---|---|---|
| Registry/owner/identity | 01–04 | 8,11,10,14 | BF-01/02/03; real V49/owner/token/HUMAN fences |
| Routing/queue/poll/reply | 05–07 | 7,11,10 | BF-03/04/05/07; current source/ACK/normal replies |
| Secure webhook | 08–10 | 8,12,7 | BF-02/05/06; patched transport/crypto/control/worker |
| Android state | 11–13 | 7,9,10 | BF-01/02/03/06/08; protocol/transient secrets/metadata |
| Native owner/conversation UI | 14–17 | 9,11,9,9 | BF-01/02/03/06/08; receipt/editor/nav/chat |
| Integration/examples/docs | 18–19 | 3,12 | BF-01…09; real races/returned-prefix examples/docs |

### Original findings disposition

| Finding | Status | Evidence |
|---|---|---|
| PC-01 scope | RESOLVED | 19 plans, each2 tasks and≤14 unique files; complex auth/UI split, maximum task ownership9 files. Six logical groups preserved. Moderate sizes above preferred5–8 remain bounded by focused tasks and sequential commits. |
| PC-02 research | RESOLVED | Explicit resolved Open Questions; exact bounded HUMAN writer ownership; chosen client5.6.6/core+core-h2 5.4.4 with recorded official release/POM/OSV disposition. Future compile/runtime checks are not claimed passed. |
| PC-03 secret-editor safeguards | RESOLVED in contract/actions | State12 and native15 explicitly define saved-text/parent/autofill/suggestion guards, owned secure window before bind, named background/session/success/failure cleanup preserving nonsecret draft. Integration ownership gap remains PC-06 below. |
| PC-04 command body | RESOLVED | API/owner04/Bot API07/client11–12 command-only512KiB raw UTF8 JSON, all bytes/escaping included, full100 literal/supplementary-escaped cases; general/webhook64KiB separate. |
| PC-05 poll gaps | RESOLVED | API-SPEC/19 T1 defines completed ascending returned prefix, omitted terminal gaps allowed, unprocessed returned row stops ACK; [2,4] and lost-response/restart cases explicit. |

### Current structured issue

```yaml
issues:
  - id: PC-06
    plan: null
    plans: [03-15, 03-16]
    tasks: [2, 2]
    dimension: key_links_planned
    severity: BLOCKER
    description: "Two second tasks create components without owning their integration files.15 T2 owns only WebhookSecretEditorGuard and its test, so cannot wire guard into BotManageFragment/view_bot_owner_delivery.xml lifecycle.16 T2 owns only create-sheet class/layout, so cannot wire MyBotsFragment Create action/nav to it. Conversely, first-task compile gates precede these new classes, so direct first-task references would fail."
    fix_hint: "Add BotManageFragment and view_bot_owner_delivery.xml to15 T2 files; explicitly initialize/bind guard and connect all lifecycle/save/error hooks.15 T1 should use existing TokenWindowGuard/WebhookSecretDraft primitives without referencing the not-yet-created guard. Add MyBotsFragment/nav_main.xml to16 T2 files and explicitly connect Create action to the new sheet.16 T1 should use a disabled/pending local action until T2 wiring, with no future-class reference; completed16 must deliver the full Create flow. Add acceptance criteria for actual wiring and each intermediate compile. These are already plan-owned files, so unique file counts stay unchanged."
```

### Other split checks

- V49 real registry/delivery/queue precedes owner04; no later-table dependency/fabricated counts. Current kind/HUMAN boundaries exist before external registration.
- Restricted source writer06 can use existing normal message types; Bot API mapping07 comes later. HTTP remains outside source transactions; canonical User→bot→conversation order and max2 proxied send attempts preserve internal REQUIRED callers.
- Webhook transport08 is independent of worker10; control09 uses real mode/config/status without a fake delivery worker. Credential/generation/lease/current privacy behavior remains explicit.
- Android DTO/repository11 precedes state12, state13 precedes receipt14, and all EN/VI resources14 precede editor15/list16. Editor15 adds only its already-created management destination; MyBots/Profile16 follows. Two component-wiring edges above are the remaining exception.
- Source/JVM/APK/future real-DB gates remain distinct from pending device acceptance and independent post-execution reviews. Scope remains planning only.

### Recommendation

Apply the PC-06 documentation-only wiring/ownership correction. Recheck only affected15/16 tasks and their compile boundaries; no further broad audit is needed. Keep Ready to execute pending until this correction is verified. Root owns roadmap/state/count updates after approval.

## Iteration 3 — Current review (2026-12-22T18:46:16Z)

### VERIFICATION PASSED

Affected-only independent recheck read revised03-15 and03-16 in full, including ownership, task actions, criteria, dependencies and intermediate compile boundaries. Prior nineteen-plan/thirty-eight-task coverage, graph and unchanged contract validation remains current. Static `verify.plan-structure` independently returns both revised plans valid, two complete tasks each, zero errors and zero warnings. No application tests, builds, services, production edits or commits were performed.

| PC-06 edge | Resolution evidence | Status |
|---|---|---|
| 15 T1 → T2 secret editor | T1 uses existing TokenWindowGuard/WebhookSecretDraft and direct XML flags; explicitly excludes future guard reference. T2 owns fragment, delivery XML and UI action test alongside guard/test; initializes and binds reachable editor, connects save/error/tab/onStop/onDestroyView/session cleanup, preserves nonsecret drafts and extends the actual action seam. Criteria require wiring and compile. | RESOLVED |
| 16 T1 → T2 Create navigation | T1 owns reachable list/manage flow and disabled Create without future class/destination references. T2 owns MyBotsFragment/nav_main alongside create class/layout, adds real dialog/action and button admission, shares current owner VM/event receipt, refreshes confirmed list and prevents replay/retry on close or session change. Criteria require actual navigation and compile. | RESOLVED |

The temporary disabled Create action is an explicit within-plan compile boundary; completed16 delivers the full create flow. Neither correction reduces feature scope. Dependencies remain15→16 at waves15/16, and unique file counts remain11/9. All revised task integration files are included in their whole-plan ownership; no later class is required at either T1 gate.

```yaml
issues: []
resolved_findings: [PC-01, PC-02, PC-03, PC-04, PC-05, PC-06]
```

### Final planning disposition

All19 plans /38 tasks pass pre-execution plan review for BF-01…BF-09. Root may finalize planning metadata and report planning complete. User authorization remains planning only: do not dispatch executors or claim the future automated/runtime/device gates passed. Device/Phase2 UAT and post-execution verification remain pending.
