#!/usr/bin/env python3
"""Bounded, stdlib-only client for the NexaChat Bot API (snake_case POST methods).

The client sends exactly one credential header, ``X-NexaChat-Bot-Token``; it
never places credentials in the URL, never uses ``Authorization``, refuses
redirects and non-loopback plain HTTP, verifies TLS with the system trust
store, bounds request/response sizes and raises safe protocol errors. Token
and webhook secret values are never included in exception text or ``repr``.
"""

from __future__ import annotations

import json
import re
import socket
import ssl
import urllib.error
import urllib.parse
import urllib.request
import uuid

API_PREFIX = "/api/v1/bot-api"
TOKEN_HEADER = "X-NexaChat-Bot-Token"
MAX_GENERAL_BODY_BYTES = 64 * 1024
MAX_COMMAND_BODY_BYTES = 512 * 1024
MAX_RESPONSE_BYTES = 2 * 1024 * 1024
MAX_TOKEN_LENGTH = 256
SECRET_PATTERN = re.compile(r"^[A-Za-z0-9_-]{1,256}$")
LOOPBACK_HOSTS = frozenset({"localhost", "127.0.0.1", "::1"})
INT64_MIN = -(2**63)
INT64_MAX = 2**63 - 1
DEFAULT_TIMEOUT_SECONDS = 15.0


class BotProtocolError(Exception):
    """The server returned a response outside the documented Bot API envelope."""


class BotTransportError(BotProtocolError):
    """The request could not be completed at the transport boundary."""

    safe_code = "TRANSPORT_ERROR"


class BotApiError(Exception):
    """A documented ``{ok:false, ...}`` Bot API error, with no secret material."""

    def __init__(self, status: int, code: str, description: str,
                 parameters: dict | None = None) -> None:
        self.status = int(status)
        self.error_code = int(status)
        self.code = code
        self.description = description
        self.parameters = dict(parameters or {})
        retry = self.parameters.get("retry_after")
        self.retry_after = retry if isinstance(retry, int) and not isinstance(retry, bool) else None
        super().__init__(f"Bot API error {self.status} {self.code}: {self.description}")

    @property
    def safe_code(self) -> str:
        return self.code


class _NoRedirectHandler(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):  # noqa: D401
        raise urllib.error.HTTPError(req.full_url, code, "redirects are not allowed", headers, fp)


def _read_bounded(stream, max_bytes: int) -> bytes:
    data = stream.read(max_bytes + 1)
    if data is None:
        return b""
    if len(data) > max_bytes:
        raise BotProtocolError(f"Bot API response exceeds the {max_bytes}-byte bound")
    return data


def _opener() -> urllib.request.OpenerDirector:
    # The default HTTPS handler verifies certificates against the system trust
    # store. ProxyHandler({}) disables environment-proxy routing; redirects are
    # refused outright so credentials never follow a redirect.
    context = ssl.create_default_context()
    return urllib.request.build_opener(
        urllib.request.ProxyHandler({}),
        urllib.request.HTTPSHandler(context=context),
        urllib.request.HTTPHandler(),
        _NoRedirectHandler(),
    )


def default_transport(url: str, headers: dict[str, str], body: bytes, timeout: float,
                      max_response_bytes: int) -> tuple[int, bytes]:
    """POST ``body`` and return ``(status, response_bytes)`` with bounded reads."""
    request = urllib.request.Request(url, data=body, headers=headers, method="POST")
    try:
        with _opener().open(request, timeout=timeout) as response:
            return response.status, _read_bounded(response, max_response_bytes)
    except urllib.error.HTTPError as error:
        # HTTPError is also a file-like response; read its bounded error body.
        return error.code, _read_bounded(error, max_response_bytes)


def _validate_base_url(base_url: str) -> str:
    if not isinstance(base_url, str) or not base_url.strip():
        raise ValueError("base URL must be a non-empty string")
    parsed = urllib.parse.urlsplit(base_url.strip())
    if parsed.scheme not in ("https", "http"):
        raise ValueError("base URL must use https")
    if not parsed.hostname:
        raise ValueError("base URL must include a host")
    if parsed.username is not None or parsed.password is not None:
        raise ValueError("base URL must not include userinfo")
    if parsed.query or parsed.fragment:
        raise ValueError("base URL must not include a query or fragment")
    if parsed.path not in ("", "/"):
        raise ValueError("base URL must be an origin without a path (the client appends the Bot API prefix)")
    host = parsed.hostname.lower()
    if parsed.scheme == "http" and host not in LOOPBACK_HOSTS:
        raise ValueError("plain http is allowed only for loopback development hosts")
    netloc = host if parsed.port is None else f"{host}:{parsed.port}"
    if ":" in host and not host.startswith("["):
        netloc = f"[{host}]" if parsed.port is None else f"[{host}]:{parsed.port}"
    return f"{parsed.scheme}://{netloc}"


