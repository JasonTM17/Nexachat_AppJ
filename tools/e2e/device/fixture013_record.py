#!/usr/bin/env python3
"""Opt-in recorder for one existing NexaChat stable-journey row (host only).

No product changes, no new emulator, no production traffic, no synthetic video.
One recording per row/attempt; a >180-second recording fails closed. This tool
does not assert visual correctness; a reviewer still inspects the real footage.
"""
from __future__ import annotations

import argparse
import contextlib
import hashlib
import importlib
import json
import math
import os
from pathlib import Path
import re
import shutil
import socket
import subprocess
import sys
import tempfile
import time
from datetime import datetime, timezone
import uuid
from urllib.parse import urlsplit
import fixture013_semantics

SERIAL = "emulator-5554"
PACKAGE = "com.nexachat.debug"
AVD = "nexachat-audit"
HOLD_SECONDS = 3.5
MAX_RECORD_SECONDS = 180
FOREGROUND_RE = re.compile(
    r"(?:topResumedActivity|mResumedActivity|ResumedActivity)\s*[:=]"
    r"[^\n]*?\b([a-zA-Z][\w.]*)/[^\s}]+"
)
SAFE_LABEL_RE = re.compile(r"[A-Za-z0-9][A-Za-z0-9-]{0,47}\Z")
CREATE_NO_WINDOW = getattr(subprocess, "CREATE_NO_WINDOW", 0)


class EvidenceError(RuntimeError):
    """Capture/evidence failure, not a product failure."""


class BlockedEnvironment(EvidenceError):
    """Preflight prerequisites are missing; no product failure inferred."""


class EvidenceTimeout(EvidenceError):
    """Finite capture/preflight deadline exceeded."""


class AbortCampaign(BaseException):
    """No canonical retry after a capture timeout or unconfirmed recorder shutdown."""


class LeaseState:
    def __init__(self, owner, metadata):
        self.owner, self.metadata = owner, metadata
        self.quarantined = False

    def track(self, recorder):
        self.metadata["owned_remote_recording"] = recorder.remote
        self.metadata["owned_remote_pidfile"] = recorder.remote_pidfile
        write_json(self.owner, self.metadata)

    def quarantine(self):
        self.quarantined = True
        self.metadata["state"] = "QUARANTINED_STOP_UNCONFIRMED"
        write_json(self.owner, self.metadata)


@contextlib.contextmanager
def device_lease(root: Path | None = None):
    """Opt-in adapter's single local device writer; never waits/stale-steals."""
    root = root or Path(tempfile.gettempdir())
    slot = root / "nexa-audit-emulator-5554.lease"
    token = uuid.uuid4().hex
    try:
        slot.mkdir()
    except FileExistsError as error:
        raise BlockedEnvironment(
            "device lease exists (active or stale); refusing immediately; "
            "inspect owner.json and confirm the old owner and recorder stopped before manual cleanup"
        ) from error
    owner = slot / "owner.json"
    state = LeaseState(owner, {"token": token, "pid": os.getpid(), "host": socket.gethostname(),
                              "created_utc": datetime.now(timezone.utc).isoformat(), "serial": SERIAL})
    try:
        write_json(owner, state.metadata)
        yield state
    finally:
        # A missing or changed token is not ours to remove; fail closed.
        try:
            if not state.quarantined and json.loads(owner.read_text(encoding="utf-8")).get("token") == token:
                owner.unlink()
                slot.rmdir()
        except (OSError, json.JSONDecodeError):
            pass


def write_json(path: Path, payload: dict):
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_suffix(path.suffix + ".tmp")
    tmp.write_text(json.dumps(payload, indent=2, ensure_ascii=False), encoding="utf-8")
    tmp.replace(path)


def sha256(path: Path) -> str:
    with path.open("rb") as f:
        digest = hashlib.sha256()
        for block in iter(lambda: f.read(1024 * 1024), b""):
            digest.update(block)
    return digest.hexdigest()


def source_head(repo: Path, expected: str) -> str:
    if not re.fullmatch(r"[a-fA-F0-9]{40}", expected):
        raise EvidenceError("expected-head must be an exact 40-character Git SHA")
    p = subprocess.run(["git", "-C", str(repo), "rev-parse", "HEAD"],
                       capture_output=True, text=True, check=True, timeout=15)
    head = p.stdout.strip()
    if head.lower() != expected.lower():
        raise EvidenceError("repository HEAD does not match expected baseline")
    for opts in ([], ["--cached"]):
        p = subprocess.run(["git", "-C", str(repo), "diff", *opts, "--quiet"],
                           capture_output=True, timeout=30)
        if p.returncode:
            raise EvidenceError("refusing dirty tracked source; pin the actual checkout")
    return head


