# NexaChat end-to-end scripts

Real-traffic verification of the message-lifecycle and presence contract against a
running backend (`docs/architecture/api-contract.md`, `docs/architecture/websocket-protocol.md`). They are
demo/CI smoke tools, not part of the app build.

## Live E2E entry points

| Kind | Entry points | Requires running backend |
| --- | --- | --- |
| **Live API/STOMP evidence** | `smoke_api.py` (and `smoke-api.sh`), `stomp_e2e.py`, `p0/p0_live.py`, `new_features/features_live.py`, `final/final_live.py`, `final/final_extended.py`, `summary/summary_e2e.py`, `calls/call_e2e.py`, `calls/call_media_e2e.py` | Yes (or explicit `--allow-skip` / `NOT_RUN` where documented) |
| **Live journey suites** | `journeys/run_journeys.py` (sequential runner for `journeys/*_e2e.py`; see `journeys/README.md`) | Yes (admin phones + local AI fallbacks; `NOT_RUN` for missing scripts/preconditions) |

## Prerequisites

- Backend healthy at `http://localhost:8080` and Postgres seeded (`demo/seed.sql`).
- Python 3.9+.
  - `smoke_api.py` and `perf_e2e.py`: standard library only.
  - `stomp_e2e.py`: `websocket-client` (`pip install websocket-client`).
- `jq` is **not** installed on the reference machine, so the smoke script is a
  Python-stdlib implementation of the same checks (the brief's sanctioned
  fallback); `smoke-api.sh` is a thin wrapper.
- Device suites (`device/social_emulator_e2e.py`) must not share the host with a
  Gradle build or a second emulator run: on the reference machine that contention
  produced a `com.android.systemui` ANR dialog which then surfaced as a misleading
  `id/phoneInput did not appear` product failure. Build the APK first, then run the
  devices one at a time, and dismiss any system dialog before starting.

Accounts: `smoke_api.py` uses the seed users **An** (`+84900000001`) and **Chi**
(`+84900000003`) plus **Binh** (`+84900000002`) as the non-member; all use
`password123` (`demo/seed.sql`). `stomp_e2e.py` additionally
registers a dedicated pair (`+84900000101`, `+84900000102`) because presence is
per-user: the demo accounts may hold a live session from another client, and a
second session suppresses that user's presence events by design.

Login is limited to 10 requests / 5 min per IP. Access tokens are cached for at
most 9 minutes in `%TEMP%/nexachat-e2e-tokens.json` (`/tmp` on POSIX) and
validated with `GET /users/me` before reuse; delete that file to force a fresh
login. Tokens are never printed.

## Run

```bash
bash tools/e2e/smoke-api.sh              # or: python tools/e2e/smoke_api.py
python tools/e2e/stomp_e2e.py            # ~30 s: events, presence, rate limit
python tools/e2e/perf_e2e.py             # ~2 min: 550-message corpus + latency
python tools/e2e/summary/summary_e2e.py    # AI summary API (fixture +849000003xx)
```

The admin journey reports `admin_builtin_rule_disable_restore` separately because
the scenario temporarily changes a server-wide alert rule. It runs only when
you explicitly confirm a disposable loopback backend.

```bash
python tools/e2e/journeys/admin_streak_e2e.py --base-url http://127.0.0.1:8094 \
    --only admin_builtin_rule_disable_restore --disposable-fixture
```

### Call media E2E (real WebRTC)

`calls/call_e2e.py` verifies the signaling contract only. `calls/call_media_e2e.py`
goes one step further: it builds two `aiortc` peer connections on top of the live
STOMP signaling and asserts that a real RTP stream flows in both directions.
It needs extra Python packages (`pip install aiortc av numpy websocket-client`).

```bash
# One process, two endpoints (loopback ICE, still a real RTP stack):
python tools/e2e/calls/call_media_e2e.py --media-seconds 5

# Two machines/processes: callee waits for an INVITE, caller dials it.
python tools/e2e/calls/call_media_e2e.py --role callee --base-url http://<host>:8080
python tools/e2e/calls/call_media_e2e.py --role caller --base-url http://<host>:8080 \
    --callee-phone +84900000122
```