def _validate_token(token: str) -> str:
    if not isinstance(token, str) or not token:
        raise ValueError("bot token must be a non-empty string")
    if len(token) > MAX_TOKEN_LENGTH or token != token.strip():
        raise ValueError("bot token is malformed")
    return token


def _canonical_uuid(value, field: str) -> str:
    if isinstance(value, uuid.UUID):
        return str(value)
    if not isinstance(value, str):
        raise ValueError(f"{field} must be a UUID string")
    try:
        return str(uuid.UUID(value))
    except (ValueError, AttributeError):
        raise ValueError(f"{field} must be a UUID") from None


def _int64(value, field: str) -> int:
    if isinstance(value, bool) or not isinstance(value, int):
        raise ValueError(f"{field} must be a 64-bit integer")
    if value < INT64_MIN or value > INT64_MAX:
        raise ValueError(f"{field} must fit in a signed 64-bit integer")
    return value


def _encode_payload(payload: dict, body_limit: int) -> bytes:
    body = json.dumps(payload, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    if len(body) > body_limit:
        raise BotProtocolError(
            f"request body of {len(body)} bytes exceeds the {body_limit}-byte limit"
        )
    return body


class BotApiClient:
    """Exact snake_case Bot API methods over a bounded POST transport."""

    def __init__(self, base_url: str, token: str, *, timeout: float = DEFAULT_TIMEOUT_SECONDS,
                 max_response_bytes: int = MAX_RESPONSE_BYTES, transport=None) -> None:
        self.base_url = _validate_base_url(base_url)
        self._token = _validate_token(token)
        if timeout <= 0:
            raise ValueError("timeout must be positive")
        self.timeout = float(timeout)
        self.max_response_bytes = int(max_response_bytes)
        self._transport = transport or default_transport

    def __repr__(self) -> str:
        return f"BotApiClient(base_url={self.base_url!r}, token=<redacted>)"

    def _scrub(self, text: str) -> str:
        token = self._token
        if token and token in text:
            return text.replace(token, "<redacted>")
        return text

    def _post(self, method: str, payload: dict, *, body_limit: int = MAX_GENERAL_BODY_BYTES,
              timeout: float | None = None):
        url = f"{self.base_url}{API_PREFIX}/{method}"
        body = _encode_payload(payload, body_limit)
        headers = {
            "Content-Type": "application/json",
            "Accept": "application/json",
            "User-Agent": "nexachat-bot-example/1.0",
            TOKEN_HEADER: self._token,
        }
        try:
            status, response_body = self._transport(
                url, headers, body, timeout if timeout is not None else self.timeout,
                self.max_response_bytes,
            )
        except BotProtocolError:
            raise
        except (OSError, socket.timeout, TimeoutError, urllib.error.URLError) as failure:
            raise BotTransportError(
                f"Bot API transport failure for {method}: {type(failure).__name__}"
            ) from None

        try:
            document = json.loads(response_body.decode("utf-8"))
        except (UnicodeDecodeError, json.JSONDecodeError):
            raise BotProtocolError(
                f"Bot API {method} returned a non-JSON response (HTTP {status})"
            ) from None
        if not isinstance(document, dict):
            raise BotProtocolError(f"Bot API {method} response must be a JSON object")

        ok = document.get("ok")
        if ok is True:
            if not (200 <= int(status) < 300):
                raise BotProtocolError(f"Bot API {method} returned ok=true with HTTP {status}")
            if "result" not in document:
                raise BotProtocolError(f"Bot API {method} success envelope has no result")
            return document["result"]
        if ok is False:
            code = document.get("code")
            description = document.get("description")
            error_code = document.get("error_code")
            if (not isinstance(code, str) or not isinstance(description, str)
                    or isinstance(error_code, bool) or not isinstance(error_code, int)):
                raise BotProtocolError(f"Bot API {method} error envelope is malformed")
            if error_code != int(status):
                raise BotProtocolError(
                    f"Bot API {method} error_code {error_code} does not match HTTP {status}"
                )
            parameters = document.get("parameters")
            if parameters is not None and not isinstance(parameters, dict):
                raise BotProtocolError(f"Bot API {method} parameters must be an object")
            retry = (parameters or {}).get("retry_after")
            if retry is not None and (isinstance(retry, bool) or not isinstance(retry, int)):
                raise BotProtocolError(f"Bot API {method} parameters.retry_after must be an integer")
            raise BotApiError(int(error_code), code, self._scrub(description), parameters or {})
        raise BotProtocolError(f"Bot API {method} envelope field 'ok' must be boolean")

    # -- Bot API methods -------------------------------------------------

    def get_me(self) -> dict:
        result = self._post("getMe", {})
        if not isinstance(result, dict):
            raise BotProtocolError("getMe result must be an object")
        return result

    def get_updates(self, *, offset: int | None = None, limit: int | None = None,
                    timeout: int | None = None) -> list:
        payload: dict = {}
        if offset is not None:
            offset = _int64(offset, "offset")
            if offset < 0:
                raise ValueError("offset must be non-negative")
            payload["offset"] = offset
        if limit is not None:
            if isinstance(limit, bool) or not isinstance(limit, int) or not 1 <= limit <= 100:
                raise ValueError("limit must be between 1 and 100")
            payload["limit"] = limit
        if timeout is not None:
            if isinstance(timeout, bool) or not isinstance(timeout, int) or not 0 <= timeout <= 30:
                raise ValueError("timeout must be between 0 and 30 seconds")
            payload["timeout"] = timeout
        request_timeout = max(self.timeout, (timeout or 0) + 10.0)
        result = self._post("getUpdates", payload, timeout=request_timeout)
        if not isinstance(result, list):
            raise BotProtocolError("getUpdates result must be an array")
        return result

    def send_message(self, *, chat_id, text: str, source_update_id: int,
                     reply_to_message_id, client_message_id) -> dict:
        if not isinstance(text, str) or not text:
            raise ValueError("text must be a non-empty string")
        payload = {
            "chat_id": _canonical_uuid(chat_id, "chat_id"),
            "text": text,
            "source_update_id": _int64(source_update_id, "source_update_id"),
            "reply_to_message_id": _canonical_uuid(reply_to_message_id, "reply_to_message_id"),
            "client_message_id": _canonical_uuid(client_message_id, "client_message_id"),
        }
        result = self._post("sendMessage", payload)
        if not isinstance(result, dict):
            raise BotProtocolError("sendMessage result must be an object")
        return result

    def set_my_commands(self, commands) -> bool:
        if not isinstance(commands, list):
            raise ValueError("commands must be a list")
        normalized = []
        for item in commands:
            if not isinstance(item, dict):
                raise ValueError("each command must be an object")
            unknown = set(item) - {"command", "description", "usage_suffix"}
            if unknown:
                raise ValueError(f"unsupported command field(s): {sorted(unknown)}")
            entry = {"command": item.get("command"), "description": item.get("description")}
            if item.get("usage_suffix") is not None:
                entry["usage_suffix"] = item["usage_suffix"]
            normalized.append(entry)
        result = self._post("setMyCommands", {"commands": normalized},
                            body_limit=MAX_COMMAND_BODY_BYTES)
        if result is not True:
            raise BotProtocolError("setMyCommands result must be true")
        return True

    def get_my_commands(self) -> list:
        result = self._post("getMyCommands", {})
        if not isinstance(result, list):
            raise BotProtocolError("getMyCommands result must be an array")
        return result

    def delete_my_commands(self) -> bool:
        result = self._post("deleteMyCommands", {})
        if result is not True:
            raise BotProtocolError("deleteMyCommands result must be true")
        return True

    def set_webhook(self, *, url: str, secret_token: str | None = None,
                    drop_pending_updates: bool | None = None) -> bool:
        if not isinstance(url, str):
            raise ValueError("url must be a string")
        payload: dict = {"url": url}
        if secret_token is not None:
            if not isinstance(secret_token, str) or not SECRET_PATTERN.match(secret_token):
                raise ValueError("secret_token must match [A-Za-z0-9_-]{1,256}")
            payload["secret_token"] = secret_token
        if drop_pending_updates is not None:
            if not isinstance(drop_pending_updates, bool):
                raise ValueError("drop_pending_updates must be boolean")
            payload["drop_pending_updates"] = drop_pending_updates
        result = self._post("setWebhook", payload)
        if result is not True:
            raise BotProtocolError("setWebhook result must be true")
        return True

    def delete_webhook(self, *, drop_pending_updates: bool | None = None) -> bool:
        payload: dict = {}
        if drop_pending_updates is not None:
            if not isinstance(drop_pending_updates, bool):
                raise ValueError("drop_pending_updates must be boolean")
            payload["drop_pending_updates"] = drop_pending_updates
        result = self._post("deleteWebhook", payload)
        if result is not True:
            raise BotProtocolError("deleteWebhook result must be true")
        return True

    def get_webhook_info(self) -> dict:
        result = self._post("getWebhookInfo", {})
        if not isinstance(result, dict):
            raise BotProtocolError("getWebhookInfo result must be an object")
        return result
