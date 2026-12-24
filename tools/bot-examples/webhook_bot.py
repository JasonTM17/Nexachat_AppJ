#!/usr/bin/env python3
"""Authenticated, durable webhook receiver example for the NexaChat Bot API.

The receiver verifies the exact ``X-NexaChat-Bot-Api-Secret-Token`` header in
constant time, bounds header/body sizes, validates the documented update shape,
and commits the update to SQLite **before** returning 2xx. Duplicate deliveries
for the same ``(bot_id, update_id)`` are safe: they return 200 without a second
row. A separate worker thread sends replies with a persisted stable
``client_message_id``, so a lost response or a restart retries idempotently.

This is a plain HTTP origin meant to sit behind a public HTTPS reverse proxy in
production. It has no private-address bypass and never disables TLS
verification. Tests exercise it with a synthetic loopback server only.
"""

from __future__ import annotations

import argparse
from contextlib import contextmanager
import hashlib
import hmac
import json
import logging
import os
import re
import sqlite3
import sys
import threading
import time
import uuid
from datetime import datetime, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlsplit

from bot_client import (
    BotApiClient,
    BotApiError,
    BotProtocolError,
    BotTransportError,
)
from polling_bot import bound_reply, default_reply_handler, validate_update

SECRET_HEADER = "X-NexaChat-Bot-Api-Secret-Token"
EVENT_HEADER = "X-NexaChat-Webhook-Event"
TIMESTAMP_HEADER = "X-NexaChat-Webhook-Timestamp"
SIGNATURE_HEADER = "X-NexaChat-Webhook-Signature-256"
SIGNATURE_PREFIX = "sha256="
DEFAULT_MAX_CLOCK_SKEW_SECONDS = 300
SECRET_PATTERN = re.compile(r"^[A-Za-z0-9_-]{1,256}$")
MAX_BODY_BYTES = 64 * 1024
MAX_HEADER_VALUE_BYTES = 256
MAX_CONTENT_TYPE_LENGTH = 128
LOG = logging.getLogger("bot_examples.webhook")


def compute_webhook_signature(secret: str, timestamp: str, raw_body: bytes) -> str:
    """Compute the NexaChat HMAC-SHA256 webhook signature (sha256=<hex>)."""
    mac = hmac.new(secret.encode("utf-8"), digestmod=hashlib.sha256)
    mac.update(f"{timestamp}.".encode("utf-8"))
    mac.update(raw_body)
    return SIGNATURE_PREFIX + mac.hexdigest()


def validate_ping_payload(document) -> dict:
    """Validate the authenticated synthetic webhook ping body."""
    if not isinstance(document, dict):
        raise ValueError("ping must be a JSON object")
    if set(document) != {"event", "bot_id", "timestamp"}:
        raise ValueError("ping must contain exactly event, bot_id and timestamp")
    if document.get("event") != "ping":
        raise ValueError("ping event must equal 'ping'")
    _uuid_field(document.get("bot_id"), "bot_id")
    ts = document.get("timestamp")
    if isinstance(ts, bool) or not isinstance(ts, int) or ts < 0:
        raise ValueError("ping timestamp must be a non-negative integer")
    return document


def _now() -> str:
    return datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def _strict_json_loads(raw: bytes):
    def reject_duplicates(pairs):
        obj = {}
        for key, value in pairs:
            if key in obj:
                raise ValueError("duplicate JSON key")
            obj[key] = value
        return obj

    text = raw.decode("utf-8")
    return json.loads(text, object_pairs_hook=reject_duplicates)


def _uuid_field(value, field: str) -> str:
    if not isinstance(value, str):
        raise ValueError(f"{field} must be a UUID string")
    try:
        return str(uuid.UUID(value))
    except (ValueError, AttributeError):
        raise ValueError(f"{field} must be a UUID") from None