The `both` run covers three scenarios: an audio call, a video call (tone + color
bars, decoded frames checked for non-silence and size), and an audio call whose
offer rides inside `INVITE` — the push-wake path where the callee fetches the
offer over `GET /api/v1/calls/{callId}/offer`. Each call ends with a `COMPLETED`
history row and the `CALL|...` terminal system line (`|VIDEO` suffix for video).

### Local mail sink (Mailpit)

For OTP journeys (`otp-forgot-password`, `account-deletion`), start a disposable Mailpit
instance, point the server at it, and read the 6-digit code from the captured message:

```bash
python tools/e2e/mail_sink.py start          # container nexachat-e2e-mailpit
python tools/e2e/mail_sink.py env              # NEXACHAT_MAIL_PROVIDER + MAIL_SMTP_*
# export those vars, restart the server, trigger the OTP flow, then:
python tools/e2e/mail_sink.py otp user@example.com
python tools/e2e/mail_sink.py stop
```

Offline checks: `python -m unittest tools/e2e/test_mail_sink.py`

Optional: `--base-url http://host:8080` on any script; `--bulk/--samples` for
`perf_e2e.py`.

Every check is fail-fast: the first broken expectation prints `[FAIL] <detail>`
and exits non-zero.

## What is verified

| Script | Checks |
| --- | --- |
| `smoke_api.py` | health; two-user login; idempotent DIRECT create; send/history; edit (`editedAt` set, identical edit no-op, foreign author 403 `NOT_MESSAGE_AUTHOR`, blank 400); delete idempotent (204/204), edit-after-delete 409 `MESSAGE_DELETED`; tombstone history shape (`content:null`, `attachments:[]`, `reactions:[]`, seq kept); search hit/miss/2-char floor/literal `%` and `_`/cursor paging/non-member 403 `NOT_MEMBER`; settings round-trip; unauthenticated 401. |
| `stomp_e2e.py` | `MESSAGE_CREATED` to peer and sender; `MESSAGE_UPDATED` payload equals the REST row; `MESSAGE_DELETED {messageId, deletedAt}`; duplicate `clientMessageId` re-broadcast with one row; `USER_ONLINE`/`USER_OFFLINE` with the 5 s coalescing window and flap suppression; `showPresence=false` silence plus hidden `peerPresence`; `RATE_LIMITED` on `/user/queue/errors` past 30 SENDs / 10 s. |
| `perf_e2e.py` | 500-message corpus paced at 25 sends / 10 s per author (under the 30 sends / 10 s bucket), then 50 samples each of edit/delete/search with p50/p95. |

## New-feature live suite

`tools/e2e/new_features/features_live.py` is one self-contained command for the
merged archive/inbox/reminder/poll/AI/privacy features. It creates its own
throwaway accounts (never the seed accounts), runs the checks, and cleans up
every flag, reminder, poll, reaction and message an endpoint allows it to
remove.

```bash
python tools/e2e/new_features/features_live.py                 # API_BASE_URL or localhost:8080
python tools/e2e/new_features/features_live.py --allow-skip    # offline machine: required skips exit 0
python tools/e2e/new_features/features_live.py --self-test     # mocked transport, no backend
python -m unittest tools/e2e/new_features/test_features_live.py
```

- Every check prints `PASS`/`FAIL` with the HTTP method, endpoint and status;
  any `FAIL` or required `SKIP` exits non-zero (`--allow-skip` only excuses
  skips).
- A non-loopback `--base-url` is refused unless
  `--i-know-this-is-not-prod` is passed.
- `--self-test` runs the non-STOMP scenarios against an in-memory transport, so
  the script's own request/assertion logic is verified without a server.
- Tokens, passwords and phone numbers are never printed; ids are masked.

Coverage: archive browser (`MEDIA`/`FILE`/`LINK`, sender/date filters, keyset
cursor, tombstone exclusion, non-member 403); inbox mute/unmute and
archive/unarchive flags (per-member); reminders CRUD plus creator/admin authz;
polls create/vote/change/retract/close/delete, anonymous vote-id omission and
the change feed; per-conversation AI opt-out; conversation pin (5-pin cap with
`409 CONVERSATION_PIN_LIMIT`); `showSeen=false` in both directions over STOMP;
`Idempotency-Key` replay on reminders and reactions; revoked-token STOMP
connect rejection and REST 401; group invite link create/preview/join/revoke;
group mentions and admin `mentionAll`; label CRUD, assignment and the 3-label
cap; author recall inside the window and `409 RECALL_WINDOW_EXPIRED` after it.

