"""Bind existing OTP/deletion journeys to the attested disposable Compose stack."""
import os
import re
import subprocess
from urllib.request import build_opener, ProxyHandler
import stable_journeys as sj

BASE = "http://127.0.0.1:18025"
ENV = {
    "NEXACHAT_MAIL_PROVIDER": "smtp", "MAIL_SMTP_HOST": "mailpit",
    "MAIL_SMTP_PORT": "1025", "MAIL_SMTP_USERNAME": "e2e-mailpit",
    "MAIL_SMTP_PASSWORD": "e2e-mailpit", "MAIL_FROM": "nexachat@example.test",
    "SPRING_MAIL_PROPERTIES_MAIL_SMTP_STARTTLS_ENABLE": "false",
    "SPRING_MAIL_PROPERTIES_MAIL_SMTP_STARTTLS_REQUIRED": "false",
}


def fixture_sql(statement):
    # The existing journey expires only a synthetic OTP or removes a synthetic
    # account's test password. Refuse all other SQL, even on the local database.
    allowed = (r"UPDATE email_otps SET expires_at = now\(\) - interval '5 minutes' "
               r"WHERE purpose = 'RESET_PASSWORD' AND email = 'sj-[a-f0-9]{12}@example\.test' AND consumed_at IS NULL",
               r"UPDATE users SET password_hash = NULL WHERE phone = '\+84993[0-9]{6}'")
    if not any(re.fullmatch(pattern, statement) for pattern in allowed):
        raise sj.HarnessError("refusing SQL outside dedicated mail journey")
    from fixture_db import attest_fixture_db
    db = attest_fixture_db(os.environ["NEXACHAT_E2E_DB_CONTAINER"], "nexachat")
    proc = subprocess.run(db.exec_args("psql", "-v", "ON_ERROR_STOP=1", "-At", "-U", "nexachat", "-d", "nexachat"),
                          input=statement + ";\n", text=True, capture_output=True,
                          env=db.environment, timeout=30, check=True)
    affected = re.fullmatch(r"UPDATE ([1-9][0-9]*)", proc.stdout.strip())
    if not affected or (statement.startswith("UPDATE users") and affected[1] != "1"):
        raise sj.HarnessError("expected matching synthetic fixture row(s) to change")
    return proc.stdout


class FixtureMail:
    def __init__(self):
        self.module = sj._import_mail_sink()

    def start(self):
        if (os.environ.get("GAP_MAIL_READY") != "1" or os.environ.get("GAP_MAIL_HTTP") != BASE
                or os.environ.get("RUNNER_ENVIRONMENT") != "github-hosted"):
            raise sj.CapabilityBlocked("isolated Compose Mailpit not attested")
        with build_opener(ProxyHandler({})).open(BASE + "/api/v1/messages", timeout=10) as response:
            if response.status != 200:
                raise sj.EnvironmentFailure("mail fixture not ready")
        if self.module._override_http_base is not None:
            raise sj.HarnessError("mail sink already bound")
        self.module._override_http_base = BASE
        try:
            self.clear()
        except Exception:
            self.stop()
            raise

    def stop(self):
        self.module._override_http_base = None

    def server_env(self):
        return dict(ENV)

    def clear(self):
        return self.module.clear()

    def wait_for_message(self, *args, **kwargs):
        return self.module.wait_for_message(*args, **kwargs)

    def extract_otp(self, message):
        return self.module.extract_otp(message)


def run_mail_row(row, context):
    if row.id not in {"otp-forgot-password", "account-deletion"}:
        raise sj.HarnessError("unexpected mail row")
    if context["base_url"] != "http://127.0.0.1:8080":
        raise sj.HarnessError("unexpected mail fixture API")
    mail = FixtureMail()

    def apply_env(env):
        if env != ENV:
            raise sj.HarnessError("mail configuration changed")
        from fixture_db import attest_fixture_db
        attest_fixture_db(os.environ["NEXACHAT_E2E_DB_CONTAINER"], "nexachat")
        return {"base_url": context["base_url"], "client": context["client"], "sql": fixture_sql}
    context["mail_sink"] = mail
    context["apply_server_env"] = apply_env
    try:
        return sj.run_registered_row(row, context)
    finally:
        context.pop("mail_sink", None)
        context.pop("apply_server_env", None)


def crash_attribution(lines):
    """Allowlist crash evidence only; never export exception messages or input text."""
    events = []
    event = None
    remaining = 0
    package = r"[A-Za-z_][A-Za-z0-9_]*(?:\.[A-Za-z_][A-Za-z0-9_]*)+(?::[A-Za-z0-9_]+)?"
    # Only qualified Java symbols; never include argument values, file paths,
    # exception messages or raw logs from the credential-sensitive lane.
    symbol = r"(?:java|javax|android|androidx|kotlin|kotlinx|com\.nexachat|com\.android|com\.google)\.[A-Za-z0-9_$]+(?:\.[A-Za-z0-9_$]+)*"
    for line in lines:
        anr = re.search(r"\bANR in (" + package + r")(?=\s|$)", line)
        if anr:
            event = {"kind": "ANR", "process": anr[1], "frames": []}
        elif "FATAL EXCEPTION" in line:
            event = {"kind": "FATAL_EXCEPTION", "process": None, "frames": []}
        elif event is not None and remaining > 0:
            remaining -= 1
            if event["kind"] == "FATAL_EXCEPTION":
                proc = re.search(r"\bProcess: (" + package + r"), PID: [0-9]+", line)
                if proc:
                    event["process"] = proc[1]
                # No exception/stack messages, only class and method names.
                exc = re.search(r"(?:^|:\s+)(" + symbol + r"(?:Exception|Error))(?=[:\s]|$)", line)
                if exc and "exception_class" not in event:
                    event["exception_class"] = exc[1]
                frame = re.search(r"\bat (" + symbol + r")\(", line)
                if frame and len(event["frames"]) < 12:
                    event["frames"].append(frame[1])
            continue
        else:
            continue
        events.append(event)
        remaining = 40
    return events


def write_crash_attribution(run_root):
    """Preserve attribution from the existing gate without changing its verdict."""
    for raw in run_root.rglob("logcat.txt"):
        events = crash_attribution(raw.read_text(encoding="utf-8", errors="replace").splitlines())
        sj._write_json(raw.with_name("crash-attribution.json"),
                       {"source": "filtered logcat", "events": events})