def validate_webhook_update(document) -> dict:
    """Validate the exact single-update webhook body. Unknown fields are rejected."""
    if not isinstance(document, dict):
        raise ValueError("update must be a JSON object")
    if set(document) != {"update_id", "message"}:
        raise ValueError("update must contain exactly update_id and message")
    update_id = document.get("update_id")
    if isinstance(update_id, bool) or not isinstance(update_id, int) or update_id < 0:
        raise ValueError("update_id must be a non-negative integer")
    message = document.get("message")
    if not isinstance(message, dict):
        raise ValueError("message must be an object")
    allowed = {"message_id", "chat", "from", "date", "text", "command"}
    if not {"message_id", "chat", "from", "date", "text"}.issubset(message):
        raise ValueError("message is missing required fields")
    if not set(message).issubset(allowed):
        raise ValueError("message contains unsupported fields")
    _uuid_field(message.get("message_id"), "message.message_id")
    chat = message.get("chat")
    if not isinstance(chat, dict) or set(chat) != {"id", "type"}:
        raise ValueError("message.chat must contain exactly id and type")
    _uuid_field(chat.get("id"), "message.chat.id")
    if chat.get("type") not in ("direct", "group"):
        raise ValueError("message.chat.type must be direct or group")
    sender = message.get("from")
    if not isinstance(sender, dict) or set(sender) != {"id", "display_name"}:
        raise ValueError("message.from must contain exactly id and display_name")
    _uuid_field(sender.get("id"), "message.from.id")
    if not isinstance(sender.get("display_name"), str):
        raise ValueError("message.from.display_name must be a string")
    if isinstance(message.get("date"), bool) or not isinstance(message.get("date"), int):
        raise ValueError("message.date must be an integer")
    if not isinstance(message.get("text"), str):
        raise ValueError("message.text must be a string")
    command = message.get("command")
    if command is not None:
        if not isinstance(command, dict):
            raise ValueError("message.command must be an object")
        if not {"name", "target_username", "arguments"}.issubset(command) or not set(command).issubset(
                {"name", "target_username", "arguments"}):
            raise ValueError("message.command must contain exactly name/target_username/arguments")
        if not isinstance(command.get("name"), str):
            raise ValueError("message.command.name must be a string")
        if command.get("target_username") is not None and not isinstance(
                command.get("target_username"), str):
            raise ValueError("message.command.target_username must be a string or null")
        if not isinstance(command.get("arguments"), str):
            raise ValueError("message.command.arguments must be a string")
    return document