The recall-after check waits `E2E_RECALL_WAIT_SECONDS` (default 70) and expects
the server window to be shorter than that wait. A live run that proves the
minimum window sets `NEXACHAT_MESSAGE_RECALL_WINDOW=PT1M`. Use that shortened window only for the features expiry test; run other journeys with the normal PT24H window on the isolated stack. For reminder and offline DB operations, use a newly provisioned, explicitly attested disposable DB (see the fixture identity section below). Muted-conversation
push suppression has no HTTP hook: set `E2E_APP_CONTAINER` to the app container
(the suite counts `MockFcmGateway: Recorded data push of type NEW_MESSAGE`
lines; the server does not log the device label) or `E2E_PUSH_LOG_FILE` for
the offline self-test. With
neither set, that scenario is `NOT_RUN` and does not fail the process.

The suite does not drive the account-deletion flow (`DELETE /users/me`,
`POST /account-deletion/request` + `/confirm`), so the throwaway accounts,
their DIRECT conversation and the test GROUP conversations remain in the
database; all mutable state is reverted. Run it against a disposable local
database.

## Final-pass scenarios

`tools/e2e/final/final_live.py` covers the checks that need a disposable
database and, for two of them, a short row lock held through `psql` in the
suite's own Postgres container:

```bash
python tools/e2e/final/final_live.py --phase http \
    --base-url http://127.0.0.1:18082 \
    --db-container nexachat_e2e_grok2-db-1 \
    --db-user e2egrok2 --db-name nexachat_e2e_grok2
python tools/e2e/final/final_live.py --phase retention-seed ...
python tools/e2e/final/final_live.py --phase retention-observe --expect dry-run ...
python tools/e2e/final/final_live.py --phase retention-observe --expect deleted ...
```

- N parallel joins on a `maxUses=2` link never admit more than 2 members.
- A revoke that lands while a join is waiting on the conversation row does not
  reopen the link.
- Approving pending join requests stops at `maxUses`.
- Recalling a message removes that conversation's ask-cache rows.
- A spoofed `X-Forwarded-For` does not reset the per-IP invite preview bucket
  (60 previews / minute on the socket peer).
- Retention is opt-in. Seed aged rows, restart with dry-run, read
  `nexachat.retention.rows.observed`, then restart with deletion enabled.
  Active invites, unfired and repeating reminders, open polls, and attachments
  that are still bound to a live message stay. The script refuses any database
  container whose name is not the `nexachat_e2e_grok2` project.

## Deterministic REST response barrier (offline utility)

`response_barrier.py` is a standard-library HTTP reverse proxy for the
`auth-session-lifecycle` paused-response account-switch scenario. It forwards
the request immediately, buffers the complete upstream response, then holds
**all response headers and body** until release. WebSocket upgrades are
tunnelled so a STOMP frame can be held with the same rules (see Limits).
A `/held` entry therefore
means the upstream has completed; switch the client to account B before
releasing account A's response. This utility alone does not prove Android's
account isolation; the app journey must assert that separately.

```bash
python tools/e2e/response_barrier.py --upstream http://127.0.0.1:8080 \
    --port 18090 --control-port 18091 --max-hold-time 30
python -m unittest tools.e2e.test_response_barrier -v
```

For an Android emulator debug build, build from `android/` with
`./gradlew -PapiBaseUrl=http://10.0.2.2:18090 assembleDebug` (Windows:
`./gradlew.bat -PapiBaseUrl=http://10.0.2.2:18090 assembleDebug`). This overrides
`API_BASE_URL` in `local.properties` and the default `http://10.0.2.2:8080`.
The emulator host-loopback alias reaches the proxy; the proxy reaches the
backend on host port 8080. Changing the port requires rebuilding the APK.
The commands above only build; device installation and the account-switch
journey belong to the device owner. Debug permits cleartext HTTP.

Python scripts can import `Barrier` from `tools.e2e.response_barrier`:

```python
with Barrier("http://127.0.0.1:8080") as b:
    b.hold(method="GET", path=r"^/api/v1/conversations$", token_contains=account_a_token)
    # Start account A's request to b.url asynchronously (or trigger it in the app).
    held = b.wait_held(1, timeout=5)
    # Switch to B and assert B's independent request/state before releasing A.
    b.release(held[0]["id"])
    # Assert B still owns the visible UI and persisted state after A arrives late.
```

