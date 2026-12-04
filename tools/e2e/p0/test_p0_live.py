"""Offline regression tests for required live-suite skips and FCM row semantics."""

from __future__ import annotations

from contextlib import redirect_stdout
from io import StringIO
from pathlib import Path
import sys
import unittest
from unittest.mock import patch, MagicMock

sys.path.insert(0, str(Path(__file__).resolve().parent))

import p0_live


class _Response:
    def __init__(self, status: int):
        self.status = status


class _NotFoundClient:
    def post(self, *_args, **_kwargs):
        return _Response(404)


class P0LiveExitCodeTest(unittest.TestCase):
    def test_offline_required_scenarios_fail_unless_allow_skip_is_set(self):
        for extra_args, expected in (([], 1), (["--allow-skip"], 0)):
            output = StringIO()
            with patch.object(p0_live, "check_server_health", return_value=False), \
                    patch.object(sys, "argv", ["p0_live.py", *extra_args]), \
                    redirect_stdout(output):
                result = p0_live.main()
            self.assertEqual(expected, result)
            self.assertIn("Server at", output.getvalue())

    def test_required_404_skips_fail_unless_allow_skip_is_set(self):
        client = _NotFoundClient()
        scenarios = (
            lambda logger: p0_live.run_sync_scenario(
                logger, client, {"token": "a"}, {"token": "b"}, "conversation"
            ),
            lambda logger: p0_live.run_fcm_scenario(
                logger, client, {"token": "a"}, {"token": "b"}
            ),
        )
        for run_scenario in scenarios:
            for allow_skip, expected in ((False, 1), (True, 0)):
                logger = p0_live.TestLogger(allow_skip=allow_skip)
                output = StringIO()
                with redirect_stdout(output):
                    run_scenario(logger)
                    result = logger.summary()
                self.assertEqual(expected, result)
                self.assertIn("SKIP", output.getvalue())

    def test_idempotency_uses_same_payload_after_typed_throttle(self):
        def response(status, body):
            r = MagicMock(status=status)
            r.json.return_value = body
            return r
        client = MagicMock()
        client.post.side_effect = [
            response(201, {"id": "m1", "seq": 1}),
            response(429, {"error": {"code": "RATE_LIMITED", "details": {"retryAfterSeconds": 2}}}),
            response(200, {"id": "m1", "seq": 1}),
        ]
        logger = p0_live.TestLogger()
        with patch.object(p0_live.time, "sleep") as sleep, redirect_stdout(StringIO()):
            p0_live.run_idempotency_scenario(logger, client, {"token": "a"}, "conv")
            self.assertEqual(logger.summary(), 0)
        sleep.assert_called_once_with(3)
        bodies = [c.kwargs["body"] for c in client.post.call_args_list]
        self.assertEqual(len(bodies), 3)
        self.assertTrue(all(b == bodies[0] for b in bodies))

    def test_idempotency_mismatch_is_not_hidden_by_retry(self):
        client = MagicMock()
        first, second = MagicMock(status=201), MagicMock(status=200)
        first.json.return_value = {"id": "m1", "seq": 1}
        second.json.return_value = {"id": "m2", "seq": 2}
        client.post.side_effect = [first, second]
        logger = p0_live.TestLogger()
        with redirect_stdout(StringIO()):
            p0_live.run_idempotency_scenario(logger, client, {"token": "a"}, "conv")
            self.assertEqual(logger.summary(), 1)

    def test_per_user_fcm_rows_require_distinct_stable_ids(self):
        self.assertTrue(p0_live.per_user_device_rows_preserved("a1", "b1", "a1", "b1"))
        self.assertFalse(p0_live.per_user_device_rows_preserved("a1", "a1", "a1", "a1"))
        self.assertFalse(p0_live.per_user_device_rows_preserved("a1", "b1", "a2", "b1"))


class DedupThrottleContractTest(unittest.TestCase):
    def test_invalid_or_unrelated_throttle_does_not_retry(self):
        for code, delay in (("OTHER", 2), ("RATE_LIMITED", True),
                            ("RATE_LIMITED", 0), ("RATE_LIMITED", 16),
                            ("RATE_LIMITED", "2"), ("RATE_LIMITED", 2.5),
                            ("RATE_LIMITED", None)):
            with self.subTest(code=code, delay=delay):
                first = MagicMock(status=201)
                first.json.return_value = {"id": "m1", "seq": 1}
                refused = MagicMock(status=429)
                refused.json.return_value = {"error": {"code": code,
                    "details": {"retryAfterSeconds": delay}}}
                client = MagicMock()
                client.post.side_effect = [first, refused]
                logger = p0_live.TestLogger()
                with patch.object(p0_live.time, "sleep") as sleep, redirect_stdout(StringIO()):
                    p0_live.run_idempotency_scenario(logger, client, {"token": "a"}, "conv")
                    self.assertEqual(logger.summary(), 1)
                sleep.assert_not_called()
                self.assertEqual(client.post.call_count, 2)


if __name__ == "__main__":
    unittest.main()