class WebhookStore:
    """SQLite durable inbound queue: exact payload, stable reply UUID, completion."""

    def __init__(self, path: str) -> None:
        self.path = str(path)
        self._lock = threading.RLock()
        self._initialize()

    def _connect(self) -> sqlite3.Connection:
        connection = sqlite3.connect(self.path, timeout=30.0)
        connection.row_factory = sqlite3.Row
        connection.execute("PRAGMA journal_mode=WAL")
        connection.execute("PRAGMA synchronous=FULL")
        connection.execute("PRAGMA busy_timeout=30000")
        return connection

    @contextmanager
    def _connection(self):
        connection = self._connect()
        try:
            yield connection
            connection.commit()
        except Exception:
            connection.rollback()
            raise
        finally:
            connection.close()

    def _initialize(self) -> None:
        with self._lock, self._connection() as connection:
            connection.execute("""
                CREATE TABLE IF NOT EXISTS bot_state (
                    bot_id TEXT PRIMARY KEY,
                    username TEXT,
                    instance_id TEXT NOT NULL,
                    updated_at TEXT NOT NULL
                )
            """)
            connection.execute("""
                CREATE TABLE IF NOT EXISTS webhook_updates (
                    bot_id TEXT NOT NULL,
                    update_id INTEGER NOT NULL,
                    payload TEXT NOT NULL,
                    client_message_id TEXT NOT NULL,
                    reply_text TEXT,
                    completed INTEGER NOT NULL DEFAULT 0,
                    sent_message_id TEXT,
                    attempts INTEGER NOT NULL DEFAULT 0,
                    last_error TEXT,
                    updated_at TEXT NOT NULL,
                    PRIMARY KEY (bot_id, update_id)
                )
            """)

    def ensure_bot(self, bot_id: str, username: str | None = None) -> str:
        with self._lock, self._connection() as connection:
            row = connection.execute(
                "SELECT instance_id FROM bot_state WHERE bot_id = ?", (bot_id,)
            ).fetchone()
            if row is not None:
                return row["instance_id"]
            instance_id = str(uuid.uuid4())
            connection.execute(
                "INSERT INTO bot_state (bot_id, username, instance_id, updated_at)"
                " VALUES (?, ?, ?, ?)",
                (bot_id, username, instance_id, _now()),
            )
            return instance_id

    def enqueue(self, bot_id: str, update: dict, reply_text: str | None) -> tuple[str, dict]:
        """Commit one update before the HTTP 2xx. Existing rows are never overwritten."""
        payload = json.dumps(update, ensure_ascii=False, separators=(",", ":"))
        update_id = update["update_id"]
        completed = 1 if reply_text is None else 0
        with self._lock, self._connection() as connection:
            inserted = connection.execute(
                "INSERT OR IGNORE INTO webhook_updates"
                " (bot_id, update_id, payload, client_message_id, reply_text, completed, updated_at)"
                " VALUES (?, ?, ?, ?, ?, ?, ?)",
                (bot_id, update_id, payload, str(uuid.uuid4()), reply_text, completed, _now()),
            ).rowcount
            row = connection.execute(
                "SELECT * FROM webhook_updates WHERE bot_id = ? AND update_id = ?",
                (bot_id, update_id),
            ).fetchone()
            return ("inserted" if inserted else "duplicate"), dict(row)

    def next_pending(self, bot_id: str) -> dict | None:
        with self._lock, self._connection() as connection:
            row = connection.execute(
                "SELECT * FROM webhook_updates WHERE bot_id = ? AND completed = 0"
                " ORDER BY update_id LIMIT 1",
                (bot_id,),
            ).fetchone()
            return dict(row) if row else None

    def mark_failed(self, bot_id: str, update_id: int, error_code: str) -> None:
        with self._lock, self._connection() as connection:
            connection.execute(
                "UPDATE webhook_updates SET attempts = attempts + 1, last_error = ?,"
                " updated_at = ? WHERE bot_id = ? AND update_id = ? AND completed = 0",
                (error_code, _now(), bot_id, update_id),
            )

    def mark_completed(self, bot_id: str, update_id: int,
                       sent_message_id: str | None = None) -> None:
        with self._lock, self._connection() as connection:
            connection.execute(
                "UPDATE webhook_updates SET completed = 1, sent_message_id = ?,"
                " last_error = NULL, updated_at = ? WHERE bot_id = ? AND update_id = ?",
                (sent_message_id, _now(), bot_id, update_id),
            )

    def get_update(self, bot_id: str, update_id: int) -> dict | None:
        with self._lock, self._connection() as connection:
            row = connection.execute(
                "SELECT * FROM webhook_updates WHERE bot_id = ? AND update_id = ?",
                (bot_id, update_id),
            ).fetchone()
            return dict(row) if row else None