The control API is on `http://127.0.0.1:18091` (ephemeral ports by default in
the Python API), independent of proxy request capacity:

| Endpoint | JSON input / output |
| --- | --- |
| `POST /rules` | `{"method":"GET","path":"^/api/v1/conversations$","action":"hold","token_contains":"fixture-A"}` returns `201 {"id":...}`. Omit `token_contains` to match any Authorization value. |
| `POST /rules` | `{"path":"^/api/v1/conversations$","action":"delay_ms","delay_ms":500}` delays the response; `method` defaults to `GET`. |
| `GET /held` | `{"held":[{"id":...,"path":...,"age":...,"rule_id":...}]}`; age is seconds since buffering completed. Query strings and Authorization values are excluded. |
| `POST /release/<id>` | `{}` releases that response id; returns `{"released":[...]}`. |
| `POST /release/all` | `{}` releases the current queue in arrival order. |
| `POST /reset` | `{}` removes rules, releases held responses and invalidates matches whose upstream response is still in flight. |

Rules are persistent and first-match wins, matching the HTTP method and a
Python regex search on the URL path (without query). Rule ids and held-response
ids are distinct; release uses the latter. Python `b.release(count=1)` releases
the oldest response, while `b.release()` releases the current queue. Release
order describes unblocking order; operating-system scheduling can reorder
completion across independent client sockets. A reset does not cancel requests
or undo upstream writes. Install rules before triggering account A's request.

Limits: REST over **plain HTTP only** on both legs, with no TLS termination,
HTTPS upstream or CONNECT tunneling. WebSocket upgrades are tunnelled frame
by frame: a STOMP frame can be held or delayed with the same rules as a REST
response — the rule method is the STOMP command (`CONNECT`, `SEND`,
`MESSAGE`, ...) and the path is the STOMP destination header, while
`token_contains` matches the Authorization captured from the tunnelled
`CONNECT`. HTTP `CONNECT` requests and non-WebSocket upgrades return
**501**. A held frame does not by itself prove Android's realtime journey;
the `auth-session-lifecycle` row drives the paused-frame hold through the
tunnel when it can be established and reports that scenario as unproven
otherwise. Request chunking and `Expect:
100-continue` are rejected; upstream chunked responses are decoded and buffered.
HEAD, duplicate response headers, HTTP error status/body and ordinary binary
request/response bodies are preserved. Bodies default to at most 32 MiB each;
oversized requests return 400 and invalid/oversized/unreachable upstream
responses return a generic 502. Streaming/SSE is unsupported.

Bounds default to 32 held responses, 128 rules, 64 active connections per
listener and 5 seconds per blocking I/O operation; Python constructor options
can lower them. At held capacity, an additional response passes with an explicit
warning. At connection capacity, an additional client gets 503. Holds and delays
are capped by `max_hold_time` (30 seconds); timed-out holds auto-release with an
id-only warning. A test must observe its `/held` entry and finish the account
switch before that deadline. Context exit/Ctrl+C stops listeners, interrupts
clients/upstream reads and joins all workers; other in-progress socket I/O can
take up to its I/O timeout to unwind. Hostname lookup uses the OS resolver; use
a numeric loopback upstream for deterministic offline runs.

The unauthenticated control listener always binds to loopback; the proxy also
defaults to loopback. Rules/regexes and upstream are trusted local test inputs.
Do not expose the control API or use real production tokens. Access logging is
disabled and warnings contain no tokens or request targets; rule creation never
echoes its Authorization matcher. No device is needed for the offline tests.

## Controlled reminder clock helper

`tools/e2e/reminder_clock.py` adjusts reminder due times in the local PostgreSQL database (`docker exec <container> psql`) so occurrences come due deterministically during E2E verification (`polls-reminders` harness row) without waiting minutes for wall-clock sweeps or modifying production code:

```bash
python tools/e2e/reminder_clock.py make-due <reminder-id> [--minutes-ago 1]
python tools/e2e/reminder_clock.py wait-fired <reminder-id> [--timeout 10]
python tools/e2e/reminder_clock.py show <reminder-id>
python tools/e2e/reminder_clock.py occurrence <reminder-id>
```

