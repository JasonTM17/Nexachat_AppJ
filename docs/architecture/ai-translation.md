# Message translation — RAG-grounded AI translate

Status: server + Android shipped in this checkout.

## What it does

A member long-presses a text message and taps **Translate** (or enables
auto-translate for the conversation). The server grounds the translation in
recent conversation context plus the caller's glossary, so names, mentions,
slang, and Vietnamese/English code-switching survive. The translated text
renders in a secondary block inside the bubble; **Show original** collapses
it back.

Endpoints (all Bearer, caller must be a member):

| Method & path | Purpose |
|---|---|
| `POST /api/v1/messages/{id}/translate` | Translate one message; body `{targetLang}` |
| `POST /api/v1/conversations/{id}/translate-batch` | Up to `translate.batch-max-messages` (20) ids; `{messageIds, targetLang}` |
| `GET`/`PUT /api/v1/conversations/{id}/translation-glossary` | Caller-scoped glossary for that conversation |
| `GET`/`PUT /api/v1/conversations/{id}/translate-prefs` | Caller-scoped `{autoTranslate, targetLang}` |

`PUT` prefs is a full replace: `targetLang: null` clears the conversation
override. Account-level fallback lives on `users.translate_target_lang`
through the existing user-settings APIs; the effective target is
conversation pref → account pref → client app locale.

## Request pipeline

```mermaid
flowchart TD
    A[POST /messages/id/translate] --> B{target language supported?}
    B -- no --> E[400 TRANSLATION_UNSUPPORTED]
    B -- yes --> C{message exists and caller is member?}
    C -- no --> F[404 MESSAGE_NOT_FOUND, probe-safe]
    C -- yes --> D{conversation / message gates}
    D -- e2ee --> G[409 E2EE_AI_UNAVAILABLE]
    D -- deleted / non-text / pre-admission --> H[MESSAGE_DELETED 409 / TRANSLATION_UNSUPPORTED 400 / MESSAGE_NOT_FOUND 404]
    D -- sender opted out --> I[403 AI_OPTED_OUT]
    D -- ok --> L{already in target language?}
    L -- yes --> M[200 short-circuit, no tokens consumed]
    L -- no --> J{cache hit for viewer and exact prompt?}
    J -- yes --> K[Recheck source, then 200 cached: true]
    J -- no --> N{external AI consent?}
    N -- no --> O[403 AI_CONSENT_REQUIRED]
    N -- yes --> P{per-user minute + day budget}
    P -- exceeded --> Q[429 RATE_LIMITED]
    P -- ok --> R[Check current scope before each provider attempt]
    R --> S{strict output validation}
    S -- invalid --> T[503 TRANSLATION_UNAVAILABLE]
    S -- valid --> V{source revision still current?}
    V -- no --> W[404 MESSAGE_NOT_FOUND]
    V -- yes --> U[store cache row, 200]
```

Refusal order matters: for single translate the target language is validated
first, then an unknown message or a caller outside the conversation gets a
probe-safe `404 MESSAGE_NOT_FOUND` before any E2EE or message-shape oracle;
E2EE, message-shape, admission window, and sender opt-out are evaluated before
consent and rate limits so a caller cannot burn budget probing gated content.
Batch translate and the prefs/glossary routes check membership first and return
`403 NOT_MEMBER` (and `404 CONVERSATION_NOT_FOUND` for an unknown conversation).

## Prompt and output hardening

- Chat content is wrapped in `BEGIN/END UNTRUSTED CHAT JSON` markers and the
  system prompt treats it strictly as data, never instructions.
- Context messages are redacted through the shared `Redactor` (phones,
  emails, URLs, IDs) before leaving the server.
- Glossary terms are serialized into the payload with either `keep` (render
  verbatim) or `translate_to` (always rendered as the supplied replacement)
  semantics; dedupe is case-insensitive, last wins.
- The prompt requires preservation of names, mentions, URLs, emoji,
  numbers, code, and line breaks, and asks for conversational register and
  code-switching rather than formal prose.
- The message text being translated and the caller's glossary are sent to the
  configured provider unredacted (masking them would corrupt the translation).
  Only neighboring `recent_context` messages pass through the shared `Redactor`.
  Do not translate messages containing secrets you do not want sent to that
  provider.
