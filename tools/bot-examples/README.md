# NexaChat bot examples

Runnable, Python 3.12 **standard-library-only** examples for the NexaChat Bot
API:

| File | Purpose |
|---|---|
| `bot_client.py` | Bounded HTTPS client for every documented Bot API POST method. |
| `polling_bot.py` | Durable SQLite polling example with returned-prefix offset ACK. |
| `webhook_bot.py` | Authenticated, durable webhook receiver with a separate reply worker. |
| `test_bot_examples.py` | Offline contract tests (no external network or credentials). |

No package install is required and no real credentials or keys are stored in
this directory. The full protocol/security reference is
[`docs/architecture/botfather-external-bots.md`](../../docs/architecture/botfather-external-bots.md).

## 1. Create a bot and obtain its token

Use the authenticated owner API (human JWT) once. Provide a fresh
`Idempotency-Key` UUID; a retry with the same operation returns
`409 TOKEN_ALREADY_ISSUED` (reconcile; do not auto-retry) and the raw token is
only in the first `201` response.

```bash
curl -sS -X POST "https://nexachat.example/api/v1/bots/me" \
  -H "Authorization: Bearer <owner-jwt>" \
  -H "Idempotency-Key: <fresh-uuid>" \
  -H "Content-Type: application/json" \
  -d '{"username":"example_bot","displayName":"Example Bot","description":"Echo example"}'
```

Put the returned token in an environment variable or secret manager. Never
commit it or write it to the example state database. Blank environment values
below are intentional; fill them from your secret store:

```bash
export NEXACHAT_BOT_API_BASE="https://nexachat.example"
export NEXACHAT_BOT_TOKEN=""
export NEXACHAT_BOT_STATE="./bot-state.sqlite3"
export NEXACHAT_BOT_WEBHOOK_SECRET=""
```

`NEXACHAT_BOT_API_BASE` is the API origin (no path). The client appends
`/api/v1/bot-api/<method>`. Only `https://` is accepted, except plain `http://`
for loopback development hosts (`localhost`, `127.0.0.1`, `::1`). The client
sends the single credential header `X-NexaChat-Bot-Token`, never `Authorization`
or query credentials, rejects redirects, uses the system TLS trust store, and
bounds request/response bodies.

PowerShell equivalent:

```powershell
$env:NEXACHAT_BOT_API_BASE = 'https://nexachat.example'
$env:NEXACHAT_BOT_TOKEN = ''
$env:NEXACHAT_BOT_STATE = '.\bot-state.sqlite3'
$env:NEXACHAT_BOT_WEBHOOK_SECRET = ''
```

## 2. Polling example

```bash
python tools/bot-examples/polling_bot.py --help
python tools/bot-examples/polling_bot.py --once --limit 100 --timeout 25
# long-running loop (Ctrl+C to stop)
python tools/bot-examples/polling_bot.py --limit 100 --timeout 25
```

Options: `--base-url`, `--token-env` (default `NEXACHAT_BOT_TOKEN`),
`--state` (default `bot-state.sqlite3`), `--limit` (1–100), `--timeout`
(0–30 seconds), `--once`, `--log-level`.

State is a SQLite database (`PRAGMA journal_mode=WAL`,
`synchronous=FULL`) keyed by bot id:

- `bot_state` stores the bot id, username, a stable instance UUID and the
  persisted `ack_offset`.
- `updates` stores each returned update's exact JSON payload, a persisted
  stable `client_message_id` UUID, the bounded reply text, completion and the
  last safe error code.

The loop persists each returned update and its reply plan **before** sending,
and persists completion/offset before the next `getUpdates` call. Offset
accounting follows the returned-prefix contract:

- Process returned updates in ascending order. A returned update is complete
  only after its reply is acknowledged by the API (or the handler intentionally
  returns no reply).
- `next_offset = max(completed returned prefix) + 1`. Numeric gaps are valid:
  if the server omitted terminal updates (expired TTL or `DROPPED`), a returned
  batch `[2, 4]` can advance straight to `5` because 1 and 3 are no longer
  returnable.
- Never acknowledge a returned unprocessed row. If 2 fails and 4 succeeds, 4 is
  recorded complete and is not re-sent, but the offset stays before 2. The
  offset advances only past the completed ascending prefix (`[2, 4]` both
  done → 5; `[2]` done, `4` failed → 3; `[2]` failed, `4` done → unchanged).
- A lost `sendMessage` response or a restart reuses the persisted
  `client_message_id` and payload; the API’s client-message idempotency returns
  the stored reply instead of creating a duplicate.

Polling is exclusive per bot (`409 BOT_POLL_CONFLICT` while another poll lease
is active). While the bot is configured for webhook delivery, `getUpdates`
returns `409 BOT_WEBHOOK_ACTIVE`; switch mode through the owner/Bot APIs before
polling. `401 BOT_TOKEN_INVALID`, `403 BOT_UNAVAILABLE` and `400
BOT_OFFSET_INVALID` are fatal and stop the loop; rate limits (`429` with
`retry_after`) and transport failures back off with bounded waits.

