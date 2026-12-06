"""Run only the issue #430 cases against a verified, disposable GitHub runner fixture."""
from __future__ import annotations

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
AUTH_CASES = ("register", "login", "invalid-credentials-rest", "refresh", "logout", "logout-all", "password-change")
CASES = {
    "idempotency": (["tools/e2e/p0/p0_live.py", "--base-url", BASE, "--idempotency-only", "--timeout", "15"],
                    ("idempotency_dedup",), 120),
    "ai": (["tools/e2e/journeys/ai_privacy_e2e.py", "--base-url", BASE, "--only",
            "translate_refund_on_provider_failure,revoke_consent_mid_batch"],
           ("translate_refund_on_provider_failure", "revoke_consent_mid_batch"), 240),
    "admin": (["tools/e2e/journeys/admin_streak_e2e.py", "--base-url", BASE, "--disposable-fixture",
               "--only", "admin_alerts_and_rules,admin_builtin_rule_disable_restore"],
              ("admin_alerts_and_rules", "admin_builtin_rule_disable_restore"), 240),
    "auth": (["-m", "tools.e2e.device.live_contracts_430", "--auth-only"], AUTH_CASES, 360),
}


def classify(raw: str, status: int, required: tuple[str, ...]) -> dict:
    records = re.findall(r"(?m)^(PASS|FAIL|SKIP|NOT_RUN)\s+([\w-]+)\b", raw)
    passed = {name for kind, name in records if kind == "PASS"}
    nonpass = [(kind, name) for kind, name in records if kind != "PASS"]
    missing = sorted(set(required) - passed)
    return {"passed": sorted(passed), "missing_required": missing, "nonpass": nonpass,
            "exit_code": status,
            "verdict": "SCOPED_CONTRACT_PASS" if status == 0 and not missing and not nonpass else "INCOMPLETE_OR_FAILED"}


def fixture() -> Path:
    if any(os.environ.get(k) != v for k, v in {
        "GITHUB_ACTIONS": "true", "RUNNER_OS": "Linux", "RUNNER_ENVIRONMENT": "github-hosted",
    }.items()):
        raise SystemExit("BLOCKED_NOT_OWNED_RUNNER")
    temp = Path(os.environ["RUNNER_TEMP"])
    if not (temp / "nexa-contract-private" / "config.json").is_file():
        raise SystemExit("BLOCKED_NO_VERIFIED_FIXTURE")
    if (temp / "nexa-contract" / "startup.log").read_text().strip() != "FIXTURE_BACKEND_READY":
        raise SystemExit("BLOCKED_FIXTURE_NOT_READY")
    return temp


def auth() -> int:
    from tools.e2e.device import stable_journeys as sj
    sys.path.insert(0, str(ROOT / "tools/e2e"))
    from e2e_common import Client
    scenarios, accounts = [], []
    client = sj.RecordingClient(Client(BASE))
    try:
        sj._auth_rest_lifecycle({}, client, scenarios, accounts)
        return 0
    except Exception as exc:
        print("FAIL auth_lifecycle: " + sj.sanitize_text(f"{type(exc).__name__}: {exc}"))
        return 1
    finally:
        for item in scenarios:
            if item.get("status") == "driven" and item.get("scenario") in AUTH_CASES:
                print("PASS " + item["scenario"])
        # Only endpoint/status/allowlisted error enums, never token/account payloads.
        trace = [{k: record[k] for k in ("method", "path", "status", "api_error_type")}
                 for record in client.records]
        (fixture() / "nexa-contract" / "auth-statuses.json").write_text(json.dumps(trace, indent=2) + "\n")


def main() -> int:
    temp = fixture()
    if sys.argv[1:] == ["--auth-only"] and os.environ.get("CONTRACT_LANE") == "auth":
        return auth()
    lane = os.environ["CONTRACT_LANE"]
    argv, required, seconds = CASES[lane]
    started = time.monotonic()
    with tempfile.TemporaryDirectory(dir=temp) as private:
        env = {"PATH": os.environ["PATH"], "HOME": private, "TMPDIR": private,
               "LANG": "C.UTF-8", "PYTHONUNBUFFERED": "1",
               "NO_PROXY": "127.0.0.1,localhost",
               **{k: os.environ[k] for k in ("GITHUB_ACTIONS", "RUNNER_OS", "RUNNER_ENVIRONMENT",
                                            "RUNNER_TEMP", "CONTRACT_LANE")}}
        try:
            proc = subprocess.run([sys.executable, *argv], cwd=ROOT, env=env,
                                  stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                  text=True, errors="replace", timeout=seconds)
            status, raw = proc.returncode, proc.stdout
        except subprocess.TimeoutExpired as exc:
            status, raw = 124, exc.stdout or ""
            if isinstance(raw, bytes):
                raw = raw.decode("utf-8", errors="replace")
    from tools.e2e.device.stable_journeys import sanitize_text
    result = classify(raw, status, required)
    result.update(lane=lane, elapsed_s=round(time.monotonic()-started, 3),
                  ui_acceptance="NOT_RUN", fixture="loopback, disposable, all external providers disabled")
    out = temp / "nexa-contract"
    # Reuse the existing redaction helper; only scenario verdict lines are persisted.
    lines = [sanitize_text(line)[:1000] for line in raw.splitlines()
             if re.match(r"^(PASS|FAIL|SKIP|NOT_RUN)\s", line)]
    (out / "contract.log").write_text("\n".join(lines) + "\n")
    (out / "contract-summary.json").write_text(json.dumps(result, indent=2) + "\n")
    print(json.dumps(result), flush=True)
    return int(result["verdict"] != "SCOPED_CONTRACT_PASS")


if __name__ == "__main__":
    sys.exit(main())
