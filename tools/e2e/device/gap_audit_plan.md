# Comprehensive gap audit — one-shot, evidence before fixes

Baseline: `76143a909afd74954d73cc10cc88d5f3669c1ae4` on main.
Track #296, #430, #431 and #432. The audit commit changes only test tooling and workflow.
It is not a release, not a fix, not a merge candidate. Normal required CI remains intact.

## One campaign, five isolated groups

| Group | Cases | Evidence / expected invariant |
|---|---|---|
| Storage and data integrity | Android instrumentation suite; offline-sync; Room 13→14 installed upgrade; v1.1.1→RC signed installed upgrade | DB migration and SQLCipher; encrypted outbox ordering; isolated accounts; queued drafts/messages and reconnect; no loss/duplication; persisted UI restored. APK migration fixtures are explicit blockers if old signed binaries unavailable. |
| Conversation | chat-send-receive; chat-interactions; groups-contacts; labels-lifecycle; archive-preferences | Pair the visible UI with peer REST history, STOMP and final state. Reply, reaction, edit, recall, forward, contacts, role and blocked-member boundaries, labels, archive/unarchive. |
| Advanced | polls-reminders; summary-ask; accessibility-sweep | Vote/update/anonymous permissions, reminder scheduling and one delivered occurrence, keyless/consented summary behavior, en/vi, light/dark, 1x/2x font. Render and network evidence separately. |
| Media, notifications and sessions | media; calls-injected-notification; injected-notifications; auth-login; auth-session-lifecycle | Hash/ranges/403, picker delegate proof, incoming/accept/reject notification intent, seeded identity and invalid/rotated credentials, saved session and account-switch isolation. Incomplete subpaths retain the existing harness status; never treat a REST slice or injected notification as the full device journey. |
| Backend boundary and credentials | recall-window; group-minimum; calls-signaling; otp-forgot-password; account-deletion | Runtime short recall fixture configured to PT1M; 204 within, idempotent 204, 403 non-author, 409 RECALL_WINDOW_EXPIRED after 70s. Group reject fewer than three distinct total participants (including duplicated invitees and creator ID), accept exactly three and verify roster. Actual STOMP invite/accept/SDP/ICE/end/busy/reject/cancel/timeout and history. OTP and deletion only via separate Mailpit and owned disposable-stack fixture; absent in this run, explicitly blocked. |

The first four groups use separate API36 Linux emulators and disposable databases;
the fifth uses its own backend. Shared debug and instrumentation APKs must match their
recorded SHA-256 and audit HEAD. Every product subtree is pinned to the baseline.
The existing 19 stable-journey rows are accounted for: the backend signaling test is
executed directly; OTP/deletion and historical migrations have explicit capability gates.
No previous test is loosened or deleted.

## Detailed remaining acceptance scenarios

* **Media end-to-end:** push unique PDF and PNG bytes, use the real DocumentsUI/photo
  picker to select, observe pending/upload success or actionable failure and retry,
  assert sender and peer view/REST bytes/hash, download offline and reject outsider.
  The existing media row only proves delegation and REST slices; it cannot close this scenario.
* **Voice/video calls:** two real clients, grant/deny/revoke mic and camera, answer,
  reject, cancel, busy, timeout, background and process-death; verify actual bidirectional
  media frames/audio, cleanup and call history; no synthetic push counts as FCM.
* **OTP/account deletion:** provision local-only Mailpit with isolated DB; wrong,
  expired and reused OTP, rate limit, successful reset, old credentials/tokens revoked,
  cancellation vs confirmed deletion, old session/scope gone, other account untouched.
* **Signed APK migration:** validate source and target signing certificates, install
  historical official APK, populate account/DB/draft/outbox, upgrade without uninstall,
  verify row counts/order/hash, encryption and retained identity. Debug-only Room
  instrumentation is a separate assertion and cannot prove historical release migration.
* **Timing/visual:** a continuous emulator display is evidence for review, not visual
  acceptance. Honor at least 3 seconds per visible action when manually reviewing or
  designing dedicated paced visual journeys. This workflow does not slow timing-sensitive
  runtime assertions. Missing or truncated recordings stay NOT_REVIEWED.

## Evidence and diagnosis rule

Every runnable row gets exactly one attempt. Keep all independent lanes moving with
fail-fast off. A failing prerequisite prevents dependent tests from running; mark
NOT_RUN. Use real assertion output, REST status and typed code, STOMP, sanitized
logcat, UI tree/screenshot, before-cleanup evidence, and continuous display video when
available. DB identity must be attested before any diagnostic SQL; never label or
touch an existing external DB. Credentials are synthetic; production/FCM/Google/paid
AI and remote device labs are not used.

* PASS is scoped to a proven assertion and exact SHA; visual acceptance is separate.
* FAIL_PRODUCT is a harness's candidate product assertion failure, not proof of root cause.
* FAIL_TEST / FAIL_HARNESS_OR_ENVIRONMENT / BLOCKED_CAPABILITY / NOT_RUN remain distinct.
* The consolidated report records the evidence path and root cause NOT_ESTABLISHED for
  every non-pass until the actual evidence is inspected. If the first failing checkpoint
  is a fixture, transport or capability failure, do not diagnose app logic from it.
* Before fixes, review each non-pass and list: case, expected vs observed, first failing
  stage, exact evidence, causal chain/code location, confidence (SUPPORTED / REFUTED /
  INCONCLUSIVE), severity and independent fix scope. If no root cause can be demonstrated,
  state the missing evidence rather than guessing. No reruns solely to obtain green.

The audit is scoped to its exact branch push. It has no schedule and will not change
main, release, deploy, close issues or modify product code. Do not merge the audit PR.