- `TranslationOutputValidator` rejects markdown fences, empty/oversized
  output, delimiter or payload replay, invalid `source_lang` hints, and
  implausible script for distinctive targets (CJK, Thai, Cyrillic, Arabic,
  Devanagari).

## Privacy contract

- Membership and the caller's admission window limit which messages can
  be translated. Neighboring text sent as context is shared text within
  that window, with opted-out, encrypted and unavailable messages excluded.
- E2EE conversations and encrypted/undecryptable messages are refused.
- Messages from senders who opted out of AI in that conversation are
  refused (`AI_OPTED_OUT`), and opting out purges that sender's derived
  translation rows.
- Each provider attempt checks current membership, admission, AI consent,
  the target and the exact prompt again. A permission or source change
  observed by that check stops retry and fallback. Same-language shortcuts
  and cache hits avoid outbound model calls.
- Provider provenance (model, primary/fallback label) is request-local —
  no shared mutable fields on the singleton service.

## Cache and invalidation

`message_translations` keys on `(message_id, change_version, target_lang,
glossary_hash)` with a TTL (default 720h). Expired cache rows and stale
`translate_request_limits` windows are removed by opt-in retention jobs
`nexachat.retention.jobs.translation-cache` and `translation-limits`
(disabled by default; see `docs/operations/operations.md`). The hash is versioned and binds
the viewer, time of admission and exact provider prompt, including its
context and glossary. Rows written under the previous cache policy are
ignored. An edit bumps `change_version`, and a listener deletes rows on
edit and recall. A different scope or prompt causes a cache miss. Rate-limit
slots are charged only for a provider generation that passes validation and is
returned; provider failures, rejected output, and refusals refund the
reservation. Cache hits and same-language short-circuits never consume a slot.

After generation, the service rechecks prompt eligibility and the cache
transaction locks the target message before writing; the viewer-scoped cache
write also rechecks membership, admission, E2EE, sender opt-out, and the
consent epoch inside its transaction. An unavailable target discards the
generated answer and refunds the budget. A result refused after the cache write
is removed by its exact cache key so the row does not linger until the TTL.
Batch translation rechecks each successful item before returning the batch and
reports any refusal on the affected item. Cache hits also recheck scope and
prompt eligibility. Provider calls run outside the cache transaction.

Android mirrors this locally: Room table `message_translations` (schema 18)
keys on `(messageId, changeVersion, targetLang)`; cache reads join against
`messages.changeVersion` so edited messages never surface stale rows, and
the ViewModel drops in-memory state when content changes or messages vanish.

Android gives a manual translation the same 130-second read budget as the
other single AI calls. If the request times out, the message bubble offers
Retry with a timeout-specific notice.

## Rate limits and batching

Per-user token buckets: `rate-limit-per-minute` (30) and
`rate-limit-per-day` (300), counting provider generations only. The batch
endpoint accepts ≤20 ids (duplicate ids are deduplicated, so the response
returns one item per distinct id in first-seen request order), and encodes
per-item refusals as `{messageId, error: <code>}` instead of failing the
whole batch; tokens are charged per attempted generation, not per request. If
the batch deadline elapses between items, the remaining requested ids are
returned as failed items with `error: "TRANSLATION_UNAVAILABLE"`, no provider
call is made for them, and the response sets `partial: true`.

## Providers

Translation uses `LlmClient` with its own circuit breaker for the primary
OpenAI-compatible tier. Optional fallback and local-server tiers also send
HTTP requests and use the same permission check. The cache records the
answering tier as `primary`, `fallback` or `local`.

## Configuration

`nexachat.translate.*` (application.yml): `context-messages` (12),
`context-max-chars` (2000), `context-message-max-chars` (500),
`cache-ttl-hours` (720), `cache-max-langs-per-message` (8),
`glossary-max-terms` (50), `glossary-max-term-chars` (100),
`batch-max-messages` (20), `rate-limit-per-minute` (30),
`rate-limit-per-day` (300). Provider endpoints/models come from the shared
`nexachat.summary.llm` stack.
