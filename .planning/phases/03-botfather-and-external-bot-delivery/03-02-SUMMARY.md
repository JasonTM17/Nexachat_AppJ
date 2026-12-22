---
phase: 03-botfather-and-external-bot-delivery
plan: "02"
subsystem: auth
tags: [jwt, stomp, account-kind, bots, recovery, device-tokens, postgresql, integration-testing]
requires:
  - phase: 03-botfather-and-external-bot-delivery
    plan: "01"
    provides: V49 users.account_kind, User.AccountKind/isBot, HUMAN-scoped UserRepository lookups and SQL credential/roster triggers
provides:
  - HUMAN-only JWT principal admission with BOT rejection and /api/v1/bot-api filter skip
  - BOT STOMP CONNECT/SEND rejection using current account_kind and suspension/revocation rules
  - BOT guards in AuthService, TokenService and GoogleSignInService credential paths
  - BOT guards before effects in EmailOtpService, EmailRecoveryService, AccountDeletionService and DeviceTokenService
  - Forged JWT/STOMP, service-guard and credential SQL evidence in BotHumanAuthIT and BotHumanCredentialGuardTest
affects: [03-03, 03-04, 03-05, 03-06, 03-07, 03-09, 03-10, 03-18]
tech-stack:
  added: []
  patterns:
    - Reuse the cached validity projection plus an explicit account_kind lookup so human admission excludes BOT without changing HUMAN suspension/deletion semantics or existing repository-mock seams
    - Reject BOT targets before credential, OTP, mail, rate-limit, device-token or account-mutation side effects, with PostgreSQL credential triggers as final defense
    - Skip the isolated /api/v1/bot-api prefix in the human JWT filter while preserving ordinary human JWT admission
key-files:
  created:
    - server/src/test/java/com/nexachat/bot/BotHumanAuthIT.java
    - server/src/test/java/com/nexachat/bot/BotHumanCredentialGuardTest.java
  modified:
    - server/src/main/java/com/nexachat/auth/JwtAuthFilter.java
    - server/src/main/java/com/nexachat/ws/StompAuthChannelInterceptor.java
    - server/src/main/java/com/nexachat/auth/AuthService.java
    - server/src/main/java/com/nexachat/auth/TokenService.java
    - server/src/main/java/com/nexachat/auth/google/GoogleSignInService.java
    - server/src/main/java/com/nexachat/recovery/EmailOtpService.java
    - server/src/main/java/com/nexachat/user/EmailRecoveryService.java
    - server/src/main/java/com/nexachat/user/AccountDeletionService.java
    - server/src/main/java/com/nexachat/notification/DeviceTokenService.java
key-decisions:
  - Reject BOT signed JWTs using current account_kind on both REST and STOMP admission; keep the existing ACCOUNT_SUSPENDED rejection shape so HUMAN suspension/deletion policy is unchanged and Phase 2 BOT-JWT expectations stay intact.
  - Keep the cached generic validity lookup and add an explicit account_kind check instead of replacing existing mocked query seams, so pre-existing unit-test stubs remain usable while BOT rows are classified by kind rather than suspension.
  - Reject BOT targets before OTP/mail/rate-limit/device/account effects in each bounded service; SQL triggers from V49 remain the final credential defense.
  - Record no-source-change dispositions for E2eeDeviceService (generic JWT + e2ee_devices SQL trigger) and SignupEmailOtpService (no existing bot target); preserve all pre-existing dirty E2EE files untouched.
requirements-completed: [BF-01, BF-02, BF-09]
duration: ~37min
completed: 2026-12-23
---

# Phase 03 Plan 02: Human Credential and JWT/STOMP Boundary Summary

**BOT identities are rejected on human JWT/STOMP admission and every bounded credential, recovery, device and account-deletion path, while HUMAN registration, refresh, password, suspension and recovery policy is preserved with real PostgreSQL SQL-trigger evidence.**

## Performance

- **Duration:** ~37 min
- **Started:** 2026-12-22T21:25:05Z (evidence directory created 04:25 +07)
- **Completed:** 2026-12-22T22:02:33Z (2026-12-23 +07)
- **Tasks:** 2/2 completed
- **Files modified:** 11 owned files (2 created, 9 modified)

## Accomplishments

