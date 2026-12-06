#!/usr/bin/env python3
"""One-shot gap audit. Only local fixtures; keep failure evidence and no retries."""
from __future__ import annotations
import argparse
import json
import os
import re
import signal
import subprocess
import sys
import time
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import stable_journeys as sj
from gap_audit_device import DiagnosticAdb, device_overrides
from gap_audit_mail import run_mail_row, write_crash_attribution
from gap_audit_media import run_row as run_media_checked_row

BASE = "76143a909afd74954d73cc10cc88d5f3669c1ae4"
LANES = {
    "storage": ["android-instrumentation", "offline-sync", "room-13-14-upgrade", "v111-rc-upgrade"],
    "conversation": ["chat-send-receive", "chat-interactions", "groups-contacts", "labels-lifecycle", "archive-preferences"],
    "advanced": ["polls-reminders", "summary-ask", "accessibility-sweep"],
    "media": ["media", "calls-injected-notification", "injected-notifications", "auth-login", "auth-session-lifecycle"],
    "backend": ["recall-window", "group-minimum", "calls-signaling"],
    "mail": ["otp-forgot-password", "account-deletion"],
}
URL = "http://127.0.0.1:8080"
SERIAL = "emulator-5554"
RUNNER = "com.nexachat.debug.test/androidx.test.runner.AndroidJUnitRunner"