def _make_handler(bot: "WebhookBot"):
    class WebhookHandler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"
        timeout = 10
        server_version = "NexaChatBotWebhookExample/1.0"
        sys_version = ""

        def log_message(self, fmt, *args):  # suppress default request-line logging
            return

        def _respond(self, status: int, payload: dict | None = None,
                     extra_headers: list[tuple[str, str]] | None = None) -> None:
            body = json.dumps(payload or {"ok": False}, separators=(",", ":")).encode("utf-8")
            self.send_response(status)
            self.send_header("Content-Type", "application/json")
            self.send_header("Cache-Control", "no-store")
            self.send_header("Content-Length", str(len(body)))
            self.send_header("Connection", "close")
            for header_name, header_value in extra_headers or ():
                self.send_header(header_name, header_value)
            self.end_headers()
            try:
                if self.command != "HEAD":
                    self.wfile.write(body)
            except (BrokenPipeError, ConnectionResetError):
                pass
            self.close_connection = True

        def _single_header(self, name: str) -> str | None:
            values = self.headers.get_all(name)
            if values is None or len(values) != 1:
                return None
            return values[0]

        def _authorized(self) -> bool:
            provided = self.headers.get_all(SECRET_HEADER)
            if provided is None or len(provided) != 1:
                return False
            value = provided[0]
            try:
                encoded = value.encode("latin-1")
            except UnicodeEncodeError:
                return False
            if not encoded or len(encoded) > bot.max_header_value_bytes:
                return False
            return hmac.compare_digest(hashlib.sha256(encoded).digest(), bot.expected_secret_digest)

        def _verify_signature(self, raw: bytes) -> bool:
            """Verify HMAC-SHA256 signature headers when present (fail closed on partial/stale/bad)."""
            timestamps = self.headers.get_all(TIMESTAMP_HEADER)
            signatures = self.headers.get_all(SIGNATURE_HEADER)
            if timestamps is None and signatures is None:
                return True
            if timestamps is None or signatures is None or len(timestamps) != 1 or len(signatures) != 1:
                return False
            ts_raw = timestamps[0].strip()
            sig_raw = signatures[0].strip()
            if not ts_raw or len(ts_raw) > 20 or not (ts_raw.isascii() and ts_raw.isdigit()):
                return False
            ts = int(ts_raw)
            if abs(int(time.time()) - ts) > bot.max_clock_skew_seconds:
                return False
            if not sig_raw.startswith(SIGNATURE_PREFIX) or len(sig_raw) > 128:
                return False
            try:
                sig_bytes = sig_raw.encode("ascii")
            except UnicodeEncodeError:
                return False
            expected = compute_webhook_signature(bot.secret, ts_raw, raw)
            return hmac.compare_digest(expected.encode("ascii"), sig_bytes)

        def do_POST(self):  # noqa: N802
            path = urlsplit(self.path).path
            if path != bot.path:
                bot._log("webhook_path_rejected")
                self._respond(404, {"ok": False, "code": "NOT_FOUND"})
                return
            if not self._authorized():
                bot._log("webhook_auth_rejected")
                self._respond(401, {"ok": False, "code": "UNAUTHORIZED"})
                return
            if self.headers.get("Transfer-Encoding") is not None:
                bot._log("webhook_chunked_rejected")
                self._respond(400, {"ok": False, "code": "LENGTH_REQUIRED"})
                return
            content_type_values = self.headers.get_all("Content-Type")
            if content_type_values is None or len(content_type_values) != 1:
                self._respond(415, {"ok": False, "code": "UNSUPPORTED_MEDIA_TYPE"})
                return
            content_type = content_type_values[0]
            if (len(content_type) > MAX_CONTENT_TYPE_LENGTH
                    or content_type.split(";", 1)[0].strip().lower() != "application/json"):
                self._respond(415, {"ok": False, "code": "UNSUPPORTED_MEDIA_TYPE"})
                return
            length_values = self.headers.get_all("Content-Length")
            if length_values is None or len(length_values) != 1:
                self._respond(411, {"ok": False, "code": "LENGTH_REQUIRED"})
                return
            try:
                length = int(length_values[0].strip())
            except (ValueError, AttributeError):
                self._respond(400, {"ok": False, "code": "VALIDATION_FAILED"})
                return
            if length < 0:
                self._respond(400, {"ok": False, "code": "VALIDATION_FAILED"})
                return
            if length > bot.max_body_bytes:
                bot._log("webhook_body_too_large")
                self._respond(413, {"ok": False, "code": "PAYLOAD_TOO_LARGE"})
                return
            raw = self.rfile.read(length)
            if len(raw) != length:
                self._respond(400, {"ok": False, "code": "VALIDATION_FAILED"})
                return
            if not self._verify_signature(raw):
                bot._log("webhook_signature_rejected")
                self._respond(401, {"ok": False, "code": "INVALID_SIGNATURE"})
                return
            event_values = self.headers.get_all(EVENT_HEADER)
            event_type = event_values[0].strip().lower() if event_values and len(event_values) == 1 else "update"
            if event_values is not None and len(event_values) != 1:
                self._respond(400, {"ok": False, "code": "VALIDATION_FAILED"})
                return
            if event_type == "ping":
                try:
                    ping = validate_ping_payload(_strict_json_loads(raw))
                except (ValueError, UnicodeDecodeError, RecursionError):
                    bot._log("webhook_ping_invalid")
                    self._respond(400, {"ok": False, "code": "VALIDATION_FAILED"})
                    return
                bot._log("webhook_ping_accepted", bot_id=ping["bot_id"])
                self._respond(200, {"ok": True, "event": "ping"})
                return
            if event_type != "update":
                self._respond(400, {"ok": False, "code": "UNSUPPORTED_EVENT"})
                return
            try:
                document = _strict_json_loads(raw)
                update = validate_webhook_update(document)
            except (ValueError, UnicodeDecodeError, RecursionError):
                bot._log("webhook_update_invalid")
                self._respond(400, {"ok": False, "code": "VALIDATION_FAILED"})
                return
            try:
                reply_text = default_reply_handler(update) if bot.handler is None else bot.handler(update)
                if reply_text is not None:
                    reply_text = bound_reply(reply_text)
                outcome, _ = bot.store.enqueue(bot.bot_id, update, reply_text)
            except Exception:
                bot._log("webhook_store_unavailable")
                self._respond(503, {"ok": False, "code": "STORE_UNAVAILABLE"})
                return
            bot._log("webhook_accepted", update_id=update["update_id"], outcome=outcome)
            if outcome == "inserted":
                bot.wake_worker()
            self._respond(200, {"ok": True})

        def _reject_method(self):
            self._respond(405, {"ok": False, "code": "METHOD_NOT_ALLOWED"},
                          extra_headers=[("Allow", "POST")])

        def do_GET(self):  # noqa: N802
            self._reject_method()

        def do_HEAD(self):  # noqa: N802
            self._reject_method()

        def do_OPTIONS(self):  # noqa: N802
            self._reject_method()

        def do_PUT(self):  # noqa: N802
            self._reject_method()

        def do_DELETE(self):  # noqa: N802
            self._reject_method()

        def do_PATCH(self):  # noqa: N802
            self._reject_method()

    return WebhookHandler


