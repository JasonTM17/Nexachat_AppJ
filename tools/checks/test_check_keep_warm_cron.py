#!/usr/bin/env python3
"""Unit tests for the Supabase keep-warm cron health checker."""
from __future__ import annotations

import importlib.util
import io
import json
import unittest
from contextlib import redirect_stdout
from pathlib import Path
from unittest import mock

MODULE_PATH = Path(__file__).resolve().parent / "check-keep-warm-cron.py"
spec = importlib.util.spec_from_file_location("check_keep_warm_cron", MODULE_PATH)
if spec is None or spec.loader is None:
    raise ImportError(f"Cannot load module from {MODULE_PATH}")
cron_check = importlib.util.module_from_spec(spec)
spec.loader.exec_module(cron_check)

TOKEN = "sbp_fake_token_for_test"
REF = "abcdefghijklm"


class _FakeResponse:
    def __init__(self, payload):
        self._payload = json.dumps(payload).encode("utf-8")

    def read(self) -> bytes:
        return self._payload

    def __enter__(self):
        return self

    def __exit__(self, *exc):
        return False


class EvaluateTest(unittest.TestCase):
    def test_fresh_succeeded_run_is_healthy(self) -> None:
        diagnostic, healthy = cron_check.evaluate(
            [{"jobname": cron_check.JOB_NAME, "active": True, "lastjobstatus": "succeeded", "age_seconds": 60}]
        )
        self.assertTrue(healthy)
        self.assertIn("age_s=60", diagnostic)
        self.assertNotIn("PROBLEMS", diagnostic)

    def test_inactive_job_is_unhealthy(self) -> None:
        diagnostic, healthy = cron_check.evaluate(
            [{"jobname": cron_check.JOB_NAME, "active": False, "lastjobstatus": "succeeded", "age_seconds": 60}]
        )
        self.assertFalse(healthy)
        self.assertIn("inactive", diagnostic)

    def test_failed_last_run_is_unhealthy(self) -> None:
        _, healthy = cron_check.evaluate(
            [{"jobname": cron_check.JOB_NAME, "active": True, "lastjobstatus": "failed", "age_seconds": 60}]
        )
        self.assertFalse(healthy)

    def test_stale_run_is_unhealthy(self) -> None:
        diagnostic, healthy = cron_check.evaluate(
            [{"jobname": cron_check.JOB_NAME, "active": True, "lastjobstatus": "succeeded", "age_seconds": 5000}]
        )
        self.assertFalse(healthy)
        self.assertIn("stale", diagnostic)

    def test_never_ran_is_unhealthy(self) -> None:
        _, healthy = cron_check.evaluate(
            [{"jobname": cron_check.JOB_NAME, "active": True, "lastjobstatus": None, "age_seconds": None}]
        )
        self.assertFalse(healthy)

    def test_missing_job_is_unhealthy(self) -> None:
        diagnostic, healthy = cron_check.evaluate([])
        self.assertFalse(healthy)
        self.assertIn("job_missing", diagnostic)

    def test_error_payload_is_unhealthy(self) -> None:
        diagnostic, healthy = cron_check.evaluate({"message": "jwt expired"})
        self.assertFalse(healthy)
        self.assertIn("unexpected_response", diagnostic)

    def test_freshest_run_wins(self) -> None:
        _, healthy = cron_check.evaluate(
            [
                {"jobname": cron_check.JOB_NAME, "active": True, "lastjobstatus": "failed", "age_seconds": 5000},
                {"jobname": cron_check.JOB_NAME, "active": True, "lastjobstatus": "succeeded", "age_seconds": 90},
            ]
        )
        self.assertTrue(healthy)


class FetchTest(unittest.TestCase):
    def test_posts_the_job_query_with_bearer_auth(self) -> None:
        seen = {}

        def fake_opener(request, timeout=None):
            seen["url"] = request.full_url
            seen["method"] = request.get_method()
            seen["auth"] = request.get_header("Authorization")
            seen["body"] = json.loads(request.data.decode("utf-8"))
            seen["timeout"] = timeout
            return _FakeResponse([{"jobname": cron_check.JOB_NAME}])

        rows = cron_check.fetch_rows(TOKEN, REF, opener=fake_opener)
        self.assertEqual([{"jobname": cron_check.JOB_NAME}], rows)
        self.assertEqual("POST", seen["method"])
        self.assertIn(f"/v1/projects/{REF}/database/query", seen["url"])
        self.assertEqual(f"Bearer {TOKEN}", seen["auth"])
        self.assertIn(cron_check.JOB_NAME, seen["body"]["query"])
        self.assertEqual(30.0, seen["timeout"])


