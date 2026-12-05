#!/usr/bin/env python3
"""Exact candidate backend evidence on a new GitHub-hosted loopback fixture."""
from datetime import datetime, timedelta, timezone
from pathlib import Path
import json
import os
import sys
import time
import uuid

ROOT = Path(os.environ["GITHUB_WORKSPACE"])
for p in (ROOT / "tools/e2e", ROOT / "tools/e2e/device", ROOT / "tools/e2e/journeys"):
    sys.path.insert(0, str(p))

from e2e_common import Client, login, direct_conversation, send_text
from admin_streak_e2e import Context, scenario_alerts_and_rules, scenario_builtin_rule_disable_restore
from fixture_db import attest_fixture_db
from reminder_clock import ReminderClock, TargetRefusalError, execute_psql_docker
from stable_journeys import RecordingClient, _failure_http_detail, redact, sanitize_text
from patch_window import wait_server_rows

MODE = os.environ["NEXA_GROUP12_MODE"]
OUT = Path(os.environ["RUNNER_TEMP"]) / "nexa-fixture013"
assert MODE in ("normal", "short")
assert os.environ["GITHUB_ACTIONS"] == "true"
assert os.environ["RUNNER_ENVIRONMENT"] == "github-hosted"
CONTAINER = os.environ["NEXACHAT_E2E_DB_CONTAINER"]
DB = os.environ["NEXACHAT_E2E_DB_NAME"]
# Must attest before any mutating request or arbitrary SQL.
attestation = attest_fixture_db(CONTAINER, DB)
client = Client("http://127.0.0.1:8080", timeout=15)
recorded = RecordingClient(client)
result = {"mode": MODE, "container_id": attestation.container_id, "fixture_id": os.environ["NEXACHAT_E2E_FIXTURE_ID"],
          "cases": []}

def require(ok, label):
    if not ok:
        raise AssertionError(label)

def case(name, fn):
    try:
        evidence = fn()
        entry = {"name": name, "status": "PASS", "evidence": evidence}
    except Exception as e:
        entry = {"name": name, "status": "FAIL", "error_type": type(e).__name__,
                 "reason": sanitize_text(str(e))[:300]}
    result["cases"].append(entry)
    print(name + ": " + entry["status"], flush=True)
    # Never persist a credential-bearing session. Record only the allowlisted results.
    (OUT / "group12-results.json").write_text(json.dumps(redact(result), indent=2) + "\n")

def recall():
    a = login(client, "+84900000001")
    b = login(client, "+84900000002")
    ta, tb = a["accessToken"], b["accessToken"]
    _, direct = direct_conversation(client, ta, "+84900000002")
    cid = direct["id"]
    marker = "group12-recall-" + uuid.uuid4().hex
    early = send_text(client, ta, cid, marker + "-early")
    early_path = f"/api/v1/conversations/{cid}/messages/{early['id']}"
    denied = recorded.delete(early_path, token=tb)
    require(denied.status == 403 and denied.error_code() == "NOT_MESSAGE_AUTHOR", "non-author must be refused")
    require(recorded.delete(early_path, token=ta).status == 204, "recall within window")
    require(recorded.delete(early_path, token=ta).status == 204, "idempotent recall")
    late = send_text(client, ta, cid, marker)
    rows = wait_server_rows(CONTAINER, DB, [marker], timeout=15)
    require(len(rows) == 1 and rows[0]["count"] == 1, "attested server DB contains exactly one test message")
    time.sleep(70)
    delayed = recorded.delete(f"/api/v1/conversations/{cid}/messages/{late['id']}", token=ta)
    expected = 204 if MODE == "normal" else 409
    require(delayed.status == expected, "recall after 70 seconds disagrees with configured window")
    detail = _failure_http_detail(delayed)
    if MODE == "short":
        require(delayed.error_code() == "RECALL_WINDOW_EXPIRED", "wrong expiry reason")
        require(recorded.records[-1]["api_error_type"] == "RECALL_WINDOW_EXPIRED", "typed error lost")
        require(recorded.records[-1]["response"]["error"]["code"] == "[REDACTED]", "generic code not redacted")
        require(detail == "HTTP 409 (RECALL_WINDOW_EXPIRED)", "typed error detail lost")
    return {"wait_seconds": 70, "non_author": denied.status, "inside": 204, "idempotent": 204,
            "after_wait": delayed.status, "typed_detail": detail, "db_exactly_once": True}

def db_guard():
    require(execute_psql_docker("SELECT current_database();", db_name=DB, container=CONTAINER).strip() == DB,
            "actual database identity does not match")
    prior = os.environ["NEXACHAT_E2E_FIXTURE_ID"]
    try:
        os.environ["NEXACHAT_E2E_FIXTURE_ID"] = str(uuid.uuid4())
        try:
            execute_psql_docker("SELECT 1;", db_name=DB, container=CONTAINER)
        except TargetRefusalError:
            refused = True
        else:
            refused = False
        require(refused, "mismatched fixture identity was accepted")
    finally:
        os.environ["NEXACHAT_E2E_FIXTURE_ID"] = prior
    a = login(client, "+84900000001")
    token = a["accessToken"]
    _, direct = direct_conversation(client, token, "+84900000002")
    path = "/api/v1/conversations/" + direct["id"] + "/reminders"
    due = (datetime.now(timezone.utc) + timedelta(hours=1)).isoformat()
    created = client.post(path, token=token, body={"title":"group12 disposable clock", "remindAt":due, "repeat":"NONE"})
    require(created.status == 201, "fixture reminder create")
    reminder_id = created.json()["id"]
    clock = ReminderClock(db_name=DB, container=CONTAINER)
    try:
        before = clock.show(reminder_id)
        require(before["status"] == "SCHEDULED", "fixture reminder initially scheduled")
        after = clock.make_due(reminder_id, minutes_ago=1)
        require(after["id"] == reminder_id and after["is_due"] is True, "fixture-only update did not affect exact reminder")
    finally:
        deleted = client.delete(path + "/" + reminder_id, token=token)
        require(deleted.status == 204, "fixture reminder cleanup")
    return {"wrong_marker_refused": True, "actual_database": DB, "owned_reminder_write": True, "cleanup": 204}

def alert_rules():
    ctx = Context(client, disposable_fixture=True)
    scenario_alerts_and_rules(ctx)
    scenario_builtin_rule_disable_restore(ctx)
    return {"custom_create_update_delete": True, "built_in_delete_disables": True,
            "rename_rejected": True, "original_state_restored_and_read_back": True}

case("009_recall_isolation_and_010_typed_error", recall)
if MODE == "normal":
    case("011_real_db_attestation_and_owned_reminder", db_guard)
    case("007_live_alert_rules_restore", alert_rules)
if any(c["status"] != "PASS" for c in result["cases"]):
    sys.exit(1)
