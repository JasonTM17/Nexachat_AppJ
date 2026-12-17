# Admin console

The server and `admin-web` support legacy alert triage (V36) and private safety signals (V69).

## What it does

A separate staff console for system and account management:

- **Accounts** — list/search/filter users, detail counters, suspend/unsuspend (suspension revokes access and refresh tokens and locks REST + WebSocket use), revoke sessions, role changes, staff warnings delivered as in-app notices.
- **Alerts** — high-risk signals for administrators, plus a separate staff queue for historical alerts with assignment, resolution, bulk dismissal and notes.
- **Rules** — built-in and custom detection rules (KEYWORD, REGEX, payment-CARD detector), enable/severity editing, live pattern test.
- **Audit** — append-only `admin_audit_log` browsable by actor, action, target, time.
- **System** — KPIs (signups, DAU/WAU, messages, calls, DB/uploads size, 5xx rate), 7, 30 or 90 day series, service health, scan-queue depth.

Two staff roles: `ADMIN` (all mutations) and `MODERATOR` (reads, triage, and suspend, revoke sessions or warn on plain accounts). Operator-seeded accounts holding a configured `nexachat.security.admin-phones` number are promoted to `ADMIN` at startup (`AdminRoleBootstrap`); unverified self-registration and phone linking refuse configured operator numbers, and configured verified emails promote at session issue. Promotion is never auto-revoked by config removal.

## Architecture

```mermaid
flowchart LR
    subgraph admin-web
      UI[admin-web SPA]
    end
    subgraph server
      AC[Admin controllers<br/>/api/v1/admin/**]
      GUARD[AdminGuard]
      AUD[(admin_audit_log<br/>append-only)]
      LSN[AlertScanListener]
      Q[AlertScanQueue<br/>bounded]
      SVC[AlertScanService]
      SCN[SensitiveMessageScanner]
      AR[(alert_rules)]
      AL[(message_alerts)]
      RAG[SafetyRagService]
      SS[(safety_signals)]
      OOR[ConversationAiOptOuts]
    end
    MP[MessageService<br/>commit] -- MessageCreatedEvent --> LSN
    LSN -->|eligible plaintext| Q --> SVC --> SCN
    SCN --> AR
    SVC --> RAG
    SVC -->|high risk| SS
    SVC -.legacy mode.-> AL
    UI -->|Bearer JWT| AC --> GUARD
    AC --> AUD
    SVC --> OOR
    AC -->|ADMIN only| SS
    AC -->|legacy triage| AL
    AC -.re-check opt-out.-> OOR
```

## Private safety signals

Web and Android check drafts and displayed text locally. The clients combine matching Vietnamese or English guidance from [the shared corpus](../../tools/safety/guidance.json). To update it, run `python tools/safety/sync_guidance.py` from the repository root and verify with `--check`.

After a send or edit commits, the server checks eligible text on a bounded, best-effort queue. A full queue drops work. Dry runs write no signal. `SafetyRagService` ranks matching examples with local lexical embeddings. The advice comes from approved text, with no external model call. Generic built-in scam, credential or identity keywords alone do not qualify. Combined evidence, a validated card pattern or a qualifying high or critical rule can trigger a signal. Warnings can miss risks or flag legitimate messages.

The visible Alerts page polls every 60 seconds. Only `ADMIN` sees the latest 50 eligible signals from the past seven days. Each exposes a category and a random reference. The reference cannot open a detail view or reveal a message. This list is independent of legacy filters and pagination.

## Trust boundaries

