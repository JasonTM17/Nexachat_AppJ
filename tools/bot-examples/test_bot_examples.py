#!/usr/bin/env python3
"""Contract tests for the runnable polling/webhook examples (Python stdlib only)."""

from __future__ import annotations

import http.client
import json
import logging
import sqlite3
import sys
import tempfile
import time
import unittest
import uuid
from pathlib import Path

HERE = Path(__file__).resolve().parent
if str(HERE) not in sys.path:
    sys.path.insert(0, str(HERE))

import bot_client  # noqa: E402
from bot_client import (  # noqa: E402
    BotApiClient,
    BotApiError,
    BotProtocolError,
    BotTransportError,
    MAX_COMMAND_BODY_BYTES,
    MAX_GENERAL_BODY_BYTES,
    TOKEN_HEADER,
)
from polling_bot import PollingBot, PollingState, validate_update  # noqa: E402
from webhook_bot import (  # noqa: E402
    EVENT_HEADER,
    MAX_BODY_BYTES,
    SECRET_HEADER,
    SIGNATURE_HEADER,
    TIMESTAMP_HEADER,
    WebhookBot,
    WebhookStore,
    compute_webhook_signature,
    validate_webhook_update,
)

TOKEN = "nxb_test-token_1234567890.abcdefghijklmnopqrstuvwxyz"
SECRET = "s3cret_webhook-value_123"
BOT_ID = "11111111-1111-4111-8111-111111111111"
SENDER_ID = "22222222-2222-4222-8222-222222222222"
CHAT_ID = "33333333-3333-4333-8333-333333333333"


def ok(result) -> tuple[int, bytes]:
    return 200, json.dumps({"ok": True, "result": result}).encode("utf-8")


def error(status: int, code: str, description: str, parameters=None) -> tuple[int, bytes]:
    body = {"ok": False, "error_code": status, "code": code, "description": description}
    if parameters is not None:
        body["parameters"] = parameters
    return status, json.dumps(body).encode("utf-8")


class ScriptedTransport:
    def __init__(self, responses=None, default=None):
        self.responses = list(responses or [])
        self.default = default or ok(True)
        self.calls = []

    def __call__(self, url, headers, body, timeout, max_response_bytes):
        self.calls.append({
            "url": url,
            "headers": dict(headers),
            "body": body,
            "timeout": timeout,
            "max_response_bytes": max_response_bytes,
        })
        if self.responses:
            response = self.responses.pop(0)
            if isinstance(response, Exception):
                raise response
            return response
        return self.default


def make_update(update_id: int, *, text: str = "hello", message_id: str | None = None,
                chat_id: str = CHAT_ID, command: dict | None = None) -> dict:
    message = {
        "message_id": message_id or str(uuid.uuid4()),
        "chat": {"id": chat_id, "type": "direct"},
        "from": {"id": SENDER_ID, "display_name": "An"},
        "date": 1766000000,
        "text": text,
    }
    if command is not None:
        message["command"] = command
    return {"update_id": update_id, "message": message}


class FakeBotService:
    """In-memory Bot API for polling/webhook tests; idempotent by client UUID."""

    def __init__(self, bot_id: str = BOT_ID):
        self.bot_id = bot_id
        self.batches: list[list[dict]] = []
        self.get_updates_calls: list[dict] = []
        self.send_calls: list[dict] = []
        self.messages: dict[str, dict] = {}
        self.message_payloads: dict[str, dict] = {}
        self.message_count = 0
        self.behaviors: dict[int, list[str | None]] = {}
        self.before_get_updates = None

    def get_me(self) -> dict:
        return {
            "id": self.bot_id,
            "username": "demo_bot",
            "display_name": "Demo Bot",
            "is_bot": True,
            "commands": [],
        }

    def get_updates(self, *, offset=None, limit=None, timeout=None):
        if self.before_get_updates is not None:
            self.before_get_updates(offset)
        self.get_updates_calls.append({"offset": offset, "limit": limit, "timeout": timeout})
        if self.batches:
            return self.batches.pop(0)
        return []

    def send_message(self, *, chat_id, text, source_update_id, reply_to_message_id,
                     client_message_id):
        payload = {
            "chat_id": chat_id,
            "text": text,
            "source_update_id": source_update_id,
            "reply_to_message_id": reply_to_message_id,
            "client_message_id": client_message_id,
        }
        self.send_calls.append(dict(payload))
        actions = self.behaviors.get(source_update_id)
        action = actions.pop(0) if actions else None
        if action == "raise_transport":
            raise BotTransportError("simulated transport failure")
        if action == "raise_api":
            raise BotApiError(503, "BOT_DELIVERY_CAPACITY", "busy", {})
        key = client_message_id
        if key in self.messages:
            if self.message_payloads[key] != payload:
                raise BotApiError(409, "BOT_IDEMPOTENCY_CONFLICT", "conflict", {})
            result = self.messages[key]
        else:
            self.message_count += 1
            result = {
                "message_id": str(uuid.uuid4()),
                "chat": {"id": chat_id, "type": "direct"},
                "from": {"id": self.bot_id, "is_bot": True, "username": "demo_bot",
                         "display_name": "Demo Bot"},
                "date": 1766000000,
                "text": text,
                "reply_to_message_id": reply_to_message_id,
                "seq": self.message_count,
            }
            self.messages[key] = result
            self.message_payloads[key] = payload
        if action == "lost_after_store":
            raise BotTransportError("simulated lost response after commit")
        return result