def safe_filename(case_id: str, stage: str, category: str, cls: str,
                  obj: str, function: str, attempt: int) -> str:
    if not re.fullmatch(r"\d{3}", case_id or "") or not 1 <= int(case_id) <= 30:
        raise EvidenceError("case ID must be 001–030")
    if category not in ("Frontend", "Backend"):
        raise EvidenceError("category must be Frontend or Backend")
    if stage not in ("before", "after", "baseline"):
        raise EvidenceError("invalid capture stage")
    if not all(SAFE_LABEL_RE.fullmatch(s) for s in (cls, obj, function)):
        raise EvidenceError("use safe ASCII class/object/function identifiers")
    if attempt < 1:
        raise EvidenceError("invalid attempt number")
    stage_label = {"before": "Issue", "after": "Solution", "baseline": "Baseline"}[stage]
    return f"{case_id}_{stage_label}_{category}_{cls}_{obj}_{function}_{stage.upper()}_API36_Attempt{attempt:02d}.mp4"


def adb_run(*args: str, timeout: float = 20) -> subprocess.CompletedProcess:
    try:
        p = subprocess.run(["adb", "-s", SERIAL, *args], capture_output=True,
                           timeout=timeout, creationflags=CREATE_NO_WINDOW)
    except subprocess.TimeoutExpired as e:
        raise EvidenceTimeout("adb operation timed out") from e
    except OSError as e:
        raise BlockedEnvironment("adb unavailable") from e
    if p.returncode != 0:
        raise EvidenceError(f"adb operation failed ({p.returncode})")
    return p


def text_out(*args, **kwargs) -> str:
    return adb_run(*args, **kwargs).stdout.decode("utf-8", "replace").strip()


def require_target(expected_avd: str):
    if expected_avd != AVD:
        raise EvidenceError("refusing a different AVD")
    if not shutil.which("adb"):
        raise BlockedEnvironment("adb unavailable; no Android test executed")
    if not shutil.which("ffprobe"):
        raise BlockedEnvironment("ffprobe on PATH is required to inspect real MP4s")
    if text_out("get-state") != "device":
        raise BlockedEnvironment(f"{SERIAL} is not online")
    if text_out("shell", "getprop", "sys.boot_completed") != "1":
        raise BlockedEnvironment("device has not completed boot")
    if text_out("shell", "getprop", "ro.build.version.sdk") != "36":
        raise BlockedEnvironment("only API 36 is authorized")
    names = [s.strip() for s in text_out("emu", "avd", "name").splitlines()
             if s.strip() and s.strip() != "OK"]
    if names != [expected_avd]:
        raise BlockedEnvironment("AVD identity mismatch; no broader device scope allowed")
    if not text_out("shell", "command", "-v", "screenrecord").endswith("/screenrecord"):
        raise BlockedEnvironment("screenrecord unavailable on the selected AVD")


def foreground_package(dump: str) -> str | None:
    found = FOREGROUND_RE.findall(dump)
    # Multiple distinct resumed packages are ambiguous: fail closed.
    return found[0] if found and len(set(found)) == 1 else None


def action_kind(args) -> str | None:
    args = [str(x) for x in args]
    if len(args) < 2 or args[0] != "shell":
        return None
    cmd = args[1:]
    if cmd[0] == "input":
        # Only generic names written: never record passwords/text from argv.
        return "input:" + (cmd[1] if len(cmd) > 1 and cmd[1] in
                           {"tap", "swipe", "keyevent", "text", "motionevent"} else "other")
    if cmd[:2] in (["am", "start"], ["am", "force-stop"], ["am", "kill"], ["am", "broadcast"]):
        return ":".join(cmd[:2])
    if cmd[:2] == ["cmd", "statusbar"] and len(cmd) > 2 and cmd[2] in {"expand-notifications", "collapse"}:
        return "statusbar:" + cmd[2]
    if cmd[:2] in (["svc", "wifi"], ["svc", "data"]):
        return ":".join(cmd[:2])
    if cmd[:2] in (["pm", "grant"], ["pm", "revoke"]):
        return ":".join(cmd[:2])
    if cmd[:2] in (["cmd", "uimode"], ["cmd", "locale"]) and len(cmd) >= 4:
        return ":".join(cmd[:2])
    if cmd[:2] == ["settings", "put"] and len(cmd) >= 4:
        # Captures visible display or network settings changes; no values logged.
        return "settings:put"
    return None


class Pacer:
    def __init__(self, ensure_live, foreground, *, clock=time.monotonic,
                 sleep=time.sleep, hold=HOLD_SECONDS):
        if hold < HOLD_SECONDS:
            raise EvidenceError("observable action hold must be >=3 seconds")
        self.ensure_live, self.foreground = ensure_live, foreground
        self.clock, self.sleep, self.hold = clock, sleep, hold
        self.start = clock()
        self.events = []
        self.inside = False

    def execute(self, args, fn):
        kind = action_kind(args)
        if not kind or self.inside:
            return fn()
        self.inside = True
        started = self.clock()
        success = False
        try:
            self.ensure_live()
            result = fn()
            success = True
            return result
        finally:
            try:
                # Sleep from command completion, not dispatch time. No product
                # code, no polling deadline/value modification.
                completed = self.clock()
                self.sleep(self.hold)
                held = self.clock() - completed
                self.ensure_live()
                resumed = self.foreground()
                ended = self.clock()
                self.events.append({
                    "kind": kind, "command_success": success,
                    "start_s": round(started - self.start, 3),
                    "completion_s": round(completed - self.start, 3),
                    "held_s": round(held, 3),
                    "checkpoint_s": round(ended - self.start, 3),
                    "foreground_package": resumed,
                })
                if held + 1e-6 < HOLD_SECONDS:
                    raise EvidenceError("action hold shorter than required")
            finally:
                self.inside = False


