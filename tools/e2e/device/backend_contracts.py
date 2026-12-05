#!/usr/bin/env python3
"""Bounded, fixture-only live backend checks. Not UI acceptance."""
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import time

ROOT = Path(__file__).resolve().parents[3]
BASE = "http://127.0.0.1:8080"
CASES = [
    ("p0", ["tools/e2e/p0/p0_live.py", "--base-url", BASE, "--ws-url",
            "ws://127.0.0.1:8080/ws", "--sync-count", "120", "--timeout", "15"],
     ("idempotency_dedup", "sync_page_1", "sync_page_2", "sync_page_3", "sync_invariants",
      "auth_missing_token", "auth_invalid_token"), 240),
    ("ai", ["tools/e2e/journeys/ai_privacy_e2e.py", "--base-url", BASE,
            "--only", "translate_refund_on_provider_failure,revoke_consent_mid_batch"],
     ("translate_refund_on_provider_failure", "revoke_consent_mid_batch"), 180),
]

def redact(text):
    text = re.sub(r'(?i)(bearer\s+)[^\s\x22\x27,}]+', r'\1[REDACTED]', text)
    text = re.sub(r'(?i)(["\x27]?(?:accessToken|refreshToken|password|authorization|otp|token|secret)["\x27]?\s*[:=]\s*)["\x27]?[^\s,"\x27}]+', r'\1[REDACTED]', text)
    text = re.sub(r'eyJ[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+', '[REDACTED_JWT]', text)
    return text

def main():
    if any(os.environ.get(k) != v for k, v in {
        "GITHUB_ACTIONS": "true", "RUNNER_OS": "Linux",
        "RUNNER_ENVIRONMENT": "github-hosted", "GITHUB_RUN_ATTEMPT": "1",
    }.items()):
        raise SystemExit("BLOCKED_NOT_OWNED_RUNNER")
    temp = Path(os.environ["RUNNER_TEMP"])
    out = temp / "nexa-fixture013"
    if not (temp / "nexa-fixture013-private" / "config.json").is_file():
        raise SystemExit("BLOCKED_NO_VERIFIED_FIXTURE")
    if "TERMINATION_TAG=FIXTURE_BACKEND_READY" not in (out / "startup.log").read_text():
        raise SystemExit("BLOCKED_FIXTURE_NOT_READY")
    result = []
    for name, argv, required, seconds in CASES:
        started = time.monotonic()
        # Separate isolated HOME/cache per suite: no tokens persisted to artifacts.
        with tempfile.TemporaryDirectory(dir=temp) as private:
            env = {"PATH": os.environ["PATH"], "HOME": private,
                   "TMPDIR": private, "PYTHONUNBUFFERED": "1", "LANG": "C.UTF-8"}
            try:
                proc = subprocess.run([sys.executable, *argv], cwd=ROOT, env=env,
                                      stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                      text=True, errors="replace", timeout=seconds)
                status, raw = proc.returncode, proc.stdout
            except subprocess.TimeoutExpired as error:
                status = 124
                raw = error.stdout or ""
                if isinstance(raw, bytes):
                    raw = raw.decode("utf-8", errors="replace")
        log = redact(raw)
        (out / f"{name}.log").write_text(log)
        # Exact required scenario PASS names; no default skip/NOT_RUN acceptance.
        observed = set(re.findall(r"(?m)^PASS\s+(\w+)\b", log))
        missing = sorted(set(required) - observed)
        skipped = [line for line in log.splitlines() if re.match(r"^(SKIP|NOT_RUN)\s", line)]
        failures = [line for line in log.splitlines() if re.match(r"^FAIL\s", line)]
        verdict = "SCOPED_CONTRACT_PASS" if status == 0 and not missing and not failures and not skipped else "INCOMPLETE_OR_FAILED"
        record = dict(suite=name, argv=argv, exit_code=status, elapsed_s=round(time.monotonic()-started, 3),
                      passed=sorted(observed), missing_required=missing, skipped=skipped, failures=failures, verdict=verdict, ui_acceptance="NOT_RUN")
        result.append(record)
        (out / "contract-summary.json").write_text(json.dumps(result, indent=2)+"\n")
        print(f"{name}: {verdict}; exit={status}, pass={len(observed)}, missing={missing}, skipped={len(skipped)}, failed={len(failures)}", flush=True)
    return int(any(x["verdict"] != "SCOPED_CONTRACT_PASS" for x in result))

if __name__ == "__main__":
    sys.exit(main())