class BotApiClientContractTests(unittest.TestCase):
    def test_all_methods_send_exact_paths_header_and_snake_case_bodies(self):
        message_id = str(uuid.uuid4())
        body_result = {
            "message_id": message_id,
            "chat": {"id": CHAT_ID, "type": "direct"},
            "from": {"id": BOT_ID, "is_bot": True, "username": "demo_bot",
                     "display_name": "Demo Bot"},
            "date": 1766000000,
            "text": "hi",
            "reply_to_message_id": str(uuid.uuid4()),
            "seq": 1,
        }
        transport = ScriptedTransport([
            ok({"id": BOT_ID, "username": "demo_bot", "display_name": "Demo",
                "is_bot": True, "commands": []}),
            ok([{"update_id": 2**53 + 1, "message": make_update(0)["message"]}]),
            ok(body_result),
            ok(True),
            ok([{"command": "echo", "description": "Echo", "usage_suffix": ""}]),
            ok(True),
            ok(True),
            ok(True),
            ok({"url": "", "pending_update_count": 0, "max_connections": 1,
                "secret_configured": False, "generation": 1}),
        ])
        client = BotApiClient("https://chat.example", TOKEN, transport=transport)

        self.assertEqual(client.get_me()["id"], BOT_ID)
        updates = client.get_updates(offset=1, limit=2, timeout=30)
        self.assertEqual(updates[0]["update_id"], 2**53 + 1)
        client.send_message(chat_id=CHAT_ID.upper(), text="hi", source_update_id=2,
                            reply_to_message_id=str(uuid.uuid4()),
                            client_message_id=str(uuid.uuid4()).upper())
        client.set_my_commands([{"command": "echo", "description": "Echo",
                                 "usage_suffix": "text"}])
        client.get_my_commands()
        client.delete_my_commands()
        client.set_webhook(url="https://example.com/hook", secret_token="s3cret",
                           drop_pending_updates=False)
        client.delete_webhook(drop_pending_updates=True)
        client.get_webhook_info()

        paths = [call["url"].rsplit("/", 1)[-1] for call in transport.calls]
        self.assertEqual(paths, ["getMe", "getUpdates", "sendMessage", "setMyCommands",
                                 "getMyCommands", "deleteMyCommands", "setWebhook",
                                 "deleteWebhook", "getWebhookInfo"])
        for call in transport.calls:
            self.assertTrue(call["url"].startswith("https://chat.example/api/v1/bot-api/"))
            self.assertEqual(call["headers"][TOKEN_HEADER], TOKEN)
            self.assertNotIn("Authorization", call["headers"])
            self.assertEqual(call["headers"]["Content-Type"], "application/json")
            body = json.loads(call["body"].decode("utf-8"))
            self.assertIsInstance(body, dict)
            self.assertFalse(any("--" in key for key in body))

        def body_of(index: int) -> dict:
            return json.loads(transport.calls[index]["body"].decode("utf-8"))

        self.assertEqual(body_of(0), {})
        self.assertEqual(body_of(1), {"offset": 1, "limit": 2, "timeout": 30})
        self.assertGreaterEqual(transport.calls[1]["timeout"], 40)
        self.assertEqual(set(body_of(2)), {
            "chat_id", "text", "source_update_id", "reply_to_message_id", "client_message_id",
        })
        self.assertEqual(body_of(2)["chat_id"], CHAT_ID)
        self.assertEqual(body_of(2)["client_message_id"],
                         body_of(2)["client_message_id"].lower())
        self.assertEqual(body_of(3), {"commands": [{
            "command": "echo", "description": "Echo", "usage_suffix": "text",
        }]})
        self.assertEqual(body_of(4), {})
        self.assertEqual(body_of(5), {})
        self.assertEqual(body_of(6), {"url": "https://example.com/hook",
                                      "secret_token": "s3cret",
                                      "drop_pending_updates": False})
        self.assertEqual(body_of(7), {"drop_pending_updates": True})
        self.assertEqual(body_of(8), {})

    def test_partial_update_request_omits_absent_fields_and_preserves_int64(self):
        transport = ScriptedTransport([ok([]), ok([])])
        client = BotApiClient("https://chat.example", TOKEN, transport=transport)
        client.get_updates()
        client.get_updates(offset=2**63 - 1)
        self.assertEqual(json.loads(transport.calls[0]["body"]), {})
        self.assertEqual(json.loads(transport.calls[1]["body"]), {"offset": 2**63 - 1})

    def test_error_envelope_raises_safe_typed_error_and_scrubs_token(self):
        transport = ScriptedTransport([
            error(429, "RATE_LIMITED", f"slow down {TOKEN}", {"retry_after": 12}),
        ])
        client = BotApiClient("https://chat.example", TOKEN, transport=transport)
        with self.assertRaises(BotApiError) as caught:
            client.get_updates()
        failure = caught.exception
        self.assertEqual(failure.status, 429)
        self.assertEqual(failure.error_code, 429)
        self.assertEqual(failure.code, "RATE_LIMITED")
        self.assertEqual(failure.retry_after, 12)
        self.assertNotIn(TOKEN, str(failure))
        self.assertNotIn(TOKEN, repr(failure))
        self.assertNotIn(TOKEN, repr(client))

    def test_protocol_errors_for_bad_envelopes_and_missing_result(self):
        cases = [
            (200, b"not json"),
            (200, json.dumps({"ok": True}).encode()),
            (200, json.dumps({"ok": "yes", "result": {}}).encode()),
            (500, json.dumps({"ok": True, "result": {}}).encode()),
            (400, json.dumps({"ok": False, "error_code": 401, "code": "X",
                              "description": "mismatch"}).encode()),
            (400, json.dumps({"ok": False, "code": "X", "description": "missing"}).encode()),
        ]
        for status, body in cases:
            with self.subTest(status=status, body=body[:30]):
                client = BotApiClient("https://chat.example", TOKEN,
                                      transport=ScriptedTransport([(status, body)]))
                with self.assertRaises(BotProtocolError):
                    client.get_me()

    def test_transport_failure_is_safe_and_never_leaks_token(self):
        transport = ScriptedTransport([OSError("connection refused")])
        client = BotApiClient("https://chat.example", TOKEN, transport=transport)
        with self.assertRaises(BotTransportError) as caught:
            client.get_me()
        self.assertNotIn(TOKEN, str(caught.exception))
        self.assertEqual(caught.exception.safe_code, "TRANSPORT_ERROR")

    def test_base_url_requires_https_except_loopback_and_rejects_paths(self):
        for bad in ("http://chat.example", "https://user:pass@chat.example",
                    "https://chat.example/api", "https://chat.example?token=x",
                    "ftp://chat.example"):
            with self.subTest(url=bad):
                with self.assertRaises(ValueError):
                    BotApiClient(bad, TOKEN)
        self.assertEqual(BotApiClient("http://localhost:8080", TOKEN).base_url,
                         "http://localhost:8080")
        self.assertEqual(BotApiClient("http://127.0.0.1:8080/", TOKEN).base_url,
                         "http://127.0.0.1:8080")

    def test_token_and_uuid_validation_rejects_without_leaking(self):
        with self.assertRaises(ValueError):
            BotApiClient("https://chat.example", " padded ")
        with self.assertRaises(ValueError):
            BotApiClient("https://chat.example", "x" * 257)
        transport = ScriptedTransport()
        client = BotApiClient("https://chat.example", TOKEN, transport=transport)
        with self.assertRaises(ValueError):
            client.send_message(chat_id="not-a-uuid", text="hi", source_update_id=1,
                                reply_to_message_id=str(uuid.uuid4()),
                                client_message_id=str(uuid.uuid4()))
        with self.assertRaises(ValueError):
            client.send_message(chat_id=CHAT_ID, text="hi", source_update_id=True,
                                reply_to_message_id=str(uuid.uuid4()),
                                client_message_id=str(uuid.uuid4()))
        with self.assertRaises(ValueError):
            client.send_message(chat_id=CHAT_ID, text="hi", source_update_id=2**63,
                                reply_to_message_id=str(uuid.uuid4()),
                                client_message_id=str(uuid.uuid4()))
        with self.assertRaises(ValueError):
            client.set_webhook(url="https://example.com/hook", secret_token="bad secret!")
        self.assertEqual(transport.calls, [])

    def test_request_body_bounds_64k_general_and_512k_command_only(self):
        # 100 maximum-sized command rows with UTF-8 supplementary codepoints are
        # larger than 64 KiB but below the command-only 512 KiB bound.
        big_commands = [
            {"command": f"c{i:031d}",
             "description": "😀" * 256,
             "usage_suffix": "😀" * 128}
            for i in range(100)
        ]
        serialized = json.dumps({"commands": big_commands}, ensure_ascii=False,
                                separators=(",", ":")).encode("utf-8")
        self.assertGreater(len(serialized), MAX_GENERAL_BODY_BYTES)
        self.assertLess(len(serialized), MAX_COMMAND_BODY_BYTES)
        transport = ScriptedTransport([ok(True)])
        client = BotApiClient("https://chat.example", TOKEN, transport=transport)
        self.assertTrue(client.set_my_commands(big_commands))
        self.assertEqual(len(transport.calls), 1)

        oversized_commands = big_commands + big_commands + big_commands + big_commands
        transport = ScriptedTransport()
        client = BotApiClient("https://chat.example", TOKEN, transport=transport)
        with self.assertRaises(BotProtocolError):
            client.set_my_commands(oversized_commands)
        self.assertEqual(transport.calls, [])

        transport = ScriptedTransport()
        client = BotApiClient("https://chat.example", TOKEN, transport=transport)
        with self.assertRaises(BotProtocolError):
            client.set_webhook(url="https://example.com/" + "a" * 70_000)
        self.assertEqual(transport.calls, [])


class PollingBotContractTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.state_path = str(Path(self.temp.name) / "polling.sqlite3")
        self.state = PollingState(self.state_path)
        self.fake = FakeBotService()
        self.bot = PollingBot(self.fake, self.state, sleep=lambda _: None,
                              limit=10, timeout=0)
        self.bot.bootstrap()

    def tearDown(self):
        self.temp.cleanup()

    def test_returned_prefix_gaps_progress_and_state_persists_before_next_request(self):
        updates = [make_update(2, text="two"), make_update(4, text="four")]
        self.fake.batches = [updates, []]
        observations = []
        bot_id = self.bot.bot_id

        def before_get_updates(offset):
            observations.append({
                "offset": offset,
                "stored_offset": self.state.get_ack_offset(bot_id),
                "row2": self.state.get_update(bot_id, 2),
                "row4": self.state.get_update(bot_id, 4),
            })

        self.fake.before_get_updates = before_get_updates
        self.bot.poll_once()
        self.assertEqual(self.state.get_ack_offset(bot_id), 5)
        self.bot.poll_once()
        self.assertEqual(self.state.get_ack_offset(bot_id), 5)

        self.assertEqual(observations[0]["offset"], 0)
        self.assertIsNone(observations[0]["row2"])
        self.assertEqual(observations[1]["offset"], 5)
        self.assertEqual(observations[1]["stored_offset"], 5)
        self.assertEqual(observations[1]["row2"]["completed"], 1)
        self.assertEqual(observations[1]["row4"]["completed"], 1)
        self.assertEqual(len(self.fake.send_calls), 2)
        self.assertEqual(self.fake.message_count, 2)
        self.assertGreater(observations[1]["row2"]["update_id"], 0)

        row2 = self.state.get_update(bot_id, 2)
        row4 = self.state.get_update(bot_id, 4)
        self.assertEqual(json.loads(row2["payload"])["message"]["text"], "two")
        self.assertEqual(json.loads(row4["payload"])["message"]["text"], "four")
        self.assertEqual(str(uuid.UUID(row2["client_message_id"])), row2["client_message_id"])
        self.assertNotEqual(row2["client_message_id"], row4["client_message_id"])
        self.assertEqual([call["source_update_id"] for call in self.fake.send_calls], [2, 4])
        self.assertEqual([call["text"] for call in self.fake.send_calls],
                         ["Echo: two", "Echo: four"])

    def test_unprocessed_returned_row_blocks_ack_even_when_later_row_completed(self):
        update2 = make_update(2, text="two")
        update4 = make_update(4, text="four")
        self.fake.batches = [[update2, update4], [update2, update4], []]
        self.fake.behaviors[2] = ["raise_transport", None]
        bot_id = self.bot.bot_id

        self.bot.poll_once()
        self.assertEqual(self.fake.get_updates_calls[0]["offset"], 0)
        self.assertEqual(self.state.get_update(bot_id, 2)["completed"], 0)
        self.assertEqual(self.state.get_update(bot_id, 4)["completed"], 1)
        self.assertEqual(self.state.get_ack_offset(bot_id), 0)
        self.assertEqual(len([c for c in self.fake.send_calls
                              if c["source_update_id"] == 4]), 1)

        self.bot.poll_once()
        self.assertEqual(self.fake.get_updates_calls[1]["offset"], 0)
        self.assertEqual(self.state.get_update(bot_id, 2)["completed"], 1)
        self.assertEqual(self.state.get_ack_offset(bot_id), 5)
        self.assertEqual(len([c for c in self.fake.send_calls
                              if c["source_update_id"] == 4]), 1)
        self.assertEqual(self.fake.message_count, 2)

        self.bot.poll_once()
        self.assertEqual(self.fake.get_updates_calls[2]["offset"], 5)

    def test_completed_prefix_advances_only_to_first_failed_returned_row(self):
        update2 = make_update(2, text="two")
        update4 = make_update(4, text="four")
        self.fake.batches = [[update2, update4], [update4], []]
        self.fake.behaviors[4] = ["raise_api", None]
        bot_id = self.bot.bot_id

        self.bot.poll_once()
        self.assertEqual(self.state.get_update(bot_id, 2)["completed"], 1)
        self.assertEqual(self.state.get_update(bot_id, 4)["completed"], 0)
        self.assertEqual(self.state.get_ack_offset(bot_id), 3)

        self.bot.poll_once()
        self.assertEqual(self.fake.get_updates_calls[1]["offset"], 3)
        self.assertEqual(self.state.get_update(bot_id, 4)["completed"], 1)
        self.assertEqual(self.state.get_ack_offset(bot_id), 5)
        self.assertEqual(self.fake.message_count, 2)

    def test_lost_reply_response_retries_same_persisted_uuid_without_duplicate(self):
        update = make_update(7, text="seven")
        self.fake.batches = [[update], [update], []]
        self.fake.behaviors[7] = ["lost_after_store"]
        bot_id = self.bot.bot_id

        self.bot.poll_once()
        row = self.state.get_update(bot_id, 7)
        first_uuid = row["client_message_id"]
        self.assertEqual(row["completed"], 0)
        self.assertEqual(self.state.get_ack_offset(bot_id), 0)
        self.assertEqual(self.fake.message_count, 1)

        self.bot.poll_once()
        self.assertEqual(self.fake.get_updates_calls[1]["offset"], 0)
        row = self.state.get_update(bot_id, 7)
        self.assertEqual(row["client_message_id"], first_uuid)
        self.assertEqual(row["completed"], 1)
        self.assertEqual(self.state.get_ack_offset(bot_id), 8)
        self.assertEqual(self.fake.message_count, 1)
        self.assertEqual(len(self.fake.send_calls), 2)
        self.assertEqual(self.fake.send_calls[0]["client_message_id"],
                         self.fake.send_calls[1]["client_message_id"])
        self.assertEqual(self.fake.send_calls[0]["text"], self.fake.send_calls[1]["text"])

    def test_restart_reuses_pending_uuid_payload_instance_and_offset(self):
        update = make_update(9, text="nine")
        self.fake.batches = [[update]]
        self.fake.behaviors[9] = ["raise_transport"]
        bot_id = self.bot.bot_id
        first_instance = self.state.ensure_bot(bot_id)[0]

        self.bot.poll_once()
        first_row = self.state.get_update(bot_id, 9)
        self.assertEqual(first_row["completed"], 0)
        self.assertEqual(self.state.get_ack_offset(bot_id), 0)
        first_uuid = first_row["client_message_id"]
        first_payload = first_row["payload"]

        restarted_state = PollingState(self.state_path)
        restarted_fake = FakeBotService(bot_id)
        restarted_fake.batches = [[update], []]
        restarted = PollingBot(restarted_fake, restarted_state, sleep=lambda _: None,
                               limit=10, timeout=0)
        restarted.bootstrap()
        self.assertEqual(restarted_state.ensure_bot(bot_id)[0], first_instance)
        restarted.poll_once()

        second_row = restarted_state.get_update(bot_id, 9)
        self.assertEqual(second_row["client_message_id"], first_uuid)
        self.assertEqual(second_row["payload"], first_payload)
        self.assertEqual(second_row["completed"], 1)
        self.assertEqual(restarted_state.get_ack_offset(bot_id), 10)
        self.assertEqual(restarted_fake.send_calls[0]["client_message_id"], first_uuid)
        self.assertEqual(restarted_fake.send_calls[0]["text"], "Echo: nine")
        self.assertEqual(restarted_fake.message_count, 1)

    def test_handler_returning_none_completes_without_sending(self):
        bot = PollingBot(self.fake, self.state, handler=lambda update: None,
                         sleep=lambda _: None, limit=10, timeout=0)
        bot.bootstrap()
        self.fake.batches = [[make_update(3, text="/ignored")], []]
        bot.poll_once()
        row = self.state.get_update(bot.bot_id, 3)
        self.assertEqual(row["completed"], 1)
        self.assertIsNone(row["reply_text"])
        self.assertEqual(self.state.get_ack_offset(bot.bot_id), 4)
        self.assertEqual(self.fake.send_calls, [])

    def test_command_handler_and_update_validation(self):
        update = make_update(1, text="/echo hello", command={
            "name": "echo", "target_username": "demo_bot", "arguments": "hello",
        })
        self.fake.batches = [[update]]
        self.bot.poll_once()
        self.assertEqual(self.fake.send_calls[0]["text"], "hello")
        with self.assertRaises(BotProtocolError):
            validate_update({"update_id": "1", "message": {}})
        with self.assertRaises(BotProtocolError):
            validate_update({"update_id": 1, "message": {"message_id": "bad"}})

    def test_mode_conflict_backs_off_and_token_error_is_fatal(self):
        class ModeFake(FakeBotService):
            def __init__(self):
                super().__init__()
                self.failures = [
                    BotApiError(409, "BOT_WEBHOOK_ACTIVE", "webhook mode", {}),
                    BotApiError(429, "RATE_LIMITED", "slow", {"retry_after": 3}),
                ]

            def get_updates(self, *, offset=None, limit=None, timeout=None):
                if self.failures:
                    raise self.failures.pop(0)
                return []

        sleeps = []
        fake = ModeFake()
        bot = PollingBot(fake, PollingState(self.state_path), sleep=sleeps.append,
                         limit=10, timeout=0)
        bot.run(max_cycles=2)
        self.assertEqual(sleeps, [1.0, 3.0])

        fatal = FakeBotService()

        def raise_token_error(*args, **kwargs):
            raise BotApiError(401, "BOT_TOKEN_INVALID", "invalid", {})

        fatal.get_updates = raise_token_error
        bot = PollingBot(fatal, PollingState(self.state_path), sleep=lambda _: None)
        with self.assertRaises(BotApiError) as caught:
            bot.run(max_cycles=2)
        self.assertEqual(caught.exception.code, "BOT_TOKEN_INVALID")