@contextlib.contextmanager
def pace_existing_helpers(context, pacer: Pacer):
    """Intercept only supported existing wrappers, restore even on exceptions."""
    _, adb_ui, patch_window = context["helpers"]
    stable_adb = context["adb"]
    original_device_adb = adb_ui.adb
    original_patch_adb = patch_window.adb
    original_command = stable_adb.command

    def device_adb(serial, *args, **kwargs):
        if serial != SERIAL:
            raise EvidenceError("unexpected adb target")
        return pacer.execute(args, lambda: original_device_adb(serial, *args, **kwargs))

    def patch_adb(*args, **kwargs):
        if action_kind(args):
            kwargs["check_result"] = True
        return pacer.execute(args, lambda: original_patch_adb(*args, **kwargs))

    def command(*args, **kwargs):
        if action_kind(args):
            kwargs["check"] = True
        return pacer.execute(args, lambda: original_command(*args, **kwargs))

    adb_ui.adb, patch_window.adb, stable_adb.command = device_adb, patch_adb, command
    try:
        yield
    finally:
        adb_ui.adb, patch_window.adb, stable_adb.command = (
            original_device_adb, original_patch_adb, original_command
        )


def validate_raw_video_metadata(meta: dict) -> float:
    streams = [s for s in meta.get("streams", []) if s.get("codec_type") == "video"]
    if not streams or not any(int(s.get("width") or 0) >= 64 and
                              int(s.get("height") or 0) >= 64 for s in streams):
        raise EvidenceError("recording has no usable video stream")
    try:
        stream = streams[0]
        duration = float(stream.get("duration"))
        if int(stream.get("nb_read_frames", 0)) < 1:
            raise EvidenceError("no decoded video frames")
    except (TypeError, ValueError) as e:
        raise EvidenceError("video duration missing") from e
    if not math.isfinite(duration) or duration <= 0:
        raise EvidenceError("invalid video duration")
    return duration


def validate_video_metadata(meta: dict, events: list[dict]) -> float:
    duration = validate_raw_video_metadata(meta)
    if not events or not any(e.get("foreground_package") == PACKAGE for e in events):
        raise EvidenceError("no observed NexaChat foreground checkpoint; reject Device Details-only evidence")
    for event in events:
        if not event.get("command_success"):
            raise EvidenceError("an observable action command failed")
        if event.get("held_s", 0) < HOLD_SECONDS:
            raise EvidenceError("action hold below 3 seconds")
    minimum = len(events) * HOLD_SECONDS
    last = max(float(e["checkpoint_s"]) for e in events)
    # Recording starts before Pacer clock and ends after the final checkpoint;
    # accept <=1.5 s metadata/startup rounding but never < summed holds.
    if duration + 1e-6 < minimum or duration + 1.5 < last:
        raise EvidenceError("recording too short for captured action timeline")
    return duration