- `JwtAuthFilter` classifies BOT accounts through `users.account_kind`, skips `/api/v1/bot-api`, and rejects forged BOT JWTs while preserving HUMAN suspension/deletion/revocation behavior.
- `StompAuthChannelInterceptor` rejects BOT accounts on CONNECT and rechecks account kind during session validation/SEND, while preserving HUMAN session and revocation fences.
- `AuthService` (login/refresh/changePassword/resetPassword), `TokenService` (issue/rotate) and `GoogleSignInService` (signIn/link/unlink/issueLinkNonce) reject BOT targets before human credential/token/identity effects.
- `EmailOtpService`, `EmailRecoveryService`, `AccountDeletionService` and `DeviceTokenService` reject BOT targets before OTP, mail, rate-limit, device-token or deletion side effects; existing HUMAN paths remain intact.
- Added real-PostgreSQL `BotHumanAuthIT` (forged JWT/STOMP, service guards, credential SQL triggers, HUMAN registration/login/refresh/password/suspension policies) and `BotHumanCredentialGuardTest` (bounded unit guards for auth, Google, OTP/recovery, device-token and account-deletion services).

## Task Commits

Each task was committed atomically on owned paths only:

1. **Task 1: Human auth/token paths** - `7bfeee7d7` (feat)
2. **Task 2: Recovery/device/account mutations** - `ad2a9ff57` (feat)

_No STATE.md, ROADMAP.md, REQUIREMENTS.md, shared dirty files or unrelated untracked files were staged or committed. No plan metadata commit is included in this executor commit; root owns shared metadata._

## Files Created/Modified

- `server/src/main/java/com/nexachat/auth/JwtAuthFilter.java` - HUMAN account-kind admission, BOT JWT rejection, `/api/v1/bot-api` filter skip.
- `server/src/main/java/com/nexachat/ws/StompAuthChannelInterceptor.java` - BOT rejection on STOMP CONNECT and session/SEND validity checks.
- `server/src/main/java/com/nexachat/auth/AuthService.java` - BOT guards in login, refresh owner state, changePassword and resetPassword.
- `server/src/main/java/com/nexachat/auth/TokenService.java` - BOT guards in issue and rotate before token persistence/rotation.
- `server/src/main/java/com/nexachat/auth/google/GoogleSignInService.java` - BOT guards in signIn, link, unlink and issueLinkNonce without live OAuth.
- `server/src/main/java/com/nexachat/recovery/EmailOtpService.java` - BOT guards in authenticated OTP verification/removal/deletion-code, public request, passwordless email lookup, consume and shared requireHumanAccount guard.
- `server/src/main/java/com/nexachat/user/EmailRecoveryService.java` - requireHumanAccount before requestVerification/verify/remove/requestDeletionCode effects.
- `server/src/main/java/com/nexachat/user/AccountDeletionService.java` - BOT rejection in deleteAccount and deleteAccountByVerifiedRecovery before mutation.
- `server/src/main/java/com/nexachat/notification/DeviceTokenService.java` - BOT rejection in registerToken and unregisterToken(UUID, ...).
- `server/src/test/java/com/nexachat/bot/BotHumanAuthIT.java` - Real-PostgreSQL forged JWT/STOMP, credential SQL and HUMAN-policy IT.
- `server/src/test/java/com/nexachat/bot/BotHumanCredentialGuardTest.java` - 13 focused unit tests for bounded auth/Google/OTP/recovery/device/account guards.

## Verification and Gate Evidence

Evidence root: `%TEMP%/nexachat-botfather-03-02-01a29cc3` (`C:\Users\ADMIN\AppData\Local\Temp\nexachat-botfather-03-02-01a29cc3`). Owned disposable PostgreSQL target verified before SQL: container `nexachat-botfather-03-pg` at `127.0.0.1:55448`, database `nexachat_test`, PostgreSQL 16.16 (`it-target-verification.txt`).