def raw_post(port: int, header_lines, body: bytes = b"", path: str = "/webhook"):
    connection = http.client.HTTPConnection("127.0.0.1", port, timeout=5)
    connection.putrequest("POST", path, skip_accept_encoding=True)
    for name, value in header_lines:
        connection.putheader(name, value)
    connection.endheaders()
    if body:
        connection.send(body)
    response = connection.getresponse()
    status = response.status
    payload = response.read()
    connection.close()
    return status, payload


def json_headers(secret: str | None = SECRET, body_length: int | None = None):
    headers = [("Content-Type", "application/json")]
    if secret is not None:
        headers.append((SECRET_HEADER, secret))
    if body_length is not None:
        headers.append(("Content-Length", str(body_length)))
    return headers


class CaptureLogs(logging.Handler):
    def __init__(self):
        super().__init__()
        self.records: list[str] = []

    def emit(self, record):
        self.records.append(self.format(record))


class WebhookBotContractTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.state_path = str(Path(self.temp.name) / "webhook.sqlite3")
        self.store = WebhookStore(self.state_path)
        self.fake = FakeBotService()
        self.bot = WebhookBot(self.fake, SECRET, self.store, host="127.0.0.1", port=0,
                              idle_wait=0.02, retry_wait=0.02)
        self.capture = CaptureLogs()
        self.capture.setLevel(logging.INFO)
        for name in ("bot_examples.webhook", "bot_examples.polling"):
            logging.getLogger(name).addHandler(self.capture)
        self.loggers = [logging.getLogger("bot_examples.webhook"),
                        logging.getLogger("bot_examples.polling")]
        for logger in self.loggers:
            logger.setLevel(logging.INFO)

    def tearDown(self):
        self.bot.stop()
        for logger in self.loggers:
            logger.removeHandler(self.capture)
        self.temp.cleanup()

    def start(self, *, worker: bool = False):
        self.bot.start(worker=worker)
        return self.bot.server_address[1]

    def post(self, port: int, update: dict, *, secret: str | None = SECRET):
        body = json.dumps(update, separators=(",", ":")).encode("utf-8")
        return raw_post(port, json_headers(secret, len(body)), body)

    def test_valid_update_is_durable_before_200_and_worker_replies_once(self):
        port = self.start()
        update = make_update(1, text="hello")
        status, payload = self.post(port, update)
        self.assertEqual(status, 200)
        self.assertEqual(json.loads(payload), {"ok": True})
        row = self.store.get_update(self.fake.bot_id, 1)
        self.assertIsNotNone(row)
        self.assertEqual(row["completed"], 0)
        self.assertEqual(row["reply_text"], "Echo: hello")
        self.assertEqual(json.loads(row["payload"]), update)
        self.assertEqual(str(uuid.UUID(row["client_message_id"])), row["client_message_id"])

        self.assertEqual(self.bot.process_pending_once(), "sent")
        row = self.store.get_update(self.fake.bot_id, 1)
        self.assertEqual(row["completed"], 1)
        self.assertEqual(len(self.fake.send_calls), 1)
        sent = self.fake.send_calls[0]
        self.assertEqual(sent["chat_id"], CHAT_ID)
        self.assertEqual(sent["text"], "Echo: hello")
        self.assertEqual(sent["source_update_id"], 1)
        self.assertEqual(sent["reply_to_message_id"], update["message"]["message_id"])
        self.assertEqual(sent["client_message_id"], row["client_message_id"])
        self.assertEqual(self.bot.process_pending_once(), "idle")

        status, _ = self.post(port, update)
        self.assertEqual(status, 200)
        self.assertEqual(self.store.get_update(self.fake.bot_id, 1)["update_id"], 1)
        self.assertEqual(len(self.fake.send_calls), 1)
        self.assertEqual(self.fake.message_count, 1)

    def test_store_failure_never_returns_2xx(self):
        class FailingStore(WebhookStore):
            def enqueue(self, bot_id, update, reply_text):
                raise RuntimeError("disk full")

        failing = WebhookBot(FakeBotService(), SECRET, FailingStore(self.state_path),
                             host="127.0.0.1", port=0)
        failing.start(worker=False)
        try:
            port = failing.server_address[1]
            body = json.dumps(make_update(1), separators=(",", ":")).encode("utf-8")
            status, _ = raw_post(port, json_headers(SECRET, len(body)), body)
            self.assertEqual(status, 503)
            self.assertIsNone(self.store.get_update(self.fake.bot_id, 1))
        finally:
            failing.stop()

    def test_secret_checks_are_constant_time_path_and_reject_invalid_requests(self):
        port = self.start()
        update = make_update(2)
        body = json.dumps(update, separators=(",", ":")).encode("utf-8")
        cases = [
            ("missing", json_headers(None, len(body)), 401),
            ("wrong-same-length", json_headers("x" * len(SECRET), len(body)), 401),
            ("wrong-short", json_headers("x", len(body)), 401),
            ("oversize-header", json_headers("a" * 300, len(body)), 401),
        ]
        for name, headers, expected in cases:
            with self.subTest(name=name):
                status, _ = raw_post(port, headers, body)
                self.assertEqual(status, expected)
        duplicate_headers = [
            ("Content-Type", "application/json"),
            (SECRET_HEADER, SECRET),
            (SECRET_HEADER, SECRET),
            ("Content-Length", str(len(body))),
        ]
        status, _ = raw_post(port, duplicate_headers, body)
        self.assertEqual(status, 401)
        status, _ = raw_post(port, json_headers(SECRET, len(body)), body, path="/other")
        self.assertEqual(status, 404)
        self.assertIsNone(self.store.get_update(self.fake.bot_id, 2))

    def test_header_and_body_bounds(self):
        port = self.start()
        update = make_update(3)
        base = json.dumps(update, separators=(",", ":")).encode("utf-8")
        padded = base + b" " * (MAX_BODY_BYTES - len(base))
        self.assertEqual(len(padded), MAX_BODY_BYTES)
        status, _ = raw_post(port, json_headers(SECRET, len(padded)), padded)
        self.assertEqual(status, 200)
        self.assertIsNotNone(self.store.get_update(self.fake.bot_id, 3))

        oversized = make_update(4)
        oversize_body = json.dumps(oversized, separators=(",", ":")).encode("utf-8")
        status, _ = raw_post(port, json_headers(SECRET, MAX_BODY_BYTES + 1),
                             oversize_body)
        self.assertEqual(status, 413)
        self.assertIsNone(self.store.get_update(self.fake.bot_id, 4))

        status, _ = raw_post(port, [("Content-Type", "application/json"),
                                    (SECRET_HEADER, SECRET)], b"")
        self.assertEqual(status, 411)
        status, _ = raw_post(port, [("Content-Type", "text/plain"),
                                    (SECRET_HEADER, SECRET),
                                    ("Content-Length", "2")], b"{}")
        self.assertEqual(status, 415)
        status, _ = raw_post(port, [("Content-Type", "application/json"),
                                    (SECRET_HEADER, SECRET),
                                    ("Transfer-Encoding", "chunked")], b"")
        self.assertEqual(status, 400)
        connection = http.client.HTTPConnection("127.0.0.1", port, timeout=5)
        connection.request("GET", "/webhook")
        response = connection.getresponse()
        self.assertEqual(response.status, 405)
        response.read()
        connection.close()

    def test_malformed_json_duplicate_keys_and_unknown_fields_rejected(self):
        port = self.start()
        message = make_update(5)["message"]
        duplicate_key = (
            '{"update_id":5,"update_id":6,"message":' + json.dumps(message) + "}"
        ).encode("utf-8")
        malformed_cases = [
            b"{not json",
            duplicate_key,
            json.dumps({"update_id": 5, "message": message, "extra": True}).encode("utf-8"),
            json.dumps({"update_id": True, "message": message}).encode("utf-8"),
            json.dumps({"update_id": 5, "message": {
                **message, "chat": {"id": CHAT_ID, "type": "DIRECT"}}}).encode("utf-8"),
            json.dumps({"update_id": 5, "message": {
                **message, "message_id": "not-a-uuid"}}).encode("utf-8"),
            json.dumps({"update_id": 5, "message": {
                **message, "unknown": 1}}).encode("utf-8"),
        ]
        for index, body in enumerate(malformed_cases):
            with self.subTest(index=index):
                status, _ = raw_post(port, json_headers(SECRET, len(body)), body)
                self.assertEqual(status, 400)
        self.assertIsNone(self.store.get_update(self.fake.bot_id, 5))

    def test_worker_lost_response_retries_same_uuid_and_restart_reuses_row(self):
        port = self.start()
        update = make_update(6, text="six")
        status, _ = self.post(port, update)
        self.assertEqual(status, 200)
        row = self.store.get_update(self.fake.bot_id, 6)
        uuid_before = row["client_message_id"]
        self.fake.behaviors[6] = ["lost_after_store"]

        self.assertEqual(self.bot.process_pending_once(), "failed")
        row = self.store.get_update(self.fake.bot_id, 6)
        self.assertEqual(row["completed"], 0)
        self.assertEqual(row["client_message_id"], uuid_before)
        self.assertEqual(row["last_error"], "TRANSPORT_ERROR")
        self.assertEqual(self.fake.message_count, 1)

        self.assertEqual(self.bot.process_pending_once(), "sent")
        row = self.store.get_update(self.fake.bot_id, 6)
        self.assertEqual(row["completed"], 1)
        self.assertEqual(row["client_message_id"], uuid_before)
        self.assertEqual(self.fake.message_count, 1)
        self.assertEqual(self.fake.send_calls[0]["client_message_id"],
                         self.fake.send_calls[1]["client_message_id"])

        # Pending row survives a receiver restart and reuses its persisted UUID.
        restart_update = make_update(7, text="seven")
        status, _ = self.post(port, restart_update)
        self.assertEqual(status, 200)
        pending_row = self.store.get_update(self.fake.bot_id, 7)
        pending_uuid = pending_row["client_message_id"]
        instance_id = self.store.ensure_bot(self.fake.bot_id)
        self.bot.stop()

        restarted_store = WebhookStore(self.state_path)
        restarted_fake = FakeBotService()
        restarted = WebhookBot(restarted_fake, SECRET, restarted_store,
                               host="127.0.0.1", port=0)
        restarted.bootstrap()
        self.assertEqual(restarted_store.ensure_bot(restarted_fake.bot_id), instance_id)
        self.assertEqual(restarted.process_pending_once(), "sent")
        sent_row = restarted_store.get_update(restarted_fake.bot_id, 7)
        self.assertEqual(sent_row["client_message_id"], pending_uuid)
        self.assertEqual(restarted_fake.send_calls[0]["client_message_id"], pending_uuid)
        self.assertEqual(restarted_fake.send_calls[0]["text"], "Echo: seven")

    def test_background_worker_processes_duplicate_delivery_once(self):
        port = self.start(worker=True)
        update = make_update(8, text="eight")
        for _ in range(3):
            status, _ = self.post(port, update)
            self.assertEqual(status, 200)
        deadline = time.time() + 3.0
        row = None
        while time.time() < deadline:
            row = self.store.get_update(self.fake.bot_id, 8)
            if row and row["completed"]:
                break
            time.sleep(0.02)
        self.assertIsNotNone(row)
        self.assertEqual(row["completed"], 1)
        self.assertEqual(self.fake.message_count, 1)
        self.assertEqual([c["source_update_id"] for c in self.fake.send_calls], [8])

    def test_secret_validation_repr_and_no_secret_or_token_in_logs(self):
        store = WebhookStore(self.state_path)
        fake = FakeBotService()
        for invalid in ("", " ", "bad secret!", "a" * 257, "abc\ndef"):
            with self.subTest(secret=invalid[:10]):
                with self.assertRaises(ValueError):
                    WebhookBot(fake, invalid, store)
        bot = WebhookBot(fake, SECRET, store, host="127.0.0.1", port=0)
        self.assertNotIn(SECRET, repr(bot))
        bot.start(worker=False)
        try:
            port = bot.server_address[1]
            update = make_update(9, text="nine")
            body = json.dumps(update, separators=(",", ":")).encode("utf-8")
            status, _ = raw_post(port, json_headers("wrong-secret-value", len(body)), body)
            self.assertEqual(status, 401)
            status, _ = raw_post(port, json_headers(SECRET, len(body)), body)
            self.assertEqual(status, 200)
            bot.process_pending_once()
        finally:
            bot.stop()
        joined = "\n".join(self.capture.records)
        self.assertNotIn(SECRET, joined)
        self.assertNotIn(TOKEN, joined)
        client = BotApiClient("https://chat.example", TOKEN)
        self.assertNotIn(TOKEN, repr(client))

    def test_update_validator_accepts_command_and_rejects_bad_shapes(self):
        update = make_update(1, text="/echo hi", command={
            "name": "echo", "target_username": "demo_bot", "arguments": "hi",
        })
        self.assertEqual(validate_webhook_update(update), update)
        with self.assertRaises(ValueError):
            validate_webhook_update([])
        with self.assertRaises(ValueError):
            validate_webhook_update({"update_id": 1})

    def test_ping_event_and_hmac_signature_verification(self):
        port = self.start()
        now_ts = str(int(time.time()))
        ping_body = json.dumps({"event": "ping", "bot_id": BOT_ID, "timestamp": int(now_ts)},
                               separators=(",", ":")).encode("utf-8")
        good_sig = compute_webhook_signature(SECRET, now_ts, ping_body)
        status, payload = raw_post(port, json_headers(SECRET, len(ping_body)) + [
            (EVENT_HEADER, "ping"),
            (TIMESTAMP_HEADER, now_ts),
            (SIGNATURE_HEADER, good_sig),
        ], ping_body)
        self.assertEqual(status, 200)
        self.assertEqual(json.loads(payload), {"ok": True, "event": "ping"})
        self.assertIsNone(self.store.get_update(self.fake.bot_id, 0))

        # Tampered HMAC, stale timestamp, Latin-1 non-ASCII digit/signature, and partial headers fail closed.
        superscript_ts = now_ts[:-1] + "\u00b2"
        bad_cases = [
            ("tampered", now_ts, compute_webhook_signature("other-secret", now_ts, ping_body)),
            ("stale", str(int(time.time()) - 600),
             compute_webhook_signature(SECRET, str(int(time.time()) - 600), ping_body)),
            ("malformed", now_ts, "md5=deadbeef"),
            ("non-ascii-sig", now_ts, good_sig + "é"),
            ("unicode-digit-ts", superscript_ts,
             compute_webhook_signature(SECRET, superscript_ts, ping_body)),
        ]
        for label, ts_val, sig_val in bad_cases:
            with self.subTest(label=label):
                st, _ = raw_post(port, json_headers(SECRET, len(ping_body)) + [
                    (EVENT_HEADER, "ping"),
                    (TIMESTAMP_HEADER, ts_val),
                    (SIGNATURE_HEADER, sig_val),
                ], ping_body)
                self.assertEqual(st, 401)
        st, _ = raw_post(port, json_headers(SECRET, len(ping_body)) + [
            (EVENT_HEADER, "ping"),
            (SIGNATURE_HEADER, good_sig),
        ], ping_body)
        self.assertEqual(st, 401)

        # Unsupported event type fails with 400.
        st, _ = raw_post(port, json_headers(SECRET, len(ping_body)) + [
            (EVENT_HEADER, "unknown"),
        ], ping_body)
        self.assertEqual(st, 400)

        # HEAD and OPTIONS return 405 with Allow: POST.
        for method in ("HEAD", "OPTIONS"):
            conn = http.client.HTTPConnection("127.0.0.1", port, timeout=5)
            conn.request(method, "/webhook")
            resp = conn.getresponse()
            self.assertEqual(resp.status, 405)
            self.assertEqual(resp.getheader("Allow"), "POST")
            resp.read()
            conn.close()

        # Signed real update succeeds and commits normally.
        update = make_update(42, text="signed")
        u_body = json.dumps(update, separators=(",", ":")).encode("utf-8")
        u_sig = compute_webhook_signature(SECRET, now_ts, u_body)
        st, _ = raw_post(port, json_headers(SECRET, len(u_body)) + [
            (EVENT_HEADER, "update"),
            (TIMESTAMP_HEADER, now_ts),
            (SIGNATURE_HEADER, u_sig),
        ], u_body)
        self.assertEqual(st, 200)
        self.assertIsNotNone(self.store.get_update(self.fake.bot_id, 42))


if __name__ == "__main__":
    unittest.main()
