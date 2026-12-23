#!/usr/bin/env python3
"""Durable returned-prefix polling example for the NexaChat Bot API.

State lives in SQLite before any reply is attempted and before the next
``getUpdates`` request: each update row keeps its exact payload, stable
``client_message_id`` and completion flag. ``getUpdates`` offset accounting
follows the server contract: after processing a returned ascending batch, the
next offset is ``max(completed returned prefix) + 1``. Numeric gaps where the
server omitted terminal rows (TTL/DROPPED) do not stall progress, while a
returned but unprocessed row stops the ACK before it and is never acknowledged
past even if a later returned row completed out of order.

A lost ``sendMessage`` response is safe: the persisted stable client UUID makes
the retry idempotent, and a restart reloads the same payload/UUID/offset.
"""

from __future__ import annotations

import argparse
from contextlib import contextmanager
import json
import logging
import os
import sqlite3
import sys
import threading
import time
import uuid
from datetime import datetime, timezone

from bot_client import (
    BotApiClient,
    BotApiError,
    BotProtocolError,
    BotTransportError,
)

FATAL_CODES = frozenset({"BOT_TOKEN_INVALID", "BOT_UNAVAILABLE", "BOT_OFFSET_INVALID"})
MAX_REPLY_CODEPOINTS = 4096
MAX_REPLY_UTF16_UNITS = 10_000
LOG = logging.getLogger("bot_examples.polling")


def _now() -> str:
    return datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def bound_reply(text: str | None) -> str | None:
    """Clamp a reply to the Bot API 4096-codepoint / 10000-UTF-16-unit bounds."""
    if not isinstance(text, str) or not text:
        return None
    text = text[:MAX_REPLY_CODEPOINTS]
    while len(text) > 1 and len(text.encode("utf-16-le")) // 2 > MAX_REPLY_UTF16_UNITS:
        text = text[:-1]
    return text or None


def default_reply_handler(update: dict) -> str | None:
    """A small echo/help handler used by the runnable polling example."""
    message = update["message"]
    text = message.get("text")
    if not isinstance(text, str):
        return None
    command = message.get("command")
    if isinstance(command, dict):
        name = command.get("name", "")
        arguments = command.get("arguments", "")
        if name == "echo":
            reply = arguments if isinstance(arguments, str) and arguments else "(empty)"
        elif name == "help":
            reply = "Commands: /echo <text>"
        else:
            reply = f"Unknown command: /{name}"
    else:
        reply = f"Echo: {text}"
    return bound_reply(reply)


def validate_update(update) -> tuple[int, dict]:
    """Validate the documented snake_case Update envelope returned by getUpdates."""
    if not isinstance(update, dict):
        raise BotProtocolError("update entry must be an object")
    update_id = update.get("update_id")
    if isinstance(update_id, bool) or not isinstance(update_id, int) or update_id < 0:
        raise BotProtocolError("update_id must be a non-negative integer")
    message = update.get("message")
    if not isinstance(message, dict):
        raise BotProtocolError("update.message must be an object")
    for field in ("message_id",):
        value = message.get(field)
        try:
            uuid.UUID(str(value))
        except (ValueError, TypeError, AttributeError):
            raise BotProtocolError(f"update.message.{field} must be a UUID") from None
    chat = message.get("chat")
    if not isinstance(chat, dict):
        raise BotProtocolError("update.message.chat must be an object")
    try:
        uuid.UUID(str(chat.get("id")))
    except (ValueError, TypeError, AttributeError):
        raise BotProtocolError("update.message.chat.id must be a UUID") from None
    if chat.get("type") not in ("direct", "group"):
        raise BotProtocolError("update.message.chat.type must be direct or group")
    sender = message.get("from")
    if not isinstance(sender, dict) or not isinstance(sender.get("id"), str):
        raise BotProtocolError("update.message.from must carry id/display_name")
    if not isinstance(sender.get("display_name"), str):
        raise BotProtocolError("update.message.from.display_name must be a string")
    if isinstance(message.get("date"), bool) or not isinstance(message.get("date"), int):
        raise BotProtocolError("update.message.date must be an integer")
    if not isinstance(message.get("text"), str):
        raise BotProtocolError("update.message.text must be a string")
    return update_id, update