class MainTest(unittest.TestCase):
    def test_missing_credentials_skip_without_failing(self) -> None:
        out = io.StringIO()
        with mock.patch.dict("os.environ", {}, clear=True), redirect_stdout(out):
            code = cron_check.main([])
        self.assertEqual(0, code)
        self.assertIn("SKIPPED", out.getvalue())

    def test_healthy_job_exits_zero_and_never_prints_the_token(self) -> None:
        out = io.StringIO()
        rows = [{"jobname": cron_check.JOB_NAME, "active": True, "lastjobstatus": "succeeded", "age_seconds": 30}]
        env = {"SUPABASE_ACCESS_TOKEN": TOKEN, "SUPABASE_PROJECT_REF": REF}
        with mock.patch.dict("os.environ", env, clear=True), \
                mock.patch.object(cron_check, "fetch_rows", return_value=rows), redirect_stdout(out):
            code = cron_check.main([])
        printed = out.getvalue()
        self.assertEqual(0, code)
        self.assertIn("lastjobstatus=succeeded", printed)
        self.assertNotIn(TOKEN, printed)

    def test_unhealthy_job_exits_one(self) -> None:
        out = io.StringIO()
        rows = [{"jobname": cron_check.JOB_NAME, "active": True, "lastjobstatus": "failed", "age_seconds": 30}]
        env = {"SUPABASE_ACCESS_TOKEN": TOKEN, "SUPABASE_PROJECT_REF": REF}
        with mock.patch.dict("os.environ", env, clear=True), \
                mock.patch.object(cron_check, "fetch_rows", return_value=rows), redirect_stdout(out):
            code = cron_check.main([])
        self.assertEqual(1, code)

    def test_self_test_passes(self) -> None:
        out = io.StringIO()
        with redirect_stdout(out):
            code = cron_check.main(["--self-test"])
        self.assertEqual(0, code)
        self.assertIn("SELF-TEST PASS", out.getvalue())

    def test_http_error_reports_the_api_body_without_the_token(self) -> None:
        import urllib.error

        out = io.StringIO()
        env = {"SUPABASE_ACCESS_TOKEN": TOKEN, "SUPABASE_PROJECT_REF": REF}
        error = urllib.error.HTTPError(
            "https://api.supabase.com/v1/projects/x/database/query", 400, "Bad Request",
            {}, io.BytesIO(b'{"error":"column d.lastjobstatus does not exist"}'),
        )
        with mock.patch.dict("os.environ", env, clear=True), \
                mock.patch.object(cron_check, "fetch_rows", side_effect=error), redirect_stdout(out):
            code = cron_check.main([])
        printed = out.getvalue()
        self.assertEqual(1, code)
        self.assertIn("HTTP 400", printed)
        self.assertIn("does not exist", printed)
        self.assertNotIn(TOKEN, printed)


class SingleLineOutputTest(unittest.TestCase):
    """I-M2: stdout must stay on one line because it feeds $GITHUB_OUTPUT."""

    def test_single_line_helper_collapses_all_whitespace(self) -> None:
        self.assertEqual("a b c d", cron_check.single_line("  a\tb\nc\r\n d  "))
        self.assertEqual("", cron_check.single_line("\n\r\n"))

    def test_evaluate_unexpected_response_is_single_line(self) -> None:
        class Multiline:
            def __str__(self) -> str:
                return "bad\nnewline\r\nhere"

        diagnostic, healthy = cron_check.evaluate(Multiline())
        self.assertFalse(healthy)
        self.assertNotIn("\n", diagnostic)
        self.assertNotIn("\r", diagnostic)
        self.assertIn("bad newline here", diagnostic)

    def test_http_error_detail_with_newlines_prints_exactly_one_line(self) -> None:
        import urllib.error

        out = io.StringIO()
        env = {"SUPABASE_ACCESS_TOKEN": TOKEN, "SUPABASE_PROJECT_REF": REF}
        body = b'{"error":"line one\nline two\r\nline three"}'
        error = urllib.error.HTTPError(
            "https://api.supabase.com/v1/projects/x/database/query", 400, "Bad Request", {}, io.BytesIO(body),
        )
        with mock.patch.dict("os.environ", env, clear=True), \
                mock.patch.object(cron_check, "fetch_rows", side_effect=error), redirect_stdout(out):
            code = cron_check.main([])
        printed = out.getvalue()
        self.assertEqual(1, code)
        # Only the single trailing newline from print() may remain.
        self.assertEqual(1, printed.count("\n"))
        self.assertIn("line one line two line three", printed)
        self.assertNotIn(TOKEN, printed)

    def test_network_error_reason_with_newlines_prints_one_line(self) -> None:
        import urllib.error

        out = io.StringIO()
        env = {"SUPABASE_ACCESS_TOKEN": TOKEN, "SUPABASE_PROJECT_REF": REF}
        error = urllib.error.URLError("failed\nreason\r\nhere")
        with mock.patch.dict("os.environ", env, clear=True), \
                mock.patch.object(cron_check, "fetch_rows", side_effect=error), redirect_stdout(out):
            code = cron_check.main([])
        printed = out.getvalue()
        self.assertEqual(1, code)
        self.assertEqual(1, printed.count("\n"))
        self.assertIn("query_failed=failed reason here", printed)

    def test_healthy_diagnostic_stays_single_line(self) -> None:
        out = io.StringIO()
        rows = [{"jobname": cron_check.JOB_NAME, "active": True, "lastjobstatus": "succeeded", "age_seconds": 30}]
        env = {"SUPABASE_ACCESS_TOKEN": TOKEN, "SUPABASE_PROJECT_REF": REF}
        with mock.patch.dict("os.environ", env, clear=True), \
                mock.patch.object(cron_check, "fetch_rows", return_value=rows), redirect_stdout(out):
            code = cron_check.main([])
        printed = out.getvalue()
        self.assertEqual(0, code)
        self.assertEqual(1, printed.count("\n"))
        self.assertIn("lastjobstatus=succeeded", printed)


if __name__ == "__main__":
    unittest.main()
