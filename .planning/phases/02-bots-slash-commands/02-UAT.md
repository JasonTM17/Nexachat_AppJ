---
status: testing
phase: 02-bots-slash-commands
source: [02-VERIFICATION.md]
started: 2026-12-22T12:13:40.036Z
updated: 2026-12-22T12:13:40.036Z
---

# Phase 2 — Device acceptance

All four implementation plans and automated gates are complete. Independent goal verification is `human_needed`, 11/12 truths; no source/wiring blocker. No device/emulator/AVD is available in this workspace. These items remain pending, not failed.

## Current Test

number: 1
name: Bots/help/slash flow and restored sheet
expected: |
  Enable/disable follows confirmed server state; selection preserves arguments,
  mentions and reply context without sending; Send produces one attributable bot
  reply. Portrait/landscape and sheet restoration retain usable composer/controls
  and cannot insert an old conversation/session selection.
awaiting: user response

## Tests

### 1. Bots/help/slash flow and restored sheet

Test: On a device/emulator, use a DIRECT and GROUP chat. More → Bots → enable helper/dice → Commands → Use; also type `/` and filter a target. Try Unicode arguments, a mention and reply draft, then Send. Disable and inspect no-installed/no-match/Open Bots states. Rotate with the sheet/draft open, reopen/restore and switch conversation/session. Check ordinary group-member and E2EE/unavailable controls.

expected: Confirmed installation updates; selection never sends automatically; arguments/mentions/reply remain valid; Send yields one durable reply identified by bot name. Disabled commands cannot insert. Rotation/restoration causes no duplicate selection, stale-scope insertion or panel covering the composer in either orientation.
result: [pending]

### 2. Runtime layout and accessibility

Test: Keep the keyboard open; use 200% font and light/night themes. Operate Close, Retry, Enable/Disable, Commands, Use and Open Bots with TalkBack and DPAD/Enter, then select a slash row.

expected: Text and controls remain readable/reachable, focus and keyboard return to the composer, the full qualified token is announced once, and successful mutation feedback does not repeat on idle/help rendering or rotation. Touch targets remain usable.
result: [pending]

## Summary

total: 2
passed: 0
issues: 0
pending: 2
skipped: 0
blocked: 0

## Gaps

None reported. Pending runtime acceptance is not an observed implementation defect.

## Continuation

Run `$gsd-verify-work 2` when a device/emulator is available and record actual results. Per `gsd-execute-phase`, keep Phase 2 pending until verification reruns as `passed`; an acknowledgement alone does not close these tests. APK: `android/app/build/outputs/apk/debug/app-debug.apk`; guide: `docs/architecture/bots-slash-commands.md`.
