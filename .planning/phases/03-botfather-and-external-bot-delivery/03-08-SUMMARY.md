---
phase: 03-botfather-and-external-bot-delivery
plan: "08"
subsystem: bot-webhook-transport
tags: [bots, webhook, ssrf, dns-pinning, tls-verification, httpclient5, bounded-resources, synthetic-https, dependency-disposition]
requires:
  - phase: 03-botfather-and-external-bot-delivery
    plan: "07"
    provides: Durable webhook-ready bot queue/delivery rows and resolved Apache/OSV version decisions
provides:
  - Coordinated httpclient5 5.6.6 with httpcore5/httpcore5-h2 5.4.4 overrides and recorded advisory disposition
  - Validated bounded delivery properties (DNS/HTTP/worker/encryption) with redacted key output
  - Canonical public HTTPS URL + all-answer public DNS destination policy with immutable frozen addresses
  - Bounded pinned original-host verified transport with synthetic HTTPS/DNS test seams and no secret/body logs
affects: [03-09, 03-10, 03-19]
tech-stack:
  added:
    - org.apache.httpcomponents.client5:httpclient5:5.6.6
    - org.apache.httpcomponents.core5:httpcore5:5.4.4
    - org.apache.httpcomponents.core5:httpcore5-h2:5.4.4
  patterns:
    - Destination policy parses URL length<=2048, requires HTTPS 443/8443, canonical IDN ASCII host by strict IDNA, rejects IP/numeric-obfuscated/userinfo/query/fragment/local/reserved hosts, then rejects any non-public IPv4/IPv6 special answer and freezes all answers into an immutable PinnedDestination
    - Bounded DNS lookup uses a fixed 2-thread daemon ThreadPoolExecutor with bounded queue, 2s deadline and max 8 answers; overflow/timeout/interrupted lookups fail closed without spawning replacement threads
    - Transport creates a fresh per-attempt single-connection manager/client with direct-only route planner, no proxy/redirect/retry/cookie/compression/shared-pool/trust-all, TLS 1.2/1.3 with DefaultHostnameVerifier, original hostname Host/SNI, and frozen DNS answers
    - Resource bounds: pool 1s, connect 2s, TLS handshake 2s, read 4s, total 10s, global concurrency 4, request 64KiB, response 4KiB, headers 16KiB/64 entries/8KiB line, watchdog cancellation closes in-flight requests
    - Package-private test seams inject synthetic truststore SSLContext and public-pinned-to-loopback address mapping; production wiring uses system trust and bounded scheduler bean, with no private-destination configuration toggle
key-files:
  created:
    - server/src/main/java/com/nexachat/bot/delivery/BotDeliveryProperties.java
    - server/src/main/java/com/nexachat/bot/delivery/BotDeliveryConfiguration.java
    - server/src/main/java/com/nexachat/bot/delivery/WebhookDestinationPolicy.java
    - server/src/test/java/com/nexachat/bot/delivery/WebhookDestinationPolicyTest.java
    - docs/quality/bot-webhook-dependency.md
    - server/src/main/java/com/nexachat/bot/delivery/PinnedWebhookTransport.java
    - server/src/test/java/com/nexachat/bot/delivery/PinnedWebhookTransportTest.java
  modified:
    - server/pom.xml