| Gate | Command / target | Result | Evidence |
|---|---|---|---|
| Task 1 gate attempt 1 | `IT_DB_URL=jdbc:postgresql://127.0.0.1:55448/nexachat_test IT_DB_USER=nexachat IT_DB_PASSWORD=nexachat MAVEN_OPTS='-Xmx1024m -XX:ActiveProcessorCount=2' mvn -B -f server/pom.xml '-DargLine=-Xmx768m -XX:MaxMetaspaceSize=384m -XX:ActiveProcessorCount=2' '-DforkCount=1' '-DreuseForks=false' '-Dtest=BotCommandsTest' '-Dit.test=BotHumanAuthIT' verify` | FAIL exit 1 (recorded separately): `BotCommandsTest` 7/7 PASS; `BotHumanAuthIT` 3 tests, 1 failure (HTTP register 400) | `task1-gate.log`, `task1-gate-exit.txt`, `task1-gate-command.txt`, `task1-gate-attempt1/` (log + XML/TXT reports) |
| Task 1 gate attempt 2 (final) | Same command after fixture phone correction | PASS exit 0; `BotCommandsTest` 7/7, `BotHumanAuthIT` 3/3; 10 tests, 0 failures/errors/skips | `task1-gate-attempt2.log`, `task1-gate-attempt2-exit.txt`, `task1-gate-attempt2-command.txt`, `task1-gate-attempt2/` (log + XML/TXT reports) |
| Task 2 unit gate | `IT_DB_URL=... MAVEN_OPTS='-Xmx1024m -XX:ActiveProcessorCount=2' mvn -B -f server/pom.xml '-DargLine=-Xmx768m -XX:MaxMetaspaceSize=384m -XX:ActiveProcessorCount=2' '-DforkCount=1' '-DreuseForks=false' '-Dtest=BotHumanCredentialGuardTest' test` | PASS exit 0; `BotHumanCredentialGuardTest` 13/13 | `task2-unit.log`, `task2-unit-exit.txt`, `task2-unit-command.txt`, `task2-unit/` (log + XML/TXT reports) |
| Task 2 combined verify gate | Same focused verify command as Task 1 (`BotCommandsTest` + `BotHumanAuthIT`) after Task 2 source edits | PASS exit 0; `BotCommandsTest` 7/7, `BotHumanAuthIT` 3/3; 10 tests, 0 failures/errors/skips | `task2-combined.log`, `task2-combined-exit.txt`, `task2-combined-command.txt`, `task2-combined/` (log + XML/TXT reports) |
| Diff/ownership checks | `git diff --check` on all 11 owned paths; `git diff --check 3f5654539..HEAD -- <owned paths>`; `git status --short -- <owned paths>` | PASS exit 0; no whitespace errors; owned working tree clean | console output; `git show --stat` for both task commits |

Distinct tested classes across the gates: `BotCommandsTest` (7), `BotHumanAuthIT` (3), `BotHumanCredentialGuardTest` (13) = 23 distinct tests. The Task 2 combined verify reruns the same 10 Task 1 gate tests and is not counted as new coverage. No old tests or rerun counts were inflated. No broader suite expansion was run, per plan.

## Decisions Made

- Use current `users.account_kind` at human admission in both REST and STOMP, while keeping the existing generic validity projection plus explicit kind lookup; this preserves HUMAN suspension/revocation behavior and existing test-mock seams while rejecting BOT identities by kind rather than by suspension.
- Add `/api/v1/bot-api` as an explicit `JwtAuthFilter.shouldNotFilter` skip so the upcoming isolated bot-token chain never receives human JWT processing.
- Reject BOT targets before credential/OTP/mail/rate-limit/device/account side effects; keep `USER_NOT_FOUND`/generic `INVALID_CREDENTIALS`/`INVALID_OR_EXPIRED_CODE` shapes to avoid BOT-specific oracles and preserve HUMAN endpoint behavior.
- Leave `E2eeDeviceService` source unchanged (bounded no-source-change disposition): the generic human JWT filter rejects BOT callers and the V49 `e2ee_devices_no_bot_account` trigger is proven by direct SQL in `BotHumanAuthIT`; all pre-existing dirty E2EE files remain untouched.
- Leave `SignupEmailOtpService` unchanged: signup OTP creation has no existing bot user target and creates only HUMAN accounts.

## Deviations from Plan

### Test-fixture corrections (no production scope change)

**1. [Rule 3 - Blocking test fixture] HTTP registration phone range must be a valid libphonenumber mobile prefix**
- **Found during:** Task 1 gate attempt 1 (`BotHumanAuthIT.humanRegistrationLoginRefreshAndPasswordPolicyIsPreserved`)
- **Issue:** `ItPhoneRanges` assigns `BotHumanAuthIT` the DB-fixture prefix `+84721`, which the database accepts for `newUser` fixtures but `PhoneNormalizer`/libphonenumber rejects as an invalid Vietnamese mobile number, so HTTP `POST /api/v1/auth/register` returned 400.
- **Fix:** Added a bounded valid `+84972` + 6-digit helper for the HTTP auth-policy test accounts and removed those accounts at the end of the test; kept `ItPhoneRanges` DB fixtures unchanged.
- **Files modified:** `server/src/test/java/com/nexachat/bot/BotHumanAuthIT.java`
- **Verification:** Task 1 gate attempt 2 PASS (7 unit + 3 IT); Task 2 combined verify gate PASS.
- **Committed in:** `7bfeee7d7` (Task 1 commit)