- `make-due`: moves `remind_at` into the past while resetting `claimed_at = NULL`, `claim_token = NULL`, and `fired_at = NULL` so the row is immediately claimable by the scheduler's due sweep while preserving the `reminders_claim_pair` constraint.
- `wait-fired`: bounded poll until the occurrence is marked claimed or completed/fired; raises a clear error on timeout.
- `show`: prints reminder ID, due time, and status (`DUE`, `CLAIMED`, `FIRED`, or `SCHEDULED`) without printing message title/content.
- `occurrence`: derives the 32-hex occurrence identifier carried by push payloads (`SHA-256(reminderId + '|' + remindAt.toEpochMilli())[:16].hex()`) matching `FcmReminderPushSender.occurrenceKey`.
- Safety: refuses any database whose name does not contain `nexachat`, refuses non-local targets, and validates all IDs as UUIDs.

## E2E account manifest and opt-in cleanup (GH#322)

Every account a harness registers through `e2e_common.ensure_user` or the
stable-journeys disposable-register path is upserted into a JSON manifest at
`%TEMP%/nexachat-e2e-accounts.json` (`/tmp` on POSIX; written mode 0600 where
the platform allows it). An entry carries `{phone, password, userId,
displayName, source, base_url, addedAt}` — the credentials needed to log in
for deletion later, never an access or refresh token. Harnesses that rotate
the password mid-run (password-reset, password-change journeys) call
`e2e_accounts.rotate_password` so the manifest keeps the final credential.
The demo seed accounts, the `stomp_e2e.py` pair (`+84900000101/102`) and the
`+849000005xx`/`+849000003xx` fixture ranges are a hard refuse-list: they are
never recorded and never sent a DELETE even if an entry names them.

`e2e_accounts.py cleanup` replays the manifest for one backend: for each
entry it logs in fresh (never a cached token), then issues
`DELETE /api/v1/users/me {password}` — the same self-tombstone the product's
account-deletion flow performs. Logins are paced (≥1 s apart) under the
10-requests/5-min login bucket, honouring one `retryAfterSeconds` wait.
Per-account verdicts: `TOMBSTONED` (deleted, entry pruned), `ALREADY_GONE`
(404, entry pruned — re-runs converge to an empty manifest), `SKIPPED`
(refuse-list or 401 password drift, entry kept), `FAILED` (transport or
other HTTP error, entry kept). Cleanup is opt-in and best-effort: it never
changes a journey or campaign verdict, and its counts land under
`summary.account_cleanup` when driven by the harness flag
(`stable_journeys.py --cleanup`, also `NEXACHAT_E2E_CLEANUP=1`).

```bash
python tools/e2e/e2e_accounts.py list                    # masked credentials
python tools/e2e/e2e_accounts.py cleanup --base-url http://localhost:8080 --dry-run
python tools/e2e/e2e_accounts.py cleanup --base-url http://localhost:8080
python -m unittest tools/e2e/test_e2e_accounts.py        # offline
```

Tombstone semantics and limits: `DELETE /users/me` marks the account
(`deletedAt` set → the phone returns 404 on login and the row is free to
register again), rotates the password, and removes the contact identity —
but messages the account sent remain visible to peers and groups it created
keep their other members. Only manifest-recorded accounts are swept: throwaway
accounts created before this manifest existed, or by flows that bypass the
record hooks, still linger; run cleanup against a disposable local database
as before.

## Stable journeys

`device/stable_journeys.py` coordinates the phase 08 matrix using the existing
adb UI, REST and STOMP helpers. It pins every adb call to `emulator-5554`,
refuses production for these mutating journeys, and requires an evidence
directory outside the repository for a real run. Account deletion is always
ordered last and is limited to a disposable account.

Runnable rows are `auth-login`, `chat-send-receive`, `chat-interactions`,
`calls-injected-notification`, `injected-notifications`, `summary-ask`,
`archive-preferences`, `groups-contacts`, `labels-lifecycle`,
`polls-reminders`, `offline-sync`, `accessibility-sweep`, and — provisioned
by `--dstack` — the mail rows `otp-forgot-password` and `account-deletion`
(always last; disposable account only). The two push rows call
`device/inject_push.py` rather than assembling a broadcast. The
`accessibility-sweep` row walks the `CRITICAL_SCREENS` inventory (inbox,
direct chat, group chat, archive, settings, labels, contacts) under every
EN/VI x light/dark x 100%/200% variant, runs the `device/a11y_oracle.py`
checks on each dumped UI tree (a screenshot-only cell is never a pass;
cells whose oracle cannot run report BLOCKED_CAPABILITY), and restores
locale, night mode, font scale, TalkBack and animator state in `finally`.