class ScreenRecording:
    """One actual adb screenrecord, stopped via its exact owned remote PID."""
    def __init__(self, dest: Path):
        self.dest = dest
        self.partial = dest.with_name(dest.stem + ".unverified.mp4")
        tag = uuid.uuid4().hex
        # Shell-owned storage is available before shared emulated storage mounts.
        # /sdcard/Download can be absent on a freshly booted disposable AVD.
        self.remote = "/data/local/tmp/nexa-audit-" + tag + ".mp4"
        self.remote_pidfile = "/data/local/tmp/nexa-audit-" + tag + ".pid"
        self.process = None
        self.pid = None
        self.error_stream = None
        self.remote_cleaned = False

    def _owned(self) -> bool:
        if not self.pid:
            return False
        try:
            cmdline = adb_run("shell", "cat", f"/proc/{self.pid}/cmdline", timeout=3).stdout
        except EvidenceError:
            return False
        return b"screenrecord\x00" in cmdline and self.remote.encode() in cmdline

    def start(self):
        self.dest.parent.mkdir(parents=True, exist_ok=True)
        if self.dest.exists() or self.partial.exists():
            raise EvidenceError("refusing to overwrite an earlier recording")
        # Fail before starting a recorder if shell-owned storage is not ready.
        adb_run("shell", "test", "-w", "/data/local/tmp", timeout=5)
        # All remote tokens generated here, not supplied by operator.
        remote_cmd = (
            f"screenrecord --time-limit {MAX_RECORD_SECONDS} --bit-rate 4000000 "
            f"{self.remote} & child=$!; echo \"$child\" > {self.remote_pidfile}; wait \"$child\""
        )
        self.error_stream = self.dest.with_suffix(".screenrecord.stderr.txt").open("wb")
        self.process = subprocess.Popen(
            ["adb", "-s", SERIAL, "shell", remote_cmd],
            stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=self.error_stream,
            creationflags=CREATE_NO_WINDOW,
        )
        try:
            deadline = time.monotonic() + 10
            while time.monotonic() < deadline:
                if self.process.poll() is not None:
                    raise EvidenceError("screenrecord terminated during startup")
                try:
                    pid = text_out("shell", "cat", self.remote_pidfile, timeout=3)
                except EvidenceError:
                    pid = ""
                if pid.isdigit() and int(pid) > 1:
                    self.pid = pid
                    if self._owned():
                        time.sleep(1)
                        self.ensure_live()
                        return
                time.sleep(0.2)
            raise EvidenceTimeout("could not verify owned on-device screenrecord process")
        except BaseException:
            self.close_process()
            raise

    def ensure_live(self):
        if self.process is None or self.process.poll() is not None or not self._owned():
            raise EvidenceTimeout("screenrecord ended early; split the real case into shorter recorded checkpoints")

    def foreground(self):
        return foreground_package(text_out("shell", "dumpsys", "activity", "activities"))

    def close_process(self):
        """Never use pkill/killall or affect a different device/recorder."""
        graceful = False
        try:
            if self.process is not None and self.process.poll() is None:
                if self._owned():
                    try:
                        adb_run("shell", "kill", "-INT", self.pid, timeout=5)
                        graceful = True
                    except EvidenceError:
                        pass
                try:
                    self.process.wait(timeout=15)
                except subprocess.TimeoutExpired:
                    graceful = False
                    self.process.terminate()  # local adb wrapper only
                    try:
                        self.process.wait(timeout=5)
                    except subprocess.TimeoutExpired:
                        self.process.kill()
                        try:
                            self.process.wait(timeout=5)
                        except subprocess.TimeoutExpired as error:
                            raise EvidenceTimeout("owned adb screenrecord process did not stop") from error
            return graceful
        finally:
            if self.error_stream is not None:
                self.error_stream.close()
                self.error_stream = None

    def cleanup_remote(self) -> bool:
        """Return false (quarantine) unless remote recorder exit can be proven."""
        if self.remote_cleaned or self.process is None:
            return True
        if self.process.poll() is None:
            return False
        try:
            # Never signal a guessed PID. The pidfile was generated by this invocation.
            pid = self.pid or text_out("shell", "cat", self.remote_pidfile, timeout=3)
            if not pid.isdigit() or int(pid) <= 1:
                return False
            # A reused or active PID is conservatively treated as unresolved.
            if text_out("shell", f"if [ -d /proc/{pid} ]; then echo ACTIVE; else echo STOPPED; fi",
                        timeout=3) != "STOPPED":
                return False
            adb_run("shell", "rm", "-f", self.remote, self.remote_pidfile, timeout=5)
        except EvidenceError:
            return False
        self.remote_cleaned = True
        return True

    def finish(self, events: list[dict]) -> dict:
        return self._finish(events, diagnostic=False)

    def finish_diagnostic(self) -> dict:
        """Raw unpaced footage; never allow it to satisfy the visible-hold gate."""
        return self._finish([], diagnostic=True)

    def _finish(self, events: list[dict], *, diagnostic: bool) -> dict:
        was_live = self.process is not None and self.process.poll() is None and self._owned()
        stopped_cleanly = self.close_process()
        if not was_live or not stopped_cleanly:
            raise EvidenceTimeout("recording exhausted or failed graceful stop; no verified video")
        # Leave remote file until independent stop/cleanup confirmation in caller's finally.
        try:
            adb_run("pull", self.remote, str(self.partial), timeout=60)
            if not self.partial.is_file() or self.partial.stat().st_size < 1024:
                raise EvidenceError("empty/missing recording")
            p = subprocess.run(
                ["ffprobe", "-v", "error", "-count_frames", "-select_streams", "v:0", "-show_streams", "-show_format", "-of",
                 "json", str(self.partial)], capture_output=True, text=True, timeout=30,
                creationflags=CREATE_NO_WINDOW, check=False,
            )
            if p.returncode or p.stderr.strip():
                raise EvidenceError("ffprobe rejected recording")
            try:
                meta = json.loads(p.stdout)
            except json.JSONDecodeError as e:
                raise EvidenceError("ffprobe returned invalid metadata") from e
            duration = (validate_raw_video_metadata(meta) if diagnostic
                        else validate_video_metadata(meta, events))
            if not self.cleanup_remote():
                raise EvidenceTimeout("remote recorder exit or cleanup unconfirmed")
            self.partial.replace(self.dest)
            return {"status": "DIAGNOSTIC_ONLY" if diagnostic else "READY_FOR_VISUAL_REVIEW",
                    "file": self.dest.name,
                    "sha256": sha256(self.dest), "duration_s": duration,
                    "event_count": len(events)}
        except subprocess.TimeoutExpired as error:
            raise EvidenceTimeout("ffprobe timed out while reading video frames") from error


