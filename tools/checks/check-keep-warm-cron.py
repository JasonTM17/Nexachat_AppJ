#!/usr/bin/env python3
"""Supabase pg_cron health check for the production keep-warm job.

Usage (repo root):
    python tools/checks/check-keep-warm-cron.py
    python tools/checks/check-keep-warm-cron.py --self-test

Reads SUPABASE_ACCESS_TOKEN and SUPABASE_PROJECT_REF from the environment, asks the
Supabase Management API for the `nexachat-keep-warm` cron job, and prints exactly one
diagnostic line. Exit 0 means healthy or skipped-because-unconfigured; exit 1 means the
job is missing, inactive, failing, or has not run recently. Credentials are never
printed. Standard library only.
"""
from __future__ import annotations

import argparse
import json
import os
import ssl
import sys
import urllib.error
import urllib.request

JOB_NAME = "nexachat-keep-warm"
DEFAULT_MAX_AGE_SECONDS = 900


def single_line(text: object) -> str:
    """Collapse all whitespace runs (incl. CR/LF) so stdout stays one line.

    The keep-warm workflow pipes this output into $GITHUB_OUTPUT, which is
    line-oriented: a multiline diagnostic would inject extra output keys.
    """
    return " ".join(str(text).split())
QUERY = (
    "select j.jobname, j.schedule, j.active, d.status as lastjobstatus, "
    "floor(extract(epoch from (now() - max(d.start_time))))::int as age_seconds "
    "from cron.job j left join cron.job_run_details d on d.jobid = j.jobid "
    f"where j.jobname = '{JOB_NAME}' "
    "group by j.jobname, j.schedule, j.active, d.status"
)


def evaluate(rows: object, max_age_seconds: int = DEFAULT_MAX_AGE_SECONDS) -> tuple[str, bool]:
    """Turns Management API rows into (diagnostic, healthy)."""
    if not isinstance(rows, list):
        return f"unexpected_response={single_line(str(rows)[:200])}", False
    if not rows:
        return f"job_missing={JOB_NAME}", False
    # Several lastjobstatus groups can exist; judge the freshest run.
    ranked = sorted(rows, key=lambda row: (row.get("age_seconds") is None, row.get("age_seconds") or 0))
    best = ranked[0]
    age = best.get("age_seconds")
    problems: list[str] = []
    if best.get("active") is not True:
        problems.append("inactive")
    if best.get("lastjobstatus") != "succeeded":
        problems.append(f"lastjobstatus={best.get('lastjobstatus')}")
    if age is None or age > max_age_seconds:
        problems.append(f"stale(age_s={age}>max={max_age_seconds})")
    diagnostic = single_line(
        f"job={best.get('jobname')} active={best.get('active')} "
        f"lastjobstatus={best.get('lastjobstatus')} age_s={age}"
    )
    if problems:
        diagnostic += " PROBLEMS=" + ",".join(single_line(p) for p in problems)
    return diagnostic, not problems


def fetch_rows(token: str, project_ref: str, timeout: float = 30.0, opener=urllib.request.urlopen):
    url = f"https://api.supabase.com/v1/projects/{project_ref}/database/query"
    request = urllib.request.Request(
        url,
        data=json.dumps({"query": QUERY}).encode("utf-8"),
        headers={"Authorization": f"Bearer {token}", "Content-Type": "application/json"},
        method="POST",
    )
    with opener(request, timeout=timeout) as response:
        return json.loads(response.read().decode("utf-8"))


def run_self_test() -> int:
    cases = [
        ([{"jobname": JOB_NAME, "active": True, "lastjobstatus": "succeeded", "age_seconds": 120}], True),
        ([{"jobname": JOB_NAME, "active": False, "lastjobstatus": "succeeded", "age_seconds": 120}], False),
        ([{"jobname": JOB_NAME, "active": True, "lastjobstatus": "failed", "age_seconds": 120}], False),
        ([{"jobname": JOB_NAME, "active": True, "lastjobstatus": "succeeded", "age_seconds": 4000}], False),
        ([{"jobname": JOB_NAME, "active": True, "lastjobstatus": None, "age_seconds": None}], False),
        ([], False),
        ({"message": "jwt expired"}, False),
    ]
    failures = 0
    for rows, expected in cases:
        _, healthy = evaluate(rows)
        if healthy is not expected:
            print(f"SELF-TEST FAIL: {rows!r} expected healthy={expected}")
            failures += 1
    # A stale failed run must not mask a fresh succeeded one.
    diagnostic, healthy = evaluate(
        [
            {"jobname": JOB_NAME, "active": True, "lastjobstatus": "failed", "age_seconds": 5000},
            {"jobname": JOB_NAME, "active": True, "lastjobstatus": "succeeded", "age_seconds": 90},
        ]
    )
    if not healthy:
        print(f"SELF-TEST FAIL: freshest run should win, got {diagnostic}")
        failures += 1
    print("SELF-TEST PASS" if failures == 0 else f"SELF-TEST FAILURES={failures}")
    return 0 if failures == 0 else 1


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--self-test", action="store_true", help="Run embedded fixture tests and exit.")
    parser.add_argument("--max-age-seconds", type=int, default=DEFAULT_MAX_AGE_SECONDS)
    args = parser.parse_args(argv)
    if args.self_test:
        return run_self_test()

    token = os.environ.get("SUPABASE_ACCESS_TOKEN", "")
    project_ref = os.environ.get("SUPABASE_PROJECT_REF", "")
    if not token or not project_ref:
        print("SKIPPED: SUPABASE_ACCESS_TOKEN/SUPABASE_PROJECT_REF are not set")
        return 0
    try:
        rows = fetch_rows(token, project_ref)
    except urllib.error.HTTPError as error:
        # The response body carries the SQL/API error; it never echoes the bearer token.
        detail = error.read().decode("utf-8", "replace")[:300]
        print(f"query_failed=HTTP {error.code} {single_line(detail)}")
        return 1
    except (urllib.error.URLError, TimeoutError, ssl.SSLError, ValueError) as error:
        reason = getattr(error, "reason", error)
        print(f"query_failed={single_line(reason)}")
        return 1
    diagnostic, healthy = evaluate(rows, args.max_age_seconds)
    print(single_line(diagnostic))
    return 0 if healthy else 1


if __name__ == "__main__":
    sys.exit(main())