Status of the `emulator-5554` board (refreshed 2026-11-21 after the
board-v1216b run at `851e8905` and the post-#264 verification run at
`4561c11b`; each status is a fact about that run, not a promise about the
next checkout):

| Row | Status | Note |
| --- | --- | --- |
| `auth-login` | `PASS` | seeded sign-in reaches the inbox |
| `chat-send-receive` | `PASS` | device send renders; peer REST/STOMP agree |
| `chat-interactions` | `PASS` | react, reply, edit, recall, forward and receipt on device + peer. Fresh-install rerun after #264's writer-starvation fix passed attempt-1 |
| `offline-sync` | `PASS` | full journey: offline queue, force-stop survival, exactly-once flush, >100-conversation paged inbox, multi-batch `POST /api/v1/sync`, ABA re-login. Post-#264 rerun passed attempt-2 (attempt-1 timed out mid fresh-install drain — the drain still takes minutes; it no longer wedges live writes) |
| `injected-notifications` | `PASS` | `NEW_MESSAGE`/`REMINDER` shade posts without leaking payload bodies |
| `archive-preferences` | `PASS` | tabs, paging and filters; caller-only flag privacy |
| `labels-lifecycle` | `PASS` | create/assign/filter/delete with one dialog surface across rotation and stop-start |
| `groups-contacts` | `PASS` | attempt-2; attempt-1's pending-request queue arrival classified as product flake, not reproduced |
| `polls-reminders` | `PASS` | typed-error classification for `reminder_clock` (#248) held |
| `summary-ask` | `PASS` | ask flow and citation footer render on device |
| `calls-injected-notification` | `PASS` | injected incoming-call notification drives the call UI |
| `account-deletion` | wired (`--dstack`) | mail/REST deletion plus the in-app UI slice when the disposable stack owns the app's compile-time port (run alone, shared server stopped); otherwise the REST/OTP deletion plus the explicit gap — never a silent pass |
| `accessibility-sweep` | evidence captured, findings filed | 56/56 cells captured (EN/VI × light/dark × 100%/200% × 7 screens); 372 oracle findings filed as issue #254 — product half partially addressed by #260 (inbox row descriptions), oracle decorative-rid blind spot fixed by #258; not a release gate |
| `otp-forgot-password` | runnable (`--dstack`) | requires the disposable stack; not run in this refresh |
| `media` | driver landed (#257) | media fixture push driver + upload byte-hash oracle merged; board pass not yet recorded |
| `auth-session-lifecycle` | `BLOCKED_CAPABILITY` | REST token lifecycle and the barrier-tunnel paused-frame A→B isolation run; the register-UI scenario needs the mail sink applied to the shared server and the password-change dialog has no wired UI driver. Its executor still runs: it proves the REST session ops on disposable accounts (register/login, invalid credentials, refresh rotation with the rotated-away token rejected, logout, logout-all killing a concurrent session, password change with the old password rejected) and returns partial coverage naming the exact undriven scenarios instead of a silent pass |
| `calls-signaling` | `BLOCKED_CAPABILITY` | needs a maintained call UI driver; `call_e2e.py` proves signaling only |
| `room-13-14-upgrade` | `BLOCKED_CAPABILITY` | needs the RC build; `AppDatabase` is version 21 now, so the verified v1.1.0/v1.1.1 fixtures are not a 13→14 migration pair |
| `v111-rc-upgrade` | `BLOCKED_CAPABILITY` | needs the v1.2 RC build (`com.nexachat.debug` cannot replace the release package in place) |

`--list` prints the static disposition per row — `Runnable with existing
helpers`, or the exact gap for `media`, `calls-signaling`, both upgrade rows
and `account-deletion` (whose mail/REST flow still executes under `--dstack`).
Rows whose gap is a missing runtime driver, such as `auth-session-lifecycle`,
report the exact undriven scenario at run time instead.

With `--dstack` the mail rows provision a disposable backend via
`disposable_stack.py`: `otp-forgot-password` then runs the full
request/wrong/expired/reused/resend flow to PASS (expiry is proven by rewinding
`expires_at` inside the disposable database), and `account-deletion` executes
its mail/REST portion plus the in-app UI slice — sign-in, wrong-password
refusal, OTP confirm, deleted-account cache and phone reuse on device — when
the disposable stack owns the app's compile-time port (run the row alone with
the shared local server stopped; the stack is pinned to that port). When the
port is occupied the row still proves the REST/OTP deletion and reports the
explicit gap instead of a silent pass. Without `--dstack` both rows raise
`CapabilityBlocked` before Mailpit or a database is touched.

```bash
python tools/e2e/device/stable_journeys.py --list
python tools/e2e/device/stable_journeys.py --dry-run --rows auth-login,chat-send-receive
python tools/e2e/device/stable_journeys.py --rows auth-login,chat-send-receive \
    --evidence-dir <external-evidence-directory>
python -m unittest discover -s tools/e2e/device -p "test_*.py"
```

The dry run prints structured adb argv and REST/STOMP requests without
contacting a device or server. Each evidence row contains a JSON summary,
sanitized REST/STOMP transcripts, screenshots and filtered logcat where the
device is available. Unsupported rows carry an explicit capability reason.

Results use `PASS`, `FAIL_PRODUCT` (an observed app assertion failed with
evidence), `FAIL_HARNESS_OR_ENVIRONMENT` (for example readiness, APK or device
failure), `BLOCKED_CAPABILITY` (the row cannot be asserted with the available
approved tooling), and `NOT_RUN`. A failed row may be retried once; the final
status and retry are recorded. The matrix and offline coordinator tests are in
[`device/stable_journeys.py`](device/stable_journeys.py) and
[`device/test_stable_journeys.py`](device/test_stable_journeys.py).

## Cleanup / side effects

- `smoke_api.py` and `stomp_e2e.py` soft-delete every message they created (run
  cleanup in a `finally`, so a failed run still cleans up). Tombstone rows remain
  in the conversation, as the contract requires.
- The DIRECT conversations they create (An↔Chi, the dedicated pair) are
  idempotent and persist.
- `perf_e2e.py` **leaves** its `e2e-bulk-<timestamp>` rows in place (≈550 deleted
  or edited rows would exceed the 30 writes/min/user budget to clean up); run it
  against a demo database you can reseed.

## Disposable database identity (required for direct SQL E2E oracles)

A local/loopback hostname is not a fixture attestation. When provisioning a
**new disposable** Compose fixture, generate a fresh UUID (for example with
`python -c "import uuid; print(uuid.uuid4())"`). Add the following labels only
to its DB service in an isolated Compose override before creation:

```yaml
services:
  db:
    labels:
      io.nexachat.e2e.fixture: "${NEXACHAT_E2E_FIXTURE_ID:?set a fresh fixture UUID}"
      io.nexachat.e2e.db: "${NEXACHAT_E2E_DB_NAME:?set the fixture database name}"
```

Export the same `NEXACHAT_E2E_FIXTURE_ID`, exact
`NEXACHAT_E2E_DB_CONTAINER` returned by that fixture's Compose project, and
`NEXACHAT_E2E_DB_NAME`. If specified, `NEXACHAT_E2E_REMINDER_DB` must equal
that database. Never relabel an existing production or shared database.
The reminder clock and offline server DB oracle inspect only non-secret
metadata on a local Docker socket, match both labels and the running state,
and pin the full immutable container ID before running psql. Missing or
mismatched bindings fail before SQL. No Docker context over TCP/SSH is accepted.
Injected fake runners in unit tests do not connect to Docker.

## Release APK fixtures

`tools/e2e/fixture_apks.py` downloads verified release APKs (`nexachat-v1.1.0.apk`, `nexachat-v1.1.1.apk`) and their SHA-256 checksums from GitHub Releases into `tools/e2e/.fixtures/` for upgrade journey tests. It verifies checksums atomically, reuses existing verified files without re-downloading, and inspects package metadata and signer certificates via Android SDK build-tools (`aapt` and `apksigner`). Run `python tools/e2e/fixture_apks.py fetch v1.1.0 v1.1.1` to fetch fixtures, `python tools/e2e/fixture_apks.py describe <apk>...` to inspect and assert shared signers, or `python -m unittest tools/e2e/test_fixture_apks.py` to run offline tests.