def write_json(path, data):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(data, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


def git(*args):
    return subprocess.check_output(["git", *args], text=True, timeout=15).strip()


def identity():
    head = git("rev-parse", "HEAD")
    if head != os.environ["GITHUB_SHA"]:
        raise RuntimeError("checkout does not match the triggered SHA")
    for tree in ("android", "server", "site"):
        if git("rev-parse", f"{head}:{tree}") != git("rev-parse", f"{BASE}:{tree}"):
            raise RuntimeError(f"product tree differs from baseline: {tree}")
    if os.environ.get("RUNNER_ENVIRONMENT") != "github-hosted":
        raise RuntimeError("only a disposable GitHub-hosted runner is permitted")
    return head


def execute(command, log, timeout=300):
    try:
        proc = subprocess.run(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                              text=True, errors="replace", timeout=timeout)
        raw = proc.stdout
        code = proc.returncode
    except subprocess.TimeoutExpired as exc:
        raw = exc.stdout or ""
        if isinstance(raw, bytes):
            raw = raw.decode(errors="replace")
        raw += "\nTIMEOUT\n"
        code = 124
    log.write_text(sj.sanitize_text(raw), encoding="utf-8")
    return code, raw


def capture_video(row, context):
    """Capture actual emulator display; unreviewed diagnostic, not visual PASS."""
    target = Path(context["row_dir"]) / "continuous-screen.mp4"
    meta = {"status": "VIDEO_NOT_AVAILABLE", "visual_acceptance": "NOT_REVIEWED",
            "reason": "No verified recording display; functional assertions remain independent."}
    proc = None
    log = None
    start = time.monotonic()
    try:
        if os.environ.get("DISPLAY") == ":97":
            tree = subprocess.check_output(["xwininfo", "-root", "-tree"], text=True, timeout=5)
            if not re.search(r"Android Emulator|nexachat-audit", tree, re.I):
                raise RuntimeError("emulator window not verified")
            log = (target.parent / "video-recorder.log").open("w")
            proc = subprocess.Popen(
                ["ffmpeg", "-nostdin", "-hide_banner", "-loglevel", "error", "-y",
                 "-f", "x11grab", "-framerate", "5", "-video_size", "1400x2100",
                 "-i", ":97.0", "-vf", "scale=960:-2", "-c:v", "libx264",
                 "-preset", "veryfast", "-crf", "30", "-pix_fmt", "yuv420p",
                 str(target)], stdout=log, stderr=log)
            time.sleep(1)
            if proc.poll() is not None:
                raise RuntimeError("recorder exited")
            start = time.monotonic()
    except Exception as exc:
        meta["reason"] = sj.sanitize_text(str(exc))[:200]
    try:
        return run_media_checked_row(row, context)
    finally:
        # Preserve the original row outcome; a video is supplementary and
        # cannot convert functional assertions into a visual acceptance.
        if proc is not None:
            try:
                if proc.poll() is None:
                    time.sleep(3.5)
                    proc.send_signal(signal.SIGINT)
                    proc.wait(timeout=20)
                measured = float(subprocess.check_output(
                    ["ffprobe", "-v", "error", "-show_entries", "format=duration",
                     "-of", "default=nw=1:nk=1", str(target)], text=True, timeout=10))
                elapsed = time.monotonic() - start
                if measured >= max(1, elapsed - 25):
                    meta.update(status="CAPTURED_UNREVIEWED", duration_seconds=measured,
                                path=target.name)
                    meta.pop("reason", None)
                else:
                    meta["reason"] = "recorded duration shorter than elapsed row"
            except Exception as exc:
                meta["reason"] = sj.sanitize_text(str(exc))[:200]
            finally:
                if proc.poll() is None:
                    proc.kill()
                    proc.wait(timeout=5)
        if log is not None:
            log.close()
        write_json(target.parent / "video-status.json", meta)


def row_result(case, status, reason="", **extra):
    return {"id": case, "status": status, "reason": reason, **extra}


def migration_evidence(raw):
    """Only count named migration checks once the whole instrumentation suite passed."""
    return {
        "room_13_14": (
            "INSTRUMENTATION_STATUS: class=com.nexachat.core.database.RoomV14MigrationInstrumentedTest" in raw
            and "INSTRUMENTATION_STATUS: test=upgradePreservesHistoryAndBothOutboxesAndResetsLostCache" in raw),
        "full_schema_chain": (
            "INSTRUMENTATION_STATUS: class=com.nexachat.core.database.RoomMigrationInstrumentedTest" in raw
            and "INSTRUMENTATION_STATUS: test=fullChainFromOldestExportedSchemaPreservesRows" in raw),
    }


def current_room_version():
    source = sj.ROOT / "android/app/src/main/java/com/nexachat/core/database/AppDatabase.java"
    match = re.search(r"@Database\(.*?\bversion\s*=\s*(\d+)", source.read_text(encoding="utf-8"), re.S)
    if not match:
        raise RuntimeError("could not read checked-out Room schema version")
    return int(match[1])


def release_gap(case, version, migration):
    # Keep the distinct signed APK lifecycle gate blocked. Instrumentation
    # migration coverage cannot certify an install-in-place release upgrade.
    if case == "room-13-14-upgrade":
        observation = ("Room 13->14 instrumentation passed." if migration.get("room_13_14")
                       else "Room 13->14 instrumentation was not established in this run.")
        return (f"Current source declares Room {version}. {observation} "
                "Historical signed APK 13->14 in-place upgrade with queued sends remains unverified; "
                "need an attested same-package, same-signer release pair configured for the isolated backend.")
    if case == "v111-rc-upgrade":
        return (f"Current source declares Room {version}. The campaign APK is com.nexachat.debug; "
                "a debug install cannot replace the release package com.nexachat. "
                "The historical v1.1.1 to release-candidate in-place upgrade remains unverified; "
                "need an attested same-signer isolated-backend APK pair.")
    raise ValueError("unexpected release gap")


def instrument(apk, test_apk, out):
    adb = ["adb", "-s", SERIAL]
    for suffix, cmd in (("app", adb + ["install", "-r", str(apk)]),
                        ("test", adb + ["install", "-r", str(test_apk)]),
                        ("runner", adb + ["shell", "pm", "list", "instrumentation"])):
        ec, raw = execute(cmd, out / f"instrument-{suffix}.log", 180)
        if ec or (suffix != "runner" and "Success" not in raw) or (
                suffix == "runner" and RUNNER not in raw):
            return row_result("android-instrumentation", "FAIL_HARNESS_OR_ENVIRONMENT",
                              f"instrumentation preflight failed: {suffix}")
    ec, raw = execute(adb + ["shell", "am", "instrument", "-w", "-r", RUNNER],
                      out / "instrumentation.log", 2700)
    count = re.search(r"OK \((\d+) tests?\)", raw)
    if ec == 0 and count and int(count.group(1)) > 0 and not re.search(
            r"FAILURES!!!|INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED", raw):
        return row_result("android-instrumentation", "PASS", tests=int(count.group(1)),
                          evidence="instrumentation.log", migration_checks=migration_evidence(raw))
    state = "FAIL_TEST" if "FAILURES!!!" in raw else "FAIL_HARNESS_OR_ENVIRONMENT"
    return row_result("android-instrumentation", state,
                      "Inspect class/test assertion and stack trace; root cause not yet established.",
                      evidence="instrumentation.log", exit_code=ec)


def devices(lane, out, apk, test_apk):
    results = []
    if lane == "storage":
        try:
            results.append(instrument(apk, test_apk, out))
        except Exception as exc:
            results.append(row_result("android-instrumentation", "FAIL_HARNESS_OR_ENVIRONMENT",
                                      sj.sanitize_text(str(exc))[:250]))
    ids = [case for case in LANES[lane] if case != "android-instrumentation"]
    os.environ["NEXACHAT_UI_ONE_ATTEMPT"] = "1"
    try:
        with device_overrides():
            summary = sj.run_campaign(
                sj.select_rows(",".join(ids)), base_url=URL, serial=SERIAL, apk=apk,
                evidence_dir=out / "rows", reset_app_data=True,
                runner=run_mail_row if lane == "mail" else capture_video,
                adb_adapter=DiagnosticAdb(SERIAL))
        if lane == "mail":
            write_crash_attribution(out / "rows" / summary["run_id"])
        for row in summary.get("rows", []):
            reason = str(row.get("reason") or "")
            if row["id"] in {"room-13-14-upgrade", "v111-rc-upgrade"} and row["status"] == "BLOCKED_CAPABILITY":
                instrumentation = next((r for r in results if r["id"] == "android-instrumentation"), {})
                checks = instrumentation.get("migration_checks", {}) if instrumentation.get("status") == "PASS" else {}
                reason = release_gap(row["id"], current_room_version(), checks)
            results.append(row_result(row["id"], row["status"],
                                      sj.sanitize_text(reason)[:600],
                                      attempts=len(row.get("attempts", [])),
                                      evidence=f"rows/{summary['run_id']}/{row['id']}",
                                      visual_acceptance="NOT_REVIEWED"))
        if summary.get("run_error") or summary.get("settings_restored") is False or summary.get("night_mode_restored") is False:
            results.append(row_result("harness-restore", "FAIL_HARNESS_OR_ENVIRONMENT",
                                      sj.sanitize_text(str(summary.get("run_error") or "settings restoration failed"))))
        if summary["git_head"] != os.environ["GITHUB_SHA"] or summary["apk_sha256"] != sj.sha256_file(apk):
            results.append(row_result("source-identity", "FAIL_HARNESS_OR_ENVIRONMENT",
                                      "journey report source or APK identity disagrees"))
    except Exception as exc:
        results.append(row_result("campaign", "FAIL_HARNESS_OR_ENVIRONMENT",
                                  sj.sanitize_text(str(exc))[:300]))
    return results


def backend(out):
    from contextlib import redirect_stdout, redirect_stderr
    sys.path.insert(0, str(HERE.parent / "new_features"))
    import features_live as features
    results = []
    # Each scenario uses dedicated synthetic accounts; disposable stack is destroyed.
    for name in ("recall-window", "group-minimum"):
        log = features.CheckLog()
        raw = out / (name + ".private")
        try:
            with raw.open("w") as stream, redirect_stdout(stream), redirect_stderr(stream):
                client = features.Client(base_url=URL, timeout=15)
                if not features.check_server_health(client):
                    raise RuntimeError("fixture health unavailable")
                if name == "recall-window":
                    os.environ["E2E_RECALL_WAIT_SECONDS"] = "70"
                    fx = features.setup_fixtures(client, log, pin_groups=0)
                    features.scenario_recall(log, client, fx)
                else:
                    a, b, c = [features.create_user(client, f"Audit Group {i}") for i in range(3)]
                    path = "/api/v1/conversations/group"
                    for label, members in [
                        ("single_invitee", [b["id"]]),
                        ("duplicate_invitee", [b["id"], b["id"]]),
                        ("creator_and_one", [a["id"], b["id"]]),
                    ]:
                        response = client.post(path, token=a["token"],
                                               body={"title": "Audit boundary", "memberIds": members})
                        log.expect_status(label, response, 400, "POST", path)
                        log.expect(label + "_code", features._error_code(response) == "VALIDATION_FAILED",
                                   "POST", path, response.status)
                    created = client.post(path, token=a["token"],
                                          body={"title": "Audit exactly three", "memberIds": [b["id"], c["id"]]})
                    log.expect_status("three_people", created, 201, "POST", path)
                    if created.status == 201:
                        roster = {str(x.get("userId")) for x in created.json().get("members", [])}
                        log.expect("three_person_roster", roster == {a["id"], b["id"], c["id"]},
                                   "POST", path, created.status)
                code = log.summary()
            state = "PASS" if code == 0 and log.passed > 0 else "FAIL_TEST"
            results.append(row_result(name, state, passed=log.passed, failed=log.failed,
                                      skipped=log.skipped, evidence=name + ".log"))
        except Exception as exc:
            results.append(row_result(name, "FAIL_HARNESS_OR_ENVIRONMENT",
                                      features.safe_exception(exc), evidence=name + ".log"))
        finally:
            if raw.exists():
                (out / (name + ".log")).write_text(sj.sanitize_text(raw.read_text()), encoding="utf-8")
                raw.unlink()
    code, raw = execute([sys.executable, str(HERE.parent / "calls" / "call_e2e.py"),
                         "--base-url", URL], out / "calls-signaling.log", 300)
    passes = len(re.findall(r"^\[PASS\]", raw, flags=re.M))
    results.append(row_result("calls-signaling",
                              "PASS" if code == 0 and passes == 5 else "FAIL_TEST",
                              "Actual STOMP only, not physical audio or FCM.",
                              passed=passes, exit_code=code, evidence="calls-signaling.log"))
    return results


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("lane", choices=LANES)
    parser.add_argument("--out", required=True, type=Path)
    parser.add_argument("--apk", type=Path)
    parser.add_argument("--test-apk", type=Path)
    args = parser.parse_args()
    args.out.mkdir(parents=True, exist_ok=True)
    results = []
    head = None
    try:
        head = identity()
        if args.lane == "backend":
            results = backend(args.out)
        else:
            if not args.apk or not args.test_apk:
                raise RuntimeError("both verified APK paths required")
            results = devices(args.lane, args.out, args.apk, args.test_apk)
    except Exception as exc:
        results.append(row_result("campaign-preflight", "FAIL_HARNESS_OR_ENVIRONMENT",
                                  sj.sanitize_text(str(exc))[:300]))
    seen = {r["id"] for r in results}
    results.extend(row_result(case, "NOT_RUN", "Lane did not reach this case.")
                   for case in LANES[args.lane] if case not in seen)
    write_json(args.out / "lane-findings.json",
               {"baseline": BASE, "head": head, "lane": args.lane, "results": results})
    for result in results:
        print(result["id"], result["status"], result.get("reason", ""), flush=True)
    return 0 if all(r["status"] == "PASS" for r in results) else 1


if __name__ == "__main__":
    raise SystemExit(main())