class _QuietServer(ThreadingHTTPServer):
    daemon_threads = True

    def handle_error(self, request, client_address):
        failure = sys.exc_info()[1]
        if isinstance(failure, (ConnectionResetError, BrokenPipeError, ConnectionAbortedError)):
            return
        LOG.warning("webhook_server_error error=%s", type(failure).__name__)


class WebhookBot:
    """Durable authenticated receiver plus a separate reply worker."""

    def __init__(self, client, secret: str, state: WebhookStore, *, handler=None,
                 host: str = "127.0.0.1", port: int = 8080, path: str = "/webhook",
                 max_body_bytes: int = MAX_BODY_BYTES,
                 max_header_value_bytes: int = MAX_HEADER_VALUE_BYTES,
                 max_clock_skew_seconds: int = DEFAULT_MAX_CLOCK_SKEW_SECONDS,
                 idle_wait: float = 0.5, retry_wait: float = 0.5,
                 max_retry_wait: float = 30.0, logger=None) -> None:
        if not isinstance(secret, str) or not SECRET_PATTERN.match(secret):
            raise ValueError("webhook secret must match [A-Za-z0-9_-]{1,256}")
        if not path.startswith("/") or "?" in path or "#" in path:
            raise ValueError("webhook path must be a plain absolute path")
        self.client = client
        self.secret = secret
        self.expected_secret_digest = hashlib.sha256(secret.encode("utf-8")).digest()
        self.store = state
        self.handler = handler
        self.host = host
        self.port = port
        self.path = path
        self.max_body_bytes = int(max_body_bytes)
        self.max_header_value_bytes = int(max_header_value_bytes)
        self.max_clock_skew_seconds = max(1, int(max_clock_skew_seconds))
        self.idle_wait = float(idle_wait)
        self.retry_wait = float(retry_wait)
        self.max_retry_wait = max(self.retry_wait, float(max_retry_wait))
        self.log = logger or LOG
        self.bot_id: str | None = None
        self.username: str | None = None
        self._server: _QuietServer | None = None
        self._server_thread: threading.Thread | None = None
        self._worker_thread: threading.Thread | None = None
        self._stop = threading.Event()
        self._wake = threading.Event()

    def __repr__(self) -> str:
        return (f"WebhookBot(host={self.host!r}, port={self.port!r}, path={self.path!r},"
                " secret=<redacted>)")

    def _log(self, event: str, **fields) -> None:
        if fields:
            extra = " ".join(f"{key}={value}" for key, value in fields.items())
            self.log.info("%s %s", event, extra)
        else:
            self.log.info("%s", event)

    def bootstrap(self) -> str:
        me = self.client.get_me()
        try:
            bot_id = str(uuid.UUID(str(me.get("id"))))
        except (ValueError, TypeError, AttributeError):
            raise BotProtocolError("getMe result is missing a UUID id") from None
        username = me.get("username") if isinstance(me.get("username"), str) else None
        self.bot_id = bot_id
        self.username = username
        instance_id = self.store.ensure_bot(bot_id, username)
        self.log.info("webhook bootstrap bot_id=%s username=%s instance_id=%s",
                      bot_id, username, instance_id)
        return bot_id

    def wake_worker(self) -> None:
        self._wake.set()

    def process_pending_once(self) -> str:
        """Process at most one pending update; returns sent/ignored/idle/failed."""
        if self.bot_id is None:
            self.bootstrap()
        row = self.store.next_pending(self.bot_id)
        if row is None:
            return "idle"
        try:
            update = validate_webhook_update(json.loads(row["payload"]))
        except (ValueError, json.JSONDecodeError):
            self.store.mark_failed(self.bot_id, row["update_id"], "STORED_PAYLOAD_INVALID")
            self._log("worker_payload_invalid", update_id=row["update_id"])
            return "failed"
        if not row["reply_text"]:
            self.store.mark_completed(self.bot_id, row["update_id"])
            self._log("worker_update_ignored", update_id=row["update_id"])
            return "ignored"
        message = update["message"]
        try:
            result = self.client.send_message(
                chat_id=message["chat"]["id"],
                text=row["reply_text"],
                source_update_id=row["update_id"],
                reply_to_message_id=message["message_id"],
                client_message_id=row["client_message_id"],
            )
        except BotApiError as error:
            self.store.mark_failed(self.bot_id, row["update_id"], error.code)
            self._log("worker_reply_failed", update_id=row["update_id"], code=error.code)
            return "failed"
        except BotTransportError as error:
            self.store.mark_failed(self.bot_id, row["update_id"], error.safe_code)
            self._log("worker_reply_transport_failed", update_id=row["update_id"],
                      code=error.safe_code)
            return "failed"
        except BotProtocolError as error:
            self.store.mark_failed(self.bot_id, row["update_id"], "PROTOCOL_ERROR")
            self._log("worker_reply_protocol_failed", update_id=row["update_id"],
                      code=type(error).__name__)
            return "failed"
        message_id = result.get("message_id") if isinstance(result, dict) else None
        self.store.mark_completed(self.bot_id, row["update_id"],
                                  str(message_id) if message_id else None)
        self._log("worker_reply_sent", update_id=row["update_id"], message_id=message_id)
        return "sent"

    def _worker_loop(self) -> None:
        backoff = self.retry_wait
        while not self._stop.is_set():
            try:
                outcome = self.process_pending_once()
            except Exception as unexpected:
                self._log("worker_error", code=type(unexpected).__name__)
                self._stop.wait(backoff)
                backoff = min(self.max_retry_wait, backoff * 2)
                continue
            if outcome == "idle":
                backoff = self.retry_wait
                self._wake.wait(self.idle_wait)
                self._wake.clear()
            elif outcome == "failed":
                self._stop.wait(backoff)
                backoff = min(self.max_retry_wait, backoff * 2)
            else:
                backoff = self.retry_wait

    def start(self, *, worker: bool = True) -> None:
        if self.bot_id is None:
            self.bootstrap()
        handler = _make_handler(self)
        self._server = _QuietServer((self.host, self.port), handler)
        self._server_thread = threading.Thread(target=self._server.serve_forever,
                                               name="webhook-http", daemon=True)
        self._server_thread.start()
        if worker:
            self._worker_thread = threading.Thread(target=self._worker_loop,
                                                   name="webhook-worker", daemon=True)
            self._worker_thread.start()

    @property
    def server_address(self):
        if self._server is None:
            raise RuntimeError("webhook server is not started")
        return self._server.server_address

    def stop(self) -> None:
        self._stop.set()
        self._wake.set()
        if self._server is not None:
            self._server.shutdown()
            self._server.server_close()
        if self._server_thread is not None:
            self._server_thread.join(timeout=5)
        if self._worker_thread is not None:
            self._worker_thread.join(timeout=5)

    def run_forever(self) -> None:
        self.start()
        try:
            while not self._stop.is_set():
                self._stop.wait(0.5)
        except KeyboardInterrupt:
            pass
        finally:
            self.stop()


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        description="Durable NexaChat Bot webhook receiver example (place behind public HTTPS)."
    )
    parser.add_argument("--base-url",
                        default=os.environ.get("NEXACHAT_BOT_API_BASE", "http://localhost:8080"),
                        help="NexaChat API origin without a path (default: http://localhost:8080)")
    parser.add_argument("--token-env", default="NEXACHAT_BOT_TOKEN",
                        help="environment variable holding the bot token (default: NEXACHAT_BOT_TOKEN)")
    parser.add_argument("--secret-env", default="NEXACHAT_BOT_WEBHOOK_SECRET",
                        help="environment variable holding the webhook secret (default: NEXACHAT_BOT_WEBHOOK_SECRET)")
    parser.add_argument("--state",
                        default=os.environ.get("NEXACHAT_BOT_STATE", "webhook-state.sqlite3"),
                        help="SQLite state file path (default: webhook-state.sqlite3)")
    parser.add_argument("--host", default="127.0.0.1",
                        help="bind address; put a public HTTPS reverse proxy in front")
    parser.add_argument("--port", type=int, default=8080, help="bind port (default: 8080)")
    parser.add_argument("--path", default="/webhook", help="webhook path (default: /webhook)")
    parser.add_argument("--log-level", default="INFO",
                        choices=["DEBUG", "INFO", "WARNING", "ERROR"])
    return parser


def main(argv=None) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)
    logging.basicConfig(level=getattr(logging, args.log_level),
                        format="%(asctime)s %(levelname)s %(name)s %(message)s")
    token = os.environ.get(args.token_env, "")
    secret = os.environ.get(args.secret_env, "")
    if not token:
        parser.error(f"set the {args.token_env} environment variable to the bot token")
    if not secret:
        parser.error(f"set the {args.secret_env} environment variable to the webhook secret")
    try:
        client = BotApiClient(args.base_url, token)
        store = WebhookStore(args.state)
        bot = WebhookBot(client, secret, store, host=args.host, port=args.port,
                         path=args.path)
        print(f"webhook receiver listening on {args.host}:{args.port}{args.path}", file=sys.stderr)
        bot.run_forever()
        return 0
    except (BotApiError, BotProtocolError) as error:
        code = getattr(error, "code", type(error).__name__)
        print(f"webhook receiver failed: {code}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