key-decisions:
  - Pin Spring Boot-managed HttpClient properties to httpclient5 5.6.6 and httpcore5 5.4.4 and add a direct httpclient5 dependency; the resolved dependency tree confirms client5 5.6.6 with httpcore5/httpcore5-h2 5.4.4 and the advisory disposition documents CVE-2026-64607/71290/54399 fixes plus the retained slopcheck 45 version-count caveat.
  - Bind BotDeliveryProperties through Binder in BotDeliveryConfiguration with a direct NEXACHAT_BOT_WEBHOOK_ENCRYPTION_KEY environment override so the required deployment key name works without editing application.yml (outside this plan's owned files); blank key remains allowed, malformed supplied key fails startup and toString redacts it.
  - Keep production destination validation strictly public: PinnedDestination enforces public addresses at construction, the policy rejects any forbidden answer in the full answer set, and only package-private constructors in the delivery package accept synthetic TLS trust and loopback address mapping.
  - Keep BotDeliveryConfiguration free of a PinnedWebhookTransport bean reference so Task 1 compiled independently; Task 2 wires the transport as a Spring @Component using the bounded botWebhookTransportScheduler bean, while the conditional botWebhookWorkerScheduler bean is gated by nexachat.bot.delivery.worker.enabled (default true).
  - Treat all non-2xx, redirect, protocol-limit, TLS, timeout and cancellation outcomes as safe code/status results; receiver bodies and secrets are never returned or logged, and 429 Retry-After is parsed only as bounded seconds capped to the configured retry maximum (<=300s).
requirements-completed: [BF-06, BF-09]
duration: ~28min
completed: 2026-12-23
---

# Phase 03 Plan 08: Patched HTTP Dependencies and Bounded Public HTTPS Transport Summary

**Coordinated Apache HttpClient5 5.6.6/core5 5.4.4 resolved with all-answer public DNS policy and a bounded pinned original-host HTTPS webhook transport proven by synthetic TLS/DNS tests.**

## Performance

- **Duration:** ~28 min (executor window; evidence created ~14:39 +07, final gate ~15:06 +07)
- **Started:** 2026-12-23T07:39:11Z (approx.)
- **Completed:** 2026-12-23T08:07:21Z (2026-12-23 15:07 +07)
- **Tasks:** 2/2 completed
- **Files modified:** 8 unique owned files (7 created, 1 modified: `server/pom.xml`)

## Accomplishments

- Added coordinated `httpclient5.version=5.6.6` / `httpcore5.version=5.4.4` overrides and the direct `httpclient5` dependency; saved a clean `dependency:tree` showing `client5:5.6.6` with `core5:httpcore5:5.4.4` and `core5:httpcore5-h2:5.4.4`.
- Added `docs/quality/bot-webhook-dependency.md` recording the Apache/OSV advisory disposition (CVE-2026-64607, CVE-2026-71290, CVE-2026-54399 fixed-versions, selected-version OSV `{}` caveat as non-proof, official central/parent POM evidence, retained slopcheck 45 version-count warning) and the execution-time resolution gate.
- Added `BotDeliveryProperties` with validated bounded DNS/HTTP/worker/encryption defaults and redacted encryption-key `toString`; malformed or wrong-length supplied keys fail validation.
- Added `BotDeliveryConfiguration` with Binder-backed properties (including `NEXACHAT_BOT_WEBHOOK_ENCRYPTION_KEY` env override), bounded destination policy bean owning the DNS executor, and bounded single-thread daemon scheduler beans for transport watchdogs and the conditional worker.
- Added `WebhookDestinationPolicy` with strict canonical HTTPS/IDN/host/port validation, conservative IPv4/IPv6 special-purpose rejection (including mixed-answer rejection, IPv4-mapped/NAT64/Teredo/6to4/documentation/ULA/link-local/multicast/reserved), immutable frozen `PinnedDestination` addresses, and a two-thread bounded DNS lookup that stays capped when lookups ignore interruption.
- Added `PinnedWebhookTransport` with frozen safe-IP DNS resolver, original-host URI/Host/SNI/certificate verification (TLS 1.2/1.3, `DefaultHostnameVerifier`), fresh per-attempt single-connection direct client, disabled redirects/proxies/retries/cookies/compression/shared pool/trust-all, bounded deadlines/caps/concurrency, watchdog cancellation and safe outcome codes with no receiver-body/secret logs.
- Added `WebhookDestinationPolicyTest` (17 tests) and `PinnedWebhookTransportTest` (12 synthetic-HTTPS tests with keytool-generated certificates and a JDK `HttpsServer`), proving success, SNI/capture, untrusted certificate, hostname mismatch, redirect refusal, DNS rebinding immunity, header/body/request bounds, retry-after cap, total deadline, in-flight cancel, no automatic retry, and no secret/body logging.

## Task Commits

Each task was committed atomically on owned paths only:

1. **Task 1: Exact patched dependency/properties/DNS policy** - `60d5c03bd` (feat)
2. **Task 2: Bounded original-host verified transport** - `3dcd3696b` (feat)

_Note: No STATE.md, ROADMAP.md, REQUIREMENTS.md, other plans or unrelated dirty baseline files were staged or committed. `03-08-SUMMARY.md` is committed separately._

## Files Created/Modified

- `server/pom.xml` - Boot-managed `httpclient5`/`httpcore5` version overrides to 5.6.6/5.4.4 and direct `httpclient5` dependency.
- `server/src/main/java/com/nexachat/bot/delivery/BotDeliveryProperties.java` - validated DNS/HTTP/worker/encryption property sections with safe defaults and redacted key output.
- `server/src/main/java/com/nexachat/bot/delivery/BotDeliveryConfiguration.java` - properties Bean, public destination policy Bean, bounded transport/worker scheduler Beans.
- `server/src/main/java/com/nexachat/bot/delivery/WebhookDestinationPolicy.java` - canonical URL/host validation, IANA public address policy, frozen destination record, bounded DNS lookup.
- `server/src/test/java/com/nexachat/bot/delivery/WebhookDestinationPolicyTest.java` - 17 policy, IP/IDN/URL, DNS rebinding/capacity and property/key tests.
- `docs/quality/bot-webhook-dependency.md` - exact artifact/advisory/version disposition and resolution evidence.
- `server/src/main/java/com/nexachat/bot/delivery/PinnedWebhookTransport.java` - verified pinned bounded HTTPS transport and safe outcome mapping.
- `server/src/test/java/com/nexachat/bot/delivery/PinnedWebhookTransportTest.java` - 12 synthetic HTTPS/TLS/DNS/limit/cancel/logging tests.

## Verification and Gate Evidence

Evidence root: `%TEMP%/nexachat-botfather-03-08-01a29cc3` (`C:\Users\ADMIN\AppData\Local\Temp\nexachat-botfather-03-08-01a29cc3`).

| Gate | Command / target | Result | Evidence |
|---|---|---|---|
| Task 1 unit gate (attempt 3, final Task 1 source) | `MAVEN_OPTS='-Xmx1024m -XX:ActiveProcessorCount=2' mvn -B -f server/pom.xml '-DargLine=-Xmx768m -XX:MaxMetaspaceSize=384m -XX:ActiveProcessorCount=2' '-DforkCount=1' '-DreuseForks=false' '-Dtest=WebhookDestinationPolicyTest' test` | PASS exit 0; 17 tests, 0 failures/errors/skips | `task1-gate-attempt3-command.txt`, `task1-gate-attempt3.log`, `task1-gate-attempt3-exit.txt`, `task1-gate-attempt3/` |
| Task 1 dependency tree (attempt 2, final pom) | `mvn -B -f server/pom.xml '-Dincludes=org.apache.httpcomponents.client5:httpclient5,org.apache.httpcomponents.core5:*' dependency:tree` | PASS exit 0; client5 5.6.6, httpcore5 5.4.4, httpcore5-h2 5.4.4 | `task1-dependency-tree-attempt1.log`, `task1-dependency-tree-attempt1-exit.txt`, `task1-dependency-tree-attempt2-command.txt`, `task1-dependency-tree-attempt2.log`, `task1-dependency-tree-attempt2-exit.txt` |
| Task 2 verify gate (attempt 3, final current source) | `MAVEN_OPTS='-Xmx1024m -XX:ActiveProcessorCount=2' mvn -B -f server/pom.xml '-DargLine=-Xmx768m -XX:MaxMetaspaceSize=384m -XX:ActiveProcessorCount=2' '-DforkCount=1' '-DreuseForks=false' '-Dtest=PinnedWebhookTransportTest,WebhookDestinationPolicyTest' test` | PASS exit 0; 12 + 17 = 29 tests, 0 failures/errors/skips | `task2-gate-attempt3-command.txt`, `task2-gate-attempt3.log`, `task2-gate-attempt3-exit.txt`, `task2-gate-attempt3/` |
| Diff/ownership checks | `git diff --check` on exact owned paths; `git show --stat` task commits; `git status --short` | PASS exit 0; only owned files committed; unrelated dirty baseline untouched | commit stats / `git status` |

Distinct tested classes across passing gates: `WebhookDestinationPolicyTest` (17), `PinnedWebhookTransportTest` (12) = 29 distinct tests. No broader suite expansion was run.

Gate history (preserved separately, never counted as coverage): Task 1 attempt 1 failed compilation on a nested method reference; attempt 2 failed one IPv6 test because signed-byte comparisons missed `0x80`/`0xff` octets; attempt 3 passed. Task 2 preliminary compile attempt 1 failed on a `manager.close()` checked-exception clause; attempt 2 compiled. Task 2 gate attempt 1 failed the success test because the test policy returned a mixed public/private answer list instead of a changing lookup; attempts 2 and 3 passed (attempt 3 added the no-automatic-retry hit-count assertion). No production assertion was weakened.

## Decisions Made

- Keep the exact plan-selected Apache versions (`httpclient5` 5.6.6, `httpcore5`/`httpcore5-h2` 5.4.4) rather than Boot's 5.5.2/5.3.6; record the advisory disposition and the retained slopcheck 45 version-count caveat in `docs/quality/bot-webhook-dependency.md`.
- Bind properties through Spring `Binder` in `BotDeliveryConfiguration` and apply the exact `NEXACHAT_BOT_WEBHOOK_ENCRYPTION_KEY` environment override there, because `application.yml` is not in this plan's owned files; missing key remains allowed while malformed supplied key fails startup.
- Keep the public-address invariant inside `PinnedDestination` construction and make private/synthetic overrides available only through package-private transport constructors; the production Spring bean uses system trust and the bounded watchdog scheduler bean.
- Define `PinnedWebhookTransport` as a Spring `@Component` wired by constructor to `botWebhookTransportScheduler`, while `botWebhookWorkerScheduler` is conditional on `nexachat.bot.delivery.worker.enabled` (default true); this keeps Task 1 compiling before Task 2 and leaves durable worker wiring to plan 03-10.
- Map all transport/protocol failures to bounded safe codes (`TLS_FAILED`, `HEADER_LIMIT`, `RESPONSE_TOO_LARGE`, `REDIRECT_BLOCKED`, `RATE_LIMITED`, `TIMEOUT`, `CANCELLED`, etc.) with receiver bodies and secrets excluded from outcomes and logs; 429 `Retry-After` is capped to `min(300, retryMaxSeconds)`.

## Deviations from Plan

### Auto-fixed Issues

**1. [Rule 1 - Bug] IPv6 special-range byte comparisons treated signed bytes as unsigned**
- **Found during:** Task 1 gate attempt 2
- **Issue:** `2620:4f:8000::/48` (and any byte >= 0x80, e.g. `3fff::/20` second byte `0xff`) compared `byte == 0x80`/`0xff`, which is false for signed Java bytes, so a special IPv6 answer was accepted.
- **Fix:** Normalized all IPv6 octet comparisons through `u(byte) = value & 0xff`; the mixed-answer test then rejected the address.
- **Files modified:** `server/src/main/java/com/nexachat/bot/delivery/WebhookDestinationPolicy.java`
- **Verification:** Task 1 gate attempt 3 and combined final gate passed all IPv6 cases.
- **Committed in:** `60d5c03bd` (part of Task 1 commit)

**2. [Rule 3 - Blocking test setup] Test policy returned a mixed answer list instead of simulating rebinding**
- **Found during:** Task 2 gate attempt 1
- **Issue:** The success test intended to prove DNS rebinding immunity but passed `[public, private]` in one resolution, which the policy correctly rejects as `NON_PUBLIC_ADDRESS`.
- **Fix:** Changed the test lookup to return the public address on the first call and a private address on a hypothetical second call, then asserted only one lookup occurred and delivery succeeded through the frozen public pin.
- **Files modified:** `server/src/test/java/com/nexachat/bot/delivery/PinnedWebhookTransportTest.java`
- **Verification:** Task 2 gate attempts 2 and 3 PASS (29 tests).
- **Committed in:** `3dcd3696b` (part of Task 2 commit)

**3. [Rule 3 - Blocking compile] Removed impossible checked-exception catch and unused imports in transport**
- **Found during:** Task 2 preliminary compile attempt 1
- **Issue:** `PoolingHttpClientConnectionManager.close()` does not declare `IOException`; the per-attempt cleanup try/catch did not compile.
- **Fix:** Call `manager.close()` directly after the idempotent safety comment and removed unused imports.
- **Files modified:** `server/src/main/java/com/nexachat/bot/delivery/PinnedWebhookTransport.java`
- **Verification:** Preliminary compile attempt 2 and all gate attempts passed.
- **Committed in:** `3dcd3696b` (part of Task 2 commit)

---

**Total deviations:** 3 auto-fixed test/compile/defect issues (Rules 1 and 3); no production contract deviation from the plan. No new files outside the plan's `files_modified` list were added.

## Threat/Security Evidence

- **T-03-08-1 (Information disclosure/Spoofing, SSRF/TLS) - mitigated:** `WebhookDestinationPolicy` enforces HTTPS 443/8443, canonical IDN ASCII hosts, rejects IP/numeric/userinfo/query/fragment/local/reserved hosts, rejects any private/link-local/loopback/multicast/reserved/documentation/shared/benchmark/IPv4-mapped/transition/Teredo/6to4/ULA answer in a mixed set, and freezes immutable `PinnedDestination` addresses. `PinnedWebhookTransport` resolves only those frozen public addresses while keeping the original hostname for Host/SNI/certificate verification; tests prove SNI capture, untrusted certificate failure, hostname mismatch failure, redirect refusal, and DNS rebinding immunity via a changing lookup.
- **T-03-08-2 (Denial of service, DNS/HTTP) - mitigated:** Bounded two-thread DNS executor with bounded queue/2s deadline/max 8 answers plus a test proving thread count stays capped when lookups ignore interruption; per-attempt fresh single-connection manager with direct route/no proxy/no redirect/no retry/no cookies/no compression/no shared pool/trust-all; pool 1s/connect 2s/TLS 2s/read 4s/total 10s, global concurrency 4, request 64KiB, response 4KiB, headers 16KiB/64 entries/8KiB line, watchdog cancellation; tests cover oversized request/body, cumulative and parser header limits, total deadline, in-flight cancellation, and no automatic retry.
- **T-03-08-3 (Tampering, dependency) - mitigated:** Exact coordinated client/core versions resolved in the dependency tree; advisory disposition and official-source/OSV caveats recorded; no unresolved version choice and no arbitrary substitute versions used.
- **T-03-08-SC (Tampering/packages) - mitigated:** `httpclient5 5.6.6` / `httpcore5 5.4.4` chosen from official Apache release notes and Central parent POM, OSV `{}` read-time disposition recorded as non-proof, slopcheck 45 version-count/no-repo warning retained; compile/dependency-tree/synthetic runtime gates passed (durable worker runtime remains 03-10).
- **Secret/body logging check:** `PinnedWebhookTransportTest.neverLogsSecretRequestBodyOrReceiverBody` captures DEBUG logs and proves the secret header, request payload and receiver error bodies never appear in log messages; outcomes only carry safe codes/status/retry-after.
- **Preservation:** Unrelated dirty baseline files (`.env.example`, `README.vi.md`, Android E2EE sources/tests, EN/VI strings, `docker-compose.yml`, `docs/README.md`, `docs/architecture/e2ee.md`, `docs/operations/e2ee-preview.vi.md`, `E2eeVerificationBoundaryTest.java`, recovery sentinel) were not modified, staged or committed. No worktree, branch switch, deployment, push, PR or real third-party webhook messages occurred.
- **Pending acceptance:** Phase 2 device UAT and Phase 3 device/runtime acceptance remain pending; encrypted webhook secret/mode control (03-09), durable webhook worker/retry/privacy races (03-10), real external receiver delivery/runtime behavior, and Android management remain pending and were not simulated as passed.

## Issues Encountered

- **Task 1 attempt 1:** nested method reference in `BoundedDnsLookup` constructor failed compile; fixed to `BoundedDnsLookup::hostnameAnswersAsList`.
- **Task 1 attempt 2:** signed byte comparison bug in IPv6 special-range checks; fixed with unsigned normalization.
- **Task 2 preliminary compile attempt 1:** impossible `IOException` catch around `manager.close()`; fixed.
- **Task 2 gate attempt 1:** test policy returned mixed public/private answers instead of a rebinding sequence; fixed before attempts 2/3.
- **No unresolved dependency blockage:** exact versions `5.6.6`/`5.4.4` resolved from Maven Central successfully; no version substitution was needed.

## User Setup Required

None - no external service configuration or manual data change required. Deployment key env `NEXACHAT_BOT_WEBHOOK_ENCRYPTION_KEY` will be consumed by the 03-09 encryption/control implementation; blank remains allowed for polling/reply-only deployments.

## Next Phase Readiness

- Plan 03-09 can reuse `BotDeliveryProperties`, `WebhookDestinationPolicy` and `PinnedWebhookTransport` (with its safe outcome codes) for encrypted secret storage, mode control and safe status; the deployment key env override is already bound by `BotDeliveryConfiguration`.
- Plan 03-10 can inject `botWebhookWorkerScheduler` (conditional `nexachat.bot.delivery.worker.enabled`) and call `PinnedWebhookTransport.deliver(url, secret, body, cancelled)` for durable worker delivery while reusing the bounded retry settings; no private destination path or trust-all toggle exists.
- Blocker/limit: device/emulator UAT, webhook secret/control, durable worker delivery/retry and real third-party messaging remain pending and were not simulated as passed.

## Self-Check: PASSED

- Created files exist on disk: `server/src/main/java/com/nexachat/bot/delivery/BotDeliveryProperties.java`, `BotDeliveryConfiguration.java`, `WebhookDestinationPolicy.java`, `PinnedWebhookTransport.java`, `server/src/test/java/com/nexachat/bot/delivery/WebhookDestinationPolicyTest.java`, `PinnedWebhookTransportTest.java`, `docs/quality/bot-webhook-dependency.md` (verified).
- Both owned task commits exist in git: `60d5c03bd`, `3dcd3696b` (verified via `git log`/`git show --stat`).
- Named gates: Task 1 unit gate PASS (17 tests, attempt 3); dependency tree PASS (client5 5.6.6, core5 5.4.4, attempt 2); final Task 2 verify gate PASS (29 tests = 17 + 12, attempt 3); `git diff --check` on owned paths PASS; owned working tree clean.
- Task commits contain only owned plan paths; unrelated dirty baseline files were not modified, staged or committed. SUMMARY committed separately.