class PollingState:
    """SQLite durable store for one or more bot ids: offset, payload, UUID, completion."""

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
                    ack_offset INTEGER NOT NULL DEFAULT 0,
                    updated_at TEXT NOT NULL
                )
            """)
            connection.execute("""
                CREATE TABLE IF NOT EXISTS updates (
                    bot_id TEXT NOT NULL,
                    update_id INTEGER NOT NULL,
                    payload TEXT NOT NULL,
                    client_message_id TEXT NOT NULL,
                    reply_text TEXT,
                    completed INTEGER NOT NULL DEFAULT 0,
                    sent_message_id TEXT,
                    last_error TEXT,
                    updated_at TEXT NOT NULL,
                    PRIMARY KEY (bot_id, update_id)
                )
            """)

    def ensure_bot(self, bot_id: str, username: str | None = None) -> tuple[str, int]:
        with self._lock, self._connection() as connection:
            row = connection.execute(
                "SELECT username, instance_id, ack_offset FROM bot_state WHERE bot_id = ?",
                (bot_id,),
            ).fetchone()
            if row is None:
                instance_id = str(uuid.uuid4())
                connection.execute(
                    "INSERT INTO bot_state (bot_id, username, instance_id, ack_offset, updated_at)"
                    " VALUES (?, ?, ?, 0, ?)",
                    (bot_id, username, instance_id, _now()),
                )
                return instance_id, 0
            if username and not row["username"]:
                connection.execute(
                    "UPDATE bot_state SET username = ?, updated_at = ? WHERE bot_id = ?",
                    (username, _now(), bot_id),
                )
            return row["instance_id"], int(row["ack_offset"])

    def get_ack_offset(self, bot_id: str) -> int:
        with self._lock, self._connection() as connection:
            row = connection.execute(
                "SELECT ack_offset FROM bot_state WHERE bot_id = ?", (bot_id,)
            ).fetchone()
            return int(row["ack_offset"]) if row else 0

    def advance_offset(self, bot_id: str, offset: int) -> int:
        with self._lock, self._connection() as connection:
            connection.execute(
                "UPDATE bot_state SET ack_offset = MAX(ack_offset, ?), updated_at = ?"
                " WHERE bot_id = ?",
                (offset, _now(), bot_id),
            )
            row = connection.execute(
                "SELECT ack_offset FROM bot_state WHERE bot_id = ?", (bot_id,)
            ).fetchone()
            return int(row["ack_offset"]) if row else 0

    def store_update(self, bot_id: str, update: dict) -> dict:
        update_id = update["update_id"]
        payload = json.dumps(update, ensure_ascii=False, separators=(",", ":"))
        with self._lock, self._connection() as connection:
            connection.execute(
                "INSERT OR IGNORE INTO updates"
                " (bot_id, update_id, payload, client_message_id, completed, updated_at)"
                " VALUES (?, ?, ?, ?, 0, ?)",
                (bot_id, update_id, payload, str(uuid.uuid4()), _now()),
            )
            row = connection.execute(
                "SELECT * FROM updates WHERE bot_id = ? AND update_id = ?",
                (bot_id, update_id),
            ).fetchone()
            return dict(row)

    def set_reply_text(self, bot_id: str, update_id: int, reply_text: str | None) -> None:
        with self._lock, self._connection() as connection:
            connection.execute(
                "UPDATE updates SET reply_text = ?, updated_at = ?"
                " WHERE bot_id = ? AND update_id = ?",
                (reply_text, _now(), bot_id, update_id),
            )

    def mark_failed(self, bot_id: str, update_id: int, error_code: str) -> None:
        with self._lock, self._connection() as connection:
            connection.execute(
                "UPDATE updates SET last_error = ?, updated_at = ?"
                " WHERE bot_id = ? AND update_id = ? AND completed = 0",
                (error_code, _now(), bot_id, update_id),
            )

    def mark_completed(self, bot_id: str, update_id: int,
                       sent_message_id: str | None = None) -> None:
        with self._lock, self._connection() as connection:
            connection.execute(
                "UPDATE updates SET completed = 1, sent_message_id = ?, last_error = NULL,"
                " updated_at = ? WHERE bot_id = ? AND update_id = ?",
                (sent_message_id, _now(), bot_id, update_id),
            )

    def get_update(self, bot_id: str, update_id: int) -> dict | None:
        with self._lock, self._connection() as connection:
            row = connection.execute(
                "SELECT * FROM updates WHERE bot_id = ? AND update_id = ?",
                (bot_id, update_id),
            ).fetchone()
            return dict(row) if row else None


class PollingBot:
    """Poll loop implementing the returned-prefix offset contract."""

    def __init__(self, client, state: PollingState, *, handler=None, logger=None,
                 sleep=time.sleep, limit: int = 100, timeout: int = 25) -> None:
        self.client = client
        self.state = state
        self.handler = handler or default_reply_handler
        self.log = logger or LOG
        self._sleep = sleep
        self.limit = limit
        self.timeout = timeout
        self.bot_id: str | None = None
        self.username: str | None = None

    def bootstrap(self) -> str:
        me = self.client.get_me()
        try:
            bot_id = str(uuid.UUID(str(me.get("id"))))
        except (ValueError, TypeError, AttributeError):
            raise BotProtocolError("getMe result is missing a UUID id") from None
        username = me.get("username") if isinstance(me.get("username"), str) else None
        self.bot_id = bot_id
        self.username = username
        instance_id, _ = self.state.ensure_bot(bot_id, username)
        self.log.info("polling bootstrap bot_id=%s username=%s instance_id=%s",
                      bot_id, username, instance_id)
        return bot_id

    def _require_bot(self) -> str:
        if self.bot_id is None:
            return self.bootstrap()
        return self.bot_id

    def poll_once(self) -> int:
        bot_id = self._require_bot()
        offset = self.state.get_ack_offset(bot_id)
        updates = self.client.get_updates(offset=offset, limit=self.limit,
                                          timeout=self.timeout)
        if not isinstance(updates, list):
            raise BotProtocolError("getUpdates result must be an array")
        return self.process_updates(updates)

    def process_updates(self, updates: list) -> int:
        """Persist and process one ascending returned batch; return the next offset."""
        bot_id = self._require_bot()
        parsed = [validate_update(entry) for entry in updates]
        parsed.sort(key=lambda item: item[0])

        # 1. Durable enrollment before any reply attempt.
        for update_id, update in parsed:
            row = self.state.store_update(bot_id, update)
            if row["reply_text"] is None and not row["completed"]:
                reply = self.handler(update)
                if reply is not None:
                    reply = bound_reply(reply)
                self.state.set_reply_text(bot_id, update_id, reply)

        # 2. Process each returned row in ascending order. A failure leaves the
        #    row incomplete; later rows may still complete, but the ACK prefix
        #    below stops before the first unprocessed returned row.
        for update_id, update in parsed:
            row = self.state.get_update(bot_id, update_id)
            if row is None or row["completed"]:
                continue
            if row["reply_text"] is None:
                self.state.mark_completed(bot_id, update_id)
                self.log.info("update_ignored update_id=%s", update_id)
                continue
            message = update["message"]
            try:
                result = self.client.send_message(
                    chat_id=message["chat"]["id"],
                    text=row["reply_text"],
                    source_update_id=update_id,
                    reply_to_message_id=message["message_id"],
                    client_message_id=row["client_message_id"],
                )
            except BotApiError as error:
                self.state.mark_failed(bot_id, update_id, error.code)
                self.log.warning("reply_failed update_id=%s code=%s", update_id, error.code)
                continue
            except BotTransportError as error:
                self.state.mark_failed(bot_id, update_id, error.safe_code)
                self.log.warning("reply_transport_failed update_id=%s code=%s",
                                 update_id, error.safe_code)
                continue
            except BotProtocolError as error:
                self.state.mark_failed(bot_id, update_id, "PROTOCOL_ERROR")
                self.log.warning("reply_protocol_failed update_id=%s error=%s",
                                 update_id, type(error).__name__)
                continue
            message_id = result.get("message_id") if isinstance(result, dict) else None
            self.state.mark_completed(bot_id, update_id, str(message_id) if message_id else None)
            self.log.info("reply_sent update_id=%s message_id=%s", update_id, message_id)

        # 3. ACK only the completed ascending returned prefix. Numeric gaps from
        #    server-omitted terminal rows are allowed: we advance from each
        #    completed returned update_id, never requiring arithmetic adjacency.
        ack = self.state.get_ack_offset(bot_id)
        next_offset = ack
        for update_id, _ in parsed:
            row = self.state.get_update(bot_id, update_id)
            if row is not None and row["completed"]:
                next_offset = max(next_offset, update_id + 1)
            else:
                break
        if next_offset > ack:
            self.state.advance_offset(bot_id, next_offset)
            self.log.info("offset_advanced offset=%s", next_offset)
        return self.state.get_ack_offset(bot_id)

    def run(self, *, once: bool = False, max_cycles: int | None = None,
            stop_event: threading.Event | None = None) -> None:
        self.bootstrap()
        cycles = 0
        backoff = 1.0
        while True:
            if stop_event is not None and stop_event.is_set():
                return
            try:
                self.poll_once()
                backoff = 1.0
            except BotApiError as error:
                if error.code in FATAL_CODES:
                    raise
                if once:
                    raise
                delay = error.retry_after if error.retry_after else backoff
                self.log.warning("poll_api_error code=%s retry_in=%ss", error.code, delay)
                self._sleep(min(300.0, max(1.0, float(delay))))
                backoff = min(30.0, backoff * 2)
                cycles += 1
                if max_cycles is not None and cycles >= max_cycles:
                    return
                continue
            except BotTransportError as error:
                if once:
                    raise
                self.log.warning("poll_transport_error code=%s retry_in=%ss",
                                 error.safe_code, backoff)
                self._sleep(backoff)
                backoff = min(30.0, backoff * 2)
                cycles += 1
                if max_cycles is not None and cycles >= max_cycles:
                    return
                continue
            cycles += 1
            if once or (max_cycles is not None and cycles >= max_cycles):
                return


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        description="Durable NexaChat Bot API polling example (SQLite returned-prefix offset)."
    )
    parser.add_argument("--base-url",
                        default=os.environ.get("NEXACHAT_BOT_API_BASE", "http://localhost:8080"),
                        help="NexaChat API origin without a path (default: http://localhost:8080)")
    parser.add_argument("--token-env", default="NEXACHAT_BOT_TOKEN",
                        help="environment variable holding the bot token (default: NEXACHAT_BOT_TOKEN)")
    parser.add_argument("--state",
                        default=os.environ.get("NEXACHAT_BOT_STATE", "bot-state.sqlite3"),
                        help="SQLite state file path (default: bot-state.sqlite3)")
    parser.add_argument("--limit", type=int, default=100, help="getUpdates limit 1..100")
    parser.add_argument("--timeout", type=int, default=25, help="long-poll timeout 0..30 seconds")
    parser.add_argument("--once", action="store_true", help="run one poll cycle and exit")
    parser.add_argument("--log-level", default="INFO",
                        choices=["DEBUG", "INFO", "WARNING", "ERROR"])
    return parser


def main(argv=None) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)
    logging.basicConfig(level=getattr(logging, args.log_level),
                        format="%(asctime)s %(levelname)s %(name)s %(message)s")
    token = os.environ.get(args.token_env, "")
    if not token:
        parser.error(f"set the {args.token_env} environment variable to the bot token")
    try:
        client = BotApiClient(args.base_url, token)
        state = PollingState(args.state)
        bot = PollingBot(client, state, limit=args.limit, timeout=args.timeout)
        bot.run(once=args.once)
        return 0
    except BotApiError as error:
        print(f"polling failed: {error.status} {error.code}", file=sys.stderr)
        return 2
    except BotProtocolError as error:
        print(f"polling failed: {type(error).__name__}: {error}", file=sys.stderr)
        return 2
    except KeyboardInterrupt:
        return 130


if __name__ == "__main__":
    raise SystemExit(main())
