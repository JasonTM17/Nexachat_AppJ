"""Offline regression tests for required live-suite skips and FCM row semantics."""

from __future__ import annotations

from contextlib import redirect_stdout
from io import StringIO
from pathlib import Path
import sys
import unittest
import uuid
from unittest.mock import patch, MagicMock

sys.path.insert(0, str(Path(__file__).resolve().parent))

import p0_live

CONVERSATION_ID = "00000000-0000-4000-8000-000000000001"
SENDER_ID = "00000000-0000-4000-8000-000000000002"
MESSAGE_ID = "00000000-0000-4000-8000-000000000003"
CLIENT_MESSAGE_ID = "00000000-0000-4000-8000-000000000004"
SENDER = {"id": SENDER_ID, "token": "a"}


def message_payload(**overrides):
    return {
        "id": MESSAGE_ID, "seq": 1, "conversationId": CONVERSATION_ID,
        "senderId": SENDER_ID, "clientMessageId": CLIENT_MESSAGE_ID,
        **overrides,
    }


def response(status, body):
    r = MagicMock(status=status)
    r.json.return_value = body
    return r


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
        client = MagicMock()
        client.post.side_effect = [
            response(201, message_payload()),
            response(429, {"error": {"code": "RATE_LIMITED", "details": {"retryAfterSeconds": 2}}}),
            response(200, message_payload()),
        ]
        logger = p0_live.TestLogger()
        with patch.object(p0_live.uuid, "uuid4", return_value=uuid.UUID(CLIENT_MESSAGE_ID)), \
                patch.object(p0_live.time, "sleep") as sleep, redirect_stdout(StringIO()):
            p0_live.run_idempotency_scenario(logger, client, SENDER, CONVERSATION_ID)
            self.assertEqual(logger.summary(), 0)
        sleep.assert_called_once_with(3)
        bodies = [c.kwargs["body"] for c in client.post.call_args_list]
        self.assertEqual(len(bodies), 3)
        self.assertTrue(all(b == bodies[0] for b in bodies))

    def test_idempotency_mismatch_is_not_hidden_by_retry(self):
        client = MagicMock()
        client.post.side_effect = [
            response(201, message_payload()),
            response(200, message_payload(id="00000000-0000-4000-8000-000000000005", seq=2)),
        ]
        logger = p0_live.TestLogger()
        with patch.object(p0_live.uuid, "uuid4", return_value=uuid.UUID(CLIENT_MESSAGE_ID)), \
                redirect_stdout(StringIO()):
            p0_live.run_idempotency_scenario(logger, client, SENDER, CONVERSATION_ID)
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
                first.json.return_value = message_payload()
                refused = MagicMock(status=429)
                refused.json.return_value = {"error": {"code": code,
                    "details": {"retryAfterSeconds": delay}}}
                client = MagicMock()
                client.post.side_effect = [first, refused]
                logger = p0_live.TestLogger()
                with patch.object(p0_live.uuid, "uuid4", return_value=uuid.UUID(CLIENT_MESSAGE_ID)), \
                        patch.object(p0_live.time, "sleep") as sleep, redirect_stdout(StringIO()):
                    p0_live.run_idempotency_scenario(logger, client, SENDER, CONVERSATION_ID)
                    self.assertEqual(logger.summary(), 1)
                sleep.assert_not_called()
                self.assertEqual(client.post.call_count, 2)


class DedupResponseContractTest(unittest.TestCase):
    def run_pair(self, first_status, first_body, second_body):
        client = MagicMock()
        client.post.side_effect = [
            response(first_status, first_body),
            response(200, second_body),
        ]
        logger = p0_live.TestLogger()
        with patch.object(p0_live.uuid, "uuid4", return_value=uuid.UUID(CLIENT_MESSAGE_ID)), \
                redirect_stdout(StringIO()):
            p0_live.run_idempotency_scenario(logger, client, SENDER, CONVERSATION_ID)
            return logger.summary()

    def test_fresh_key_must_create_a_row(self):
        self.assertEqual(self.run_pair(200, message_payload(), message_payload()), 1)

    def test_matching_invalid_identity_is_not_a_dedup_pass(self):
        for overrides in (
            {"id": None}, {"id": ""}, {"id": "not-a-uuid"},
            {"seq": None}, {"seq": False}, {"seq": 0}, {"seq": -1}, {"seq": 1.0},
            {"seq": "1"}, {"clientMessageId": None}, {"clientMessageId": MESSAGE_ID},
            {"conversationId": SENDER_ID}, {"senderId": MESSAGE_ID},
        ):
            with self.subTest(overrides=overrides):
                invalid = message_payload(**overrides)
                self.assertEqual(self.run_pair(201, invalid, invalid), 1)

    def test_replay_must_also_correlate_to_request(self):
        self.assertEqual(self.run_pair(
            201, message_payload(), message_payload(clientMessageId=MESSAGE_ID)), 1)
        self.assertEqual(self.run_pair(
            201, message_payload(), message_payload(seq=True)), 1)

    def test_created_then_valid_replay_passes(self):
        self.assertEqual(self.run_pair(201, message_payload(), message_payload()), 0)


if __name__ == "__main__":
    unittest.main()