- **Authorization** — every `/api/v1/admin/**` route calls `AdminGuard.requireStaff()` (ADMIN or MODERATOR); destructive/staff-target mutations additionally require ADMIN inside the service. Ordinary users get the standard 403 envelope.
- **Suspension** — enforced at JWT filter (access tokens), refresh, STOMP connect/per-action, and `MessageService.send`; suspension revokes refresh tokens plus `users.tokens_valid_after` and evicts the validity cache via `AccessTokensRevokedEvent`.
- **Self/peer guards** — staff cannot suspend or demote themselves, cannot act on the last live ADMIN, and moderators cannot touch staff accounts.
- **E2EE** — the server skips messages carrying an `encryption` payload. The signal repository also excludes E2EE conversations.
- **AI opt-out** — the server checks sender opt-out before scanning, writing and listing. Opt-out removes the sender’s signals in that conversation. Reads exclude outdated edits, recalled, suppressed and expired messages.
- **Alert reveal** — `nexachat.admin.alerts.reference-only` defaults to true. The alert API refuses content reveal even for historical alerts. Existing redacted snippets may remain in the legacy queue. Disabling this setting restores the legacy scan and audited reveal workflow and changes the privacy contract.
- **Audit** — successful mutations record inside the same transaction, so a failed audit write rolls the action back with it; denied attempts record via `REQUIRES_NEW`; DB triggers make the table append-only. Bulk dismiss stores the comma-joined alert id list in `target_id`.

## Frontend

`admin-web/` — Vite + React + TypeScript, hand-written CSS (Tonal Plum tokens, seed `#733F68`), light/dark themes, EN/VI strings, session tokens in `sessionStorage` with single-flight refresh on 401. React's default escaping renders all user-controlled content (snippets, names, patterns) as text. The committed production bundle lives in `site/admin/`. Rebuild it from `admin-web/` with `npm ci` and `bash scripts/build-site-bundle.sh`.

## Schema

V69 adds `safety_signals`. An internal message key and edit timestamp allow deduplication and stale revision checks. Retries cannot extend visibility. The table stores no message text. An hourly cleanup removes signals aged seven days or more.

V36 introduced `users.role`, `users.suspended_at`, `users.suspended_reason`, `users.suspended_by` + `admin_audit_log` (immutable triggers), `alert_rules` (a seeded set of built-in rules), `message_alerts`, `alert_notes`, `user_notices`. Retention purge `AlertRetentionPurge` is opt-in (`nexachat.admin.alerts.retention.enabled`) and supports dry-run.

## Account message monitoring

In Users, select an account, choose the reason for the investigation and start monitoring.
Only an active ADMIN can inspect sent-message metadata. The latest 25 rows refresh every
10 seconds while visible. Older pages use a stable sequence cursor and pause polling.
The timeline excludes system events. It never includes message bodies, file URLs or keys.

A separate single-message request checks the live administrator role and the selected sender.
The administrator enters a specific reason each time. Do not put message content or personal
details in the reason because staff can read the audit log. Opening a body requires a successful
audit write. The audit does not copy message bodies.

| Audit action | What it records |
| --- | --- |
| `MESSAGE_TIMELINE` | A metadata page read for the selected sender, including automatic refreshes. |
| `MESSAGE_REVEAL` | A successful reveal or a refusal at the eligibility or reveal quota check. Inspect `detail.denied` to distinguish refusals. |
| `MESSAGE_TIMELINE_DENIED`, `MESSAGE_REVEAL_DENIED` | An authenticated request rejected earlier, such as an ordinary user's request or a reveal with no reason. The detail includes the HTTP status, selected `userId` and a denial category. The submitted body and free-form reason are discarded. |

The server limits each actor to 30 list requests per minute per instance and
`nexachat.admin.reveal.per-minute` single-message requests (default 10).
The two early denial actions share a separate allowance of 30 records per
actor per minute per instance. Additional attempts stay blocked but can be
absent from the log. Anonymous requests have no authenticated actor and
produce no account-linked entry.

The IP belongs to the requesting administrator or other caller. The monitor
uses `ClientIpResolver.loginClientIp` and leaves the IP empty if a trusted
proxy cannot identify the caller unambiguously. Check the
[Render proxy configuration](../operations/deploy-render.md#8-client-ip-behind-renders-proxy)
before using an IP to correlate requests.

The viewer excludes encrypted conversations and encrypted rows even after encryption is disabled,
non-text, suppressed, expired and recalled messages, deleted senders, and senders opted out
of analysis in the conversation. The UI hides the text after at most 30 seconds or on backgrounding.
The Alerts reference-only setting continues to govern the alert API. Anonymous safety signals
still cannot be used to fetch a message. Publish the bilingual privacy notice before enabling these routes.