def reviewed_before(manifest_path: Path, identity: dict) -> dict:
    try:
        manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as e:
        raise EvidenceError("before manifest unavailable") from e
    if manifest.get("identity") != identity or manifest.get("stage") != "before":
        raise EvidenceError("before manifest identity/row differs")
    if manifest.get("capture_gate") != "READY_FOR_VISUAL_REVIEW":
        raise EvidenceError("before recording was not complete")
    if manifest.get("row_status") not in {"FAIL_PRODUCT", "FAIL_HARNESS_OR_ENVIRONMENT"}:
        raise EvidenceError("no failure on before case; do not advertise a solution")
    for capture in manifest.get("attempts", []):
        if capture.get("status") != "READY_FOR_VISUAL_REVIEW":
            raise EvidenceError("before attempt recording did not pass evidence gate")
        recording = (manifest_path.parent / capture["relative_path"]).resolve()
        if manifest_path.parent.resolve() not in recording.parents:
            raise EvidenceError("recording path escapes before evidence directory")
        if not recording.is_file() or sha256(recording) != capture.get("sha256"):
            raise EvidenceError("before recording is missing or changed")
    if not manifest.get("attempts"):
        raise EvidenceError("before has no actual attempts")
    return manifest


def require_local_scope(base_url: str, avd: str):
    parsed = urlsplit(base_url)
    if (parsed.scheme not in {"http", "https"} or
        parsed.hostname not in {"127.0.0.1", "localhost"} or parsed.username or
        parsed.password or parsed.query or parsed.fragment):
        raise EvidenceError("use only the existing local disposable backend")
    if avd != AVD:
        raise EvidenceError("refusing a different AVD")


def parser():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--repo", type=Path, required=True)
    p.add_argument("--expected-head", required=True)
    p.add_argument("--apk", type=Path, required=True)
    p.add_argument("--expected-apk-sha256", required=True)
    p.add_argument("--evidence-dir", type=Path, required=True)
    p.add_argument("--row", required=True, help="exact one stable-journeys row")
    p.add_argument("--base-url", default="http://127.0.0.1:18093")
    p.add_argument("--avd", choices=(AVD,), default=AVD)
    p.add_argument("--case-id", required=True)
    p.add_argument("--stage", choices=("before", "after", "baseline"), required=True)
    p.add_argument("--category", choices=("Frontend", "Backend"), required=True)
    p.add_argument("--class-name", required=True)
    p.add_argument("--object-name", required=True)
    p.add_argument("--function-name", required=True)
    p.add_argument("--before-manifest", type=Path)
    p.add_argument("--before-reviewed", action="store_true", help="operator attestation: independent reviewer accepted baseline failure evidence")
    p.add_argument("--reset-app-data", action="store_true")
    p.add_argument("--unpaced-timing-diagnostic", action="store_true",
                   help="record an explicitly allowlisted canonical row without audit per-action or semantic holds; never visual acceptance")
    p.add_argument("--wall-seconds", type=int, default=900,
                   help="whole worker wall deadline, 30–1800 seconds; default 900")
    p.add_argument("--worker", action="store_true", help=argparse.SUPPRESS)
    return p


def capture_unpaced(sj, row, context, recorder, capture, attempt_dir, policy="UNPACED_TIMING_DIAGNOSTIC_ONLY"):
    """Call the original row exactly once; keep capture errors distinct."""
    started = time.monotonic()
    primary_error = None
    try:
        return sj.run_registered_row(row, context)
    except BaseException as error:
        primary_error = error
        capture["runner_error_type"] = type(error).__name__
        raise
    finally:
        elapsed = round(time.monotonic() - started, 3)
        try:
            capture.update(recorder.finish_diagnostic())
        except EvidenceError as error:
            capture["status"] = "FAIL"
            capture["capture_error_type"] = type(error).__name__
            capture["capture_error"] = str(error)
            capture["termination_tag"] = ("TIMEOUT" if isinstance(error, EvidenceTimeout) else "FAIL_HARNESS")
            if primary_error is None:
                raise
        finally:
            write_json(attempt_dir / "action-evidence.json", {
                "events": [], "hold_seconds": None,
                "canonical_elapsed_s": elapsed,
                "policy": policy,
                "capture": capture
            })