---

**Total deviations:** 1 auto-fixed (1 blocking test fixture)
**Impact on plan:** No production behavior change or scope expansion; test-only phone selection correction.

## Threat/Security Evidence

- **T-03-02-1 (Spoofing/Elevation, auth) — mitigated:** `JwtAuthFilter` and `StompAuthChannelInterceptor` consult current `users.account_kind`; `BotHumanAuthIT` proves forged BOT JWTs are rejected on REST (`403 ACCOUNT_SUSPENDED`) and STOMP CONNECT/SEND (dropped) while active HUMAN REST/STOMP admission and suspended-HUMAN `403 ACCOUNT_SUSPENDED` behavior are preserved. `TokenService.issue/rotate` and `AuthService` login/refresh/password paths reject BOT; unit evidence covers Google signIn/link/unlink/issueLinkNonce.
- **T-03-02-2 (Information disclosure, recovery/device) — mitigated:** BOT guards run before OTP issuance/consumption, mail dispatch, rate-limit budget, device-token registration/unregistration and email recovery effects; `BotHumanCredentialGuardTest` uses package-private collaborators as null sentinels where guards must run before any touch, and verifies no mail/rate-limit/token repository interactions for BOT targets.
- **T-03-02-3 (Tampering, account) — mitigated:** `AccountDeletionService.deleteAccount` and `deleteAccountByVerifiedRecovery` reject BOT accounts before any tombstone/mutation; `EmailOtpService`/`AccountDeletionService` guard `consume` and recovery paths; direct SQL inserts for `refresh_tokens`, `email_otps`, `user_identities`, `user_device_tokens` and `e2ee_devices` with BOT parents are rejected by V49 triggers in `BotHumanAuthIT`.
- **T-03-02-SC (Tampering/packages) — accepted:** No new dependency was added; existing Maven/JUnit/Flyway/JDBC stack only.
- **Preservation:** Pre-existing dirty E2EE Android/test files, EN/VI strings, `.env.example`, `docker-compose.yml`, `docs/README.md`, `README.vi.md`, `docs/architecture/e2ee.md`, and prior untracked files were not modified by this plan and were not staged. `E2eeDeviceService` and `SignupEmailOtpService` received no source change.
- **Pending acceptance:** Phase 2 device UAT groups and Phase 3 device/runtime checks remain pending; no Android device/emulator/AVD, live OAuth provider, webhook HTTPS transport, deployment, push/PR or real third-party messages were exercised.

## Issues Encountered

- Task 1 gate attempt 1 failed only on one newly added HTTP registration fixture using the invalid-for-HTTP `+84721` prefix; the failure/recovery is recorded separately (`task1-gate-attempt1` vs `task1-gate-attempt2`) and no production code was changed for it.
- Task 2 unit and combined gates passed on first attempts.

## User Setup Required

None - no external service configuration or manual data change required.

## Next Phase Readiness

- Plan 03-03 can build on the HUMAN/BOT credential/STOMP guards and V49 SQL defenses for relationship/profile/send boundaries.
- Plan 03-04 can add the isolated `/api/v1/bot-api` chain; `JwtAuthFilter` already skips that prefix and rejects BOT JWTs.
- Blocker/limit: device/runtime acceptance and webhook HTTPS transport remain pending; no deployment, push or real outbound messaging occurred.

## Self-Check: PASSED

- Created files exist on disk: `server/src/test/java/com/nexachat/bot/BotHumanAuthIT.java`, `server/src/test/java/com/nexachat/bot/BotHumanCredentialGuardTest.java` (verified).
- Both owned task commits exist in git: `7bfeee7d7`, `ad2a9ff57` (verified via `git log`/`git show --stat`).
- Named gates: Task 1 attempt 2 PASS (7 unit + 3 IT), Task 2 unit PASS (13), Task 2 combined verify PASS (7 unit + 3 IT); `git diff --check` on owned paths PASS.
- No STATE.md, ROADMAP.md, REQUIREMENTS.md, shared metadata or unrelated dirty files were staged or committed by this executor.