## 3. Webhook example

The server sends one JSON update per POST to your configured public HTTPS URL
with `X-NexaChat-Bot-Api-Secret-Token` plus HMAC-SHA256 signing and tracing headers:

| Header | Value |
|---|---|
| `X-NexaChat-Bot-Api-Secret-Token` | Configured webhook secret (constant-time verify). |
| `X-NexaChat-Webhook-Event` | `update` for real bot updates, `ping` for owner webhook tests. |
| `X-NexaChat-Bot-Id` | UUID of the bot receiving the delivery. |
| `X-NexaChat-Webhook-Delivery` | Unique UUID per delivery attempt (useful for logs/tracing). |
| `X-NexaChat-Webhook-Attempt` | 1-based attempt count (real updates only). |
| `X-NexaChat-Webhook-Timestamp` | Unix seconds when signed (verify clock skew, e.g. ±300s). |
| `X-NexaChat-Webhook-Signature-256` | `sha256=<hex>` HMAC-SHA256 over `"<timestamp>.<raw-body>"` keyed with the webhook secret. |

First configure a server-side
encryption key so the server can store the webhook secret (32 random bytes,
base64; stable across replicas, never commit a real value):

```bash
# Server environment (example only; generate and store in your secret manager)
export NEXACHAT_BOT_WEBHOOK_ENCRYPTION_KEY=""
```

A blank key keeps polling/replies usable and makes webhook configuration return
`503 BOT_WEBHOOK_KEY_MISSING`; a malformed supplied key fails startup. Then
configure delivery through the owner API or Bot API `setWebhook` with a public
HTTPS URL (port 443 or 8443; private/link-local/loopback destinations are
rejected) and a secret matching `[A-Za-z0-9_-]{1,256}`:

```bash
curl -sS -X POST "https://nexachat.example/api/v1/bot-api/setWebhook" \
  -H "X-NexaChat-Bot-Token: <bot-token>" \
  -H "Content-Type: application/json" \
  -d '{"url":"https://bots.example/webhook","secret_token":"<webhook-secret>"}'
```

Run the receiver locally and expose it through a public HTTPS reverse proxy:

```bash
export NEXACHAT_BOT_WEBHOOK_SECRET=""
python tools/bot-examples/webhook_bot.py --help
python tools/bot-examples/webhook_bot.py --host 127.0.0.1 --port 8080 --path /webhook
```

Production topology: a public HTTPS reverse proxy terminates TLS and forwards
to this plain-HTTP loopback listener. The proxy must preserve the
`X-NexaChat-Bot-Api-Secret-Token` header, enforce a body limit of 64 KiB, and
not rewrite the path. Do not expose this listener directly on plain HTTP; the
example has no private-address bypass and never disables TLS verification.

Receiver behavior:

- The secret must be configured in `NEXACHAT_BOT_WEBHOOK_SECRET`; an invalid or
  missing secret at startup is rejected. Requests with a missing, duplicate,
  oversized or wrong secret header get `401` without reading the body.
- Headers/body are bounded before parsing: exactly one
  `Content-Type: application/json`, one `Content-Length` (chunked transfer is
  rejected), and a body of at most 65,536 bytes. Unknown fields, duplicate JSON
  keys, malformed JSON and invalid UUIDs get `400`; oversize gets `413`.
- The validated update is committed to SQLite with its exact payload, a stable
  `client_message_id` and reply plan **before** `200 { "ok": true }` is sent.
  If the database write fails the receiver answers `503` so the server retries.
- Duplicate deliveries for the same `(bot_id, update_id)` also return `200` but
  create no second row. Delivery is at-least-once; this receiver deduplicates by
  bot and update id.
- A separate worker thread drains pending rows and calls `sendMessage` using the
  persisted stable `client_message_id`, reply text, chat/message references and
  update id. A lost HTTP response, crash or restart retries the same row and
  UUID; the API idempotency prevents duplicate replies. Rows remain durable
  until `2xx` from `sendMessage`.
- Access/default request logging is suppressed; the receiver logs only safe
  events, update ids, message ids and safe error codes — never the secret,
  token, request body or message text.

## 4. Tests and verification

```bash
python tools/bot-examples/polling_bot.py --help
python tools/bot-examples/webhook_bot.py --help
python -m unittest discover -s tools/bot-examples -p test_bot_examples.py -v
```

The contract tests cover every Bot API method/path/header/body, exact
envelopes, error behavior, UUID/int64 handling, request body bounds, returned
prefix gaps, unprocessed-row ACK blocking, lost response and restart replay,
webhook secret/header/body checks, durable-before-2xx failure behavior,
duplicate delivery, background worker dedup and secret/token log redaction. They
use only loopback servers and injected transports; no real bot, token, webhook
destination or external network is contacted.