def validate_fixture_scope(args):
    identity = (args.case_id, args.row, args.category, args.class_name,
                args.object_name, args.function_name)
    login = ("013", "auth-login", "Frontend", "Auth", "Login", "fillLoginField")
    chat = ("014", "chat-send-receive", "Frontend", "Chat", "MessageRepository", "retry")
    timing = args.unpaced_timing_diagnostic
    if ((identity != login and not (identity == chat and timing)) or
            args.stage != "baseline" or not args.reset_app_data or
            args.base_url != "http://127.0.0.1:8080" or
            os.environ.get("NEXACHAT_UI_ONE_ATTEMPT") != "1"):
        raise EvidenceError("restricted to a fresh allowlisted seeded login/chat BASELINE; no fix or retry")
    if timing and (os.environ.get("GITHUB_ACTIONS") != "true" or
                   os.environ.get("RUNNER_ENVIRONMENT") != "github-hosted"):
        raise EvidenceError("unpaced timing diagnostic restricted to the disposable hosted fixture")
    return ("UNPACED_FUNCTIONAL_DIAGNOSTIC_ONLY" if identity == chat else
            "UNPACED_TIMING_DIAGNOSTIC_ONLY" if timing else "PACED_SEMANTIC_BASELINE")


def execute(args) -> int:
    policy = validate_fixture_scope(args)
    timing = args.unpaced_timing_diagnostic
    capture_target = "DIAGNOSTIC_ONLY" if timing else "READY_FOR_VISUAL_REVIEW"
    identity = {
        "case_id": args.case_id, "category": args.category, "class": args.class_name,
        "object": args.object_name, "function": args.function_name, "row": args.row,
    }
    safe_filename(args.case_id, args.stage, args.category, args.class_name,
                  args.object_name, args.function_name, 1)
    require_local_scope(args.base_url, args.avd)
    repo, apk, evidence = args.repo.resolve(), args.apk.resolve(), args.evidence_dir.resolve()
    if evidence == repo or repo in evidence.parents:
        raise EvidenceError("write evidence outside repository")
    if evidence.exists():
        raise EvidenceError("use a new evidence directory for each case/stage")
    before = None
    if args.stage == "after":
        if not args.before_manifest or not args.before_reviewed:
            raise EvidenceError("after requires original before-manifest + independent review attestation")
        before = reviewed_before(args.before_manifest.resolve(), identity)
    evidence.mkdir(parents=True, exist_ok=False)
    manifest_path = evidence / "case-manifest.json"
    attempts = []
    manifest = {"identity": identity, "stage": args.stage, "status": "NOT_RUN",
                "capture_gate": "FAIL", "attempts": attempts,
                "capture_policy": policy,
                "review_note": ("No added action/semantic holds; diagnostic only; cannot satisfy visual acceptance."
                                if timing else "No visual acceptance implied; only READY_FOR_VISUAL_REVIEW indicates a completed technical capture gate.")}
    write_json(manifest_path, manifest)
    lease = contextlib.ExitStack()
    try:
        head = source_head(repo, args.expected_head)
        if not apk.is_file() or sha256(apk) != args.expected_apk_sha256.lower():
            raise EvidenceError("APK missing or SHA-256 differs from expected build")
        manifest.update({"git_head": head, "apk_sha256": sha256(apk),
                         "base_url": args.base_url, "serial": SERIAL, "avd": args.avd,
                         "started_utc": datetime.now(timezone.utc).isoformat()})
        if before:
            manifest["before_manifest_sha256"] = sha256(args.before_manifest.resolve())
            manifest["before_reviewer_attestation"] = True
            if before.get("base_url") != args.base_url or before.get("avd") != args.avd or before.get("serial") != SERIAL:
                raise EvidenceError("before/after device or local backend differs")
            if before.get("git_head") == head:
                raise EvidenceError("after must identify a changed source commit; rerun same SHA as baseline")
        lease_state = lease.enter_context(device_lease())
        require_target(args.avd)
        device_dir = repo / "tools" / "e2e" / "device"
        sys.path.insert(0, str(device_dir))
        sj = importlib.import_module("stable_journeys")
        if Path(sj.__file__).resolve().parent != device_dir.resolve():
            raise EvidenceError("loaded journey module outside pinned checkout")
        # Keep the existing guards; do not accept arbitrary injected runner names.
        selected = sj.select_rows(args.row)
        if len(selected) != 1 or selected[0].id != args.row:
            raise EvidenceError("drive exactly one stable-journeys row per case")
        sj.validate_serial(SERIAL)
        sj.validate_base_url(args.base_url, selected, False)

        def run_row(row, context):
            number = int(context["attempt"])
            name = safe_filename(args.case_id, args.stage, args.category, args.class_name,
                                 args.object_name, args.function_name, number)
            if timing:
                name = name.removesuffix(".mp4") + "_" + policy + ".mp4"
            attempt_dir = Path(context["row_dir"])
            clip = attempt_dir / name
            recorder = ScreenRecording(clip)
            capture = {"attempt": number, "status": "FAIL", "relative_path": str(clip.relative_to(evidence))}
            attempts.append(capture)
            pacer = None
            try:
                lease_state.track(recorder)
                recorder.start()
                if timing:
                    # No Pacer or semantic observer; retain native waits.
                    return capture_unpaced(sj, row, context, recorder, capture, attempt_dir, policy)
                pacer = Pacer(recorder.ensure_live, recorder.foreground)
                try:
                    with pace_existing_helpers(context, pacer), fixture013_semantics.observe_auth_journey(sj, context, pacer):
                        result = sj.run_registered_row(row, context)
                        fixture013_semantics.require_complete(pacer.events)
                        return result
                except Exception as error:
                    capture["runner_error_type"] = type(error).__name__
                    raise
                finally:
                    try:
                        capture.update(recorder.finish(pacer.events))
                    finally:
                        write_json(attempt_dir / "action-evidence.json", {
                            "events": pacer.events, "hold_seconds": HOLD_SECONDS, "capture": capture
                        })
            except EvidenceError as error:
                capture["status"] = "FAIL"
                capture["reason"] = str(error)
                capture["termination_tag"] = "TIMEOUT" if isinstance(error, EvidenceTimeout) else (
                    "BLOCKED_ENVIRONMENT" if isinstance(error, BlockedEnvironment) else "FAIL_HARNESS"
                )
                if isinstance(error, EvidenceTimeout):
                    raise AbortCampaign(capture["reason"]) from error
                raise sj.HarnessError("video evidence gate: " + str(error)) from error
            except KeyboardInterrupt:
                capture["status"] = "FAIL"
                capture["termination_tag"] = "INTERRUPTED"
                raise
            finally:
                # Cleanup also runs after startup failure, cancellation and lost USB.
                # Unknown remote stop is never followed by a second attempt.
                stopped = False
                try:
                    recorder.close_process()
                    stopped = recorder.cleanup_remote()
                finally:
                    if not stopped:
                        capture["status"] = "FAIL"
                        capture["termination_tag"] = "TIMEOUT"
                        capture["reason"] = "remote recorder stop/cleanup unconfirmed; lease quarantined"
                        lease_state.quarantine()
                    write_json(manifest_path, manifest)
                    if not stopped:
                        raise AbortCampaign(capture["reason"])

        summary = sj.run_campaign(
            selected, base_url=args.base_url, serial=SERIAL, apk=apk,
            evidence_dir=evidence, reset_app_data=args.reset_app_data, runner=run_row,
        )
        rows = summary.get("rows", [])
        manifest["run_id"] = summary.get("run_id")
        manifest["row_status"] = rows[0].get("status") if rows else summary.get("status", "NOT_RUN")
        manifest["status"] = summary.get("status", "NOT_RUN")
        if attempts and all(x["status"] == capture_target for x in attempts):
            manifest["capture_gate"] = capture_target
        else:
            manifest["status"] = "FAIL_HARNESS_OR_ENVIRONMENT"
        if manifest["capture_gate"] != capture_target:
            tags = {a.get("termination_tag") for a in attempts}
            if "TIMEOUT" in tags:
                manifest["termination_tag"] = "TIMEOUT"
            elif "BLOCKED_ENVIRONMENT" in tags or not attempts:
                manifest["termination_tag"] = "BLOCKED_ENVIRONMENT"
            else:
                manifest["termination_tag"] = "FAIL_HARNESS"
        else:
            manifest["termination_tag"] = (
                ("TIMING_DIAGNOSTIC_ASSERTIONS_PASS" if timing else "ASSERTIONS_PASS_PENDING_VISUAL_REVIEW")
                if manifest["status"] == "PASS" else manifest["status"]
            )
        if args.stage == "before" and manifest.get("row_status") == "PASS":
            manifest["review_note"] = "No failure observed on this run; not authorization for a fix."
        # Canonical status is a machine assertion, not visual acceptance.
        print("Canonical assertion status: " + str(manifest.get("row_status")) + " (not visual approval)")
    except (EvidenceError, OSError, subprocess.CalledProcessError, subprocess.TimeoutExpired) as error:
        manifest["status"] = "FAIL_HARNESS_OR_ENVIRONMENT"
        manifest["reason"] = str(error)
        manifest["termination_tag"] = (
            "TIMEOUT" if isinstance(error, (EvidenceTimeout, subprocess.TimeoutExpired)) else
            "BLOCKED_ENVIRONMENT" if isinstance(error, BlockedEnvironment) else "FAIL_HARNESS"
        )
    except KeyboardInterrupt:
        manifest["status"] = "FAIL_HARNESS_OR_ENVIRONMENT"
        manifest["termination_tag"] = "INTERRUPTED"
        manifest["capture_gate"] = "FAIL"
    except AbortCampaign as error:
        manifest["status"] = "FAIL_HARNESS_OR_ENVIRONMENT"
        manifest["termination_tag"] = "TIMEOUT"
        manifest["capture_gate"] = "FAIL"
        manifest["reason"] = str(error)
    except Exception as error:
        manifest["status"] = "FAIL_HARNESS_OR_ENVIRONMENT"
        manifest["termination_tag"] = "FAIL_HARNESS"
        manifest["reason"] = type(error).__name__
    finally:
        lease.close()
        manifest["completed_utc"] = datetime.now(timezone.utc).isoformat()
        write_json(manifest_path, manifest)
    print(f"TERMINATION_TAG={manifest.get('termination_tag', 'FAIL_HARNESS')}")
    visual = ("DIAGNOSTIC_ONLY" if timing else
              "PENDING_REVIEW" if manifest["capture_gate"] == "READY_FOR_VISUAL_REVIEW" else "NOT_AVAILABLE")
    print(f"Evidence gate: {manifest['capture_gate']}; visual acceptance={visual}")
    print(f"Manifest: {manifest_path}")
    if manifest.get("termination_tag") == "INTERRUPTED":
        return 130
    return 0 if manifest["capture_gate"] == capture_target and manifest["status"] == "PASS" else 1


def supervise_worker(args, argv):
    """Bound the canonical harness too; kill only this invocation's host worker."""
    if not 30 <= args.wall_seconds <= 1800:
        raise EvidenceError("wall-seconds must be in 30–1800")
    evidence = args.evidence_dir.resolve()
    existed = evidence.exists()
    options = (
        {"creationflags": getattr(subprocess, "CREATE_NEW_PROCESS_GROUP", 0)}
        if os.name == "nt" else {"start_new_session": True}
    )
    try:
        env = dict(os.environ)
        env["NEXA_AUDIT_INTERNAL_WORKER"] = "1"
        worker = subprocess.Popen([sys.executable, str(Path(__file__).resolve()), *argv, "--worker"],
                                  env=env, **options)
    except OSError:
        print("TERMINATION_TAG=BLOCKED_ENVIRONMENT: could not start owned worker", file=sys.stderr)
        return 2
    tag = None
    try:
        code = worker.wait(timeout=args.wall_seconds)
        manifest_path = evidence / "case-manifest.json"
        observed = {}
        if not existed:
            with contextlib.suppress(OSError, json.JSONDecodeError):
                observed = json.loads(manifest_path.read_text(encoding="utf-8"))
        if code not in (0, 1, 2, 130):
            print("TERMINATION_TAG=INTERRUPTED" if code < 0 else "TERMINATION_TAG=FAIL_HARNESS", file=sys.stderr)
            print("Worker stopped unexpectedly; verify device lease and restore state before reuse.", file=sys.stderr)
            return 130 if code < 0 else 2
        expected_tag = ("TIMING_DIAGNOSTIC_ASSERTIONS_PASS" if args.unpaced_timing_diagnostic
                        else "ASSERTIONS_PASS_PENDING_VISUAL_REVIEW")
        expected_gate = "DIAGNOSTIC_ONLY" if args.unpaced_timing_diagnostic else "READY_FOR_VISUAL_REVIEW"
        if code == 0 and (
            observed.get("termination_tag") != expected_tag or
            observed.get("capture_gate") != expected_gate
        ):
            print("TERMINATION_TAG=FAIL_HARNESS: missing/invalid terminal manifest", file=sys.stderr)
            return 2
        if code != 0 and not observed.get("termination_tag"):
            print("TERMINATION_TAG=" + ("INTERRUPTED" if code == 130 else "FAIL_HARNESS") +
                  ": worker did not produce a terminal manifest", file=sys.stderr)
        return code
    except subprocess.TimeoutExpired:
        tag = "TIMEOUT"
    except KeyboardInterrupt:
        tag = "INTERRUPTED"
    finally:
        if tag:
            # Never kill an adb server, emulator, process tree or unrelated process.
            # A forced worker stop can leave remote recording/settings in-flight:
            # its lease stays on disk, and the operator must verify before reuse.
            try:
                if worker.poll() is None:
                    worker.terminate()
                    try:
                        worker.wait(timeout=5)
                    except subprocess.TimeoutExpired:
                        worker.kill()
                        try:
                            worker.wait(timeout=5)
                        except subprocess.TimeoutExpired:
                            pass
            finally:
                manifest_path = evidence / "case-manifest.json"
                if worker.poll() is not None and not existed and manifest_path.is_file():
                    try:
                        manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
                        manifest.update({
                            "status": "FAIL_HARNESS_OR_ENVIRONMENT", "capture_gate": "FAIL",
                            "termination_tag": tag, "supervisor_forced_stop": True,
                            "reason": "wall deadline or interruption; verify stale device lease and restore state before reuse",
                        })
                        write_json(manifest_path, manifest)
                    except (OSError, json.JSONDecodeError):
                        pass
                print("TERMINATION_TAG=" + tag, file=sys.stderr)
                print("Do not reuse device until the owned worker/recorder, device lease and settings are verified.",
                      file=sys.stderr)
    return 124 if tag == "TIMEOUT" else 130


if __name__ == "__main__":
    try:
        parsed = parser().parse_args()
        if parsed.worker and os.environ.get("NEXA_AUDIT_INTERNAL_WORKER") != "1":
            raise EvidenceError("--worker is internal; run the bounded supervisor normally")
        raise SystemExit(execute(parsed) if parsed.worker else supervise_worker(parsed, sys.argv[1:]))
    except EvidenceError as error:
        print("TERMINATION_TAG=FAIL_HARNESS: " + str(error), file=sys.stderr)
        raise SystemExit(2)

