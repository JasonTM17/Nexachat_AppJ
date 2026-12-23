# Conversation RAG — "Ask this chat"

Status: server shipped (retrieval, embeddings, ask route, caches, eval benchmark); the Android Ask screen is present in this checkout.

## What it does

A member asks a question about a conversation they belong to. The server
retrieves a small, budgeted set of relevant messages and answers with one of
four modes:

| Mode | Meaning | LLM call |
|---|---|---|
| `CACHE` | The same normalized question was already answered, or an aggregation request matches a cached LLM response and its cited messages are unchanged | no |
| `NOT_FOUND` | The server found insufficient evidence, encountered a temporary failure, or could not use the current context. See `notFoundReason`. | may have been attempted |
| `EXTRACTIVE` | A lookup-like question is answered by one high-scoring message, returned verbatim with its citation | no |
| `LLM` | The retrieved, redacted, budgeted context is sent to the configured LLM | yes (only with consent) |

The route is `POST /api/v1/conversations/{id}/ask`; see
[`docs/architecture/api-contract.md`](api-contract.md) for the wire format.
A non-member receives `404 CONVERSATION_NOT_FOUND` under the default
`nexachat.hardening.p6.normalize-not-member-oracle=true` (with that flag off,
`403 NOT_MEMBER`). The opt-out routes and
`POST /api/v1/conversations/{conversationId}/ask/history/validate` return
`403 NOT_MEMBER` for non-members, and an unknown conversation is
`404 CONVERSATION_NOT_FOUND`. The Android Ask sheet can attach up to three `verifiedPriorTurns` from
earlier answers. The server verifies each receipt and its current source
permissions before using those turns. The legacy `priorTurns` field is accepted
for compatibility and its answer text is ignored.

Android keeps the question when the server returns a retryable temporary
failure. The **Retry** action respects `retryAfterSeconds` when supplied. An
answerability failure suggests adding a name, topic, or time. A response
indicating that conversation context or permission changed hides older
answers pending the receipt handling described below.

## Retrieval pipeline

1. **Candidate set.** The most recent 5,000 eligible messages of the one
   conversation (`TEXT`, `IMAGE`, `VIDEO`, `AUDIO` or `FILE`; not deleted,
   suppressed, expired or encrypted; a `TEXT` row needs non-blank content or an
   attachment) plus a pg_trgm lexical pre-filter (top 300) built from the
   folded question terms. Media rows are formatted from their placeholder,
   caption and attachment names. The trigram predicate uses the `f_unaccent`
   IMMUTABLE wrapper so it is served by `idx_msg_conv_content_trgm` (Flyway V8);
   long terms query that indexed expression directly while short terms keep the
   bounded fallback. Plain-text full-text candidates use the partial GIN index
   from V61, media/attached branches use the media-scope partial index from V82,
   and the context snapshot expiry lookup uses the matching partial index from
   V82 (`idx_messages_conv_expires_active`).
2. **Embeddings.** The question and the candidate messages are embedded with
   the selected provider. Missing vectors are indexed lazily at query time
   (bounded per request) and by a background backfill (bounded per minute).
   Similarity is computed in the JVM over the bounded candidate set; there is
   no pgvector dependency.
3. **Fusion.** BM25 lexical ranking and vector cosine ranking are fused with
   reciprocal-rank fusion (`k = 60`), then diversified with MMR
   (`lambda = 0.72`) reusing the summary engine's `Mmr`.
4. **Context.** Neighbour expansion (±2 messages) and reply-parent recovery,
   then short consecutive same-sender messages within two minutes are merged
   up to 400 characters. The context is capped at 3,000 characters by default;
   broad aggregation questions may use up to 12,000 characters (today's
   summary path can send up to 24,000).
5. **Answer.** Every citation must map to a message in the retrieved context;
   unknown indexes are dropped and an answer without a valid citation is
   rejected. The answer language follows the question.

## Embedding providers

| Provider | ID | Network | Default |
|---|---|---|---|
| Local lexical | `lexical` | none | yes |
| OpenAI-compatible / native Gemini | `openai-compatible:<model>` (for example `openai-compatible:gemini-embedding-001`) | outbound HTTPS | no |

The local provider is a deterministic 256-d hashed character-trigram + word
TF vector over accent-folded text. It works offline, costs nothing and keeps
message text inside the server.

The external provider supports two request shapes:

- `openai-compatible`: `POST {base}/embeddings` with
  `{"model", "input", "dimensions"}` and an `Authorization: Bearer` header;
- `gemini`: `POST {base}/models/{model}:embedContent` with
  `{"content":{"parts":[{"text"}]}, "outputDimensionality"}` and an
  `x-goog-api-key` header.

The base URL must be HTTPS, or loopback HTTP for local testing. The API key
is required for non-loopback hosts; a loopback endpoint (for example a local
Ollama-style server) may omit it. Without a key for a non-loopback host the
external provider is not constructed and retrieval degrades to the local
provider. The key is read from `NEXACHAT_RAG_EMBEDDING_API_KEY`, falling back to
`NEXACHAT_SUMMARY_LLM_API_KEY`. It is only placed in the request header and is
never logged, serialized or echoed in an exception.

Vectors are stored per `(message, model)` in `message_embeddings` (Flyway V9,
key widened by V48) with the provider identity in `model`; for an external
provider that identity includes
the configured model (`openai-compatible:<model>`). Only vectors whose `model`
matches the provider used for the current request are read, so a lexical
fallback never mixes spaces with an external index, and changing
`NEXACHAT_RAG_EMBEDDING_MODEL` leaves the old rows unread so they are
recomputed under the new identity. The in-memory vector cache and the ask
cache are scoped by the same identity.


External embedding providers use native batch embedding APIs where available:
OpenAI-compatible array inputs and Gemini `batchEmbedContents`, chunked by
`nexachat.rag.embedding.batch-size` (default 32). Batch-shaped rejections and
malformed successful batch bodies fall back to serial single embedding calls
for that chunk. Once a provider proves its batch shape unsupported, that
provider instance uses serial embedding for the rest of the process lifetime.
A deterministic content/shape HTTP 400 can therefore cost at most one bounded
chunk of serial retries on each ask; this accepted cost is still bounded by
the lazy cap. Transport/server failures do not fall back serially and instead
degrade the whole retrieval request to the local provider rather than
multiplying an outage across hundreds of calls. Lazy indexing prefers the
newest tail of missing candidates and is capped separately for external
providers so a cold conversation cannot fan out into hundreds of embedding
requests inside one ask. Older external vectors remain a warmup/indexing
roadmap item; offline lexical backfill and lexical retrieval continue to
provide degradation coverage.

Answer-generation calls are bounded JVM-wide by a fair semaphore
(`nexachat.rag.llm.max-concurrent`, default 8). A request that cannot acquire a
permit within `nexachat.rag.llm.bulkhead-wait-ms` degrades through the normal
extractive/NOT_FOUND path instead of queueing unbounded outbound provider work;
the rejection is counted separately from provider failures.

For lookup-like questions, reciprocal-rank position and raw vector similarity are
ordering evidence only; neither can by itself make the recent-message window
answerable. The default gate requires all essential question terms to co-occur in
one candidate. Query scaffolding is ignored, and bounded prefix/edit-distance
matching covers simple inflections and long-token typos. Vector cosine at least
0.60 can support a fuzzy-matched candidate, but cannot substitute for
compositional term evidence. A local extractive answer needs support in its own
sentence. Lookups for locations, times and settled plans require declarative
evidence. The extractor keeps the full supporting sentence for a location
lookup or a negated value, and abstains from choosing a single value when
equally supported sentences or candidate sources give different values. For a
lookup, the server checks explicit scalar claims and counts in the admitted
candidate pool before MMR removes similar messages. Conflicting claims with
full question-term coverage and comparable values return `NO_EVIDENCE`
without sending the prompt to the answer provider. Counts use the requested
unit. Approximate quantities and lower bounds may agree with a different exact
count, and an upper bound is comparable when the question asks for a maximum.
For a code with letters and digits, the extractor keeps the supporting sentence
so a numeric suffix or nearby duration cannot stand in for the complete code.
For a bound Vietnamese place lookup, recent eligible text can withdraw a
location before answer generation. An explicit removal of the same subject,
or an unambiguous direct reply withdrawing that location, removes the affected
source. A separate, still-valid assertion can answer locally. The answer
provider is skipped for this decision. This check covers observed withdrawals
in the existing recent-message window, including a recent row edited after the
location was stated.


Broad aggregation or explicit multi-message synthesis prompts such as
summaries, recaps, action-item lists, overviews, and corpus-scoped requests
for other relevant milestones bypass that lookup evidence requirement because
the whole recent context is their subject. Demonstrative event questions
("việc này diễn ra khi nào?", "buổi đó tổ chức ở đâu?") also use the broad
budget because the referent must be resolved from the conversation. Narrow
composite lookups do not bypass it merely because they are phrased
as imperatives. These thresholds are operator-tunable and
require labeled evaluation before being treated as production calibration.

When the question and conversation languages differ, provider context keeps
retrieval hits and uses roughly half the remaining character budget for recent
messages. Older messages with distinct content terms take priority over
repeated templates. Deferred messages can fill unused space in recency order.
The original text, source IDs, eligibility and context limits still apply.
The provider prompt states the question language and requires translating
quoted facts into that language even when the messages use another language.
Each supplied message includes its UTC `at` timestamp (and `edited: true` when
edited) so relative time words can be resolved; timestamps are never shown as
invented facts and stated numbers/dates must be copied exactly or expressed in a
faithful equivalent form. The prompt instructs the model to resolve
demonstratives/pronouns ("việc này", "cái đó", "còn X thì sao?") to the most
recent matching event or topic, to treat a message that states an event's
time, venue, start or organizer as answering when/where it happens, and to answer
in natural self-contained sentences. For multi-part/summary/recap/list/action-item
questions it requires the formatting inside the single `answer` string: one direct
sentence, then a newline, then up to five short grounded "• " bullet lines (at
least two when multiple items/facts exist); single-fact lookups stay bullet-free.
The prompt requires exactly one JSON object with exactly the two top-level keys
`answer` and `citations` and forbids extra keys such as `bullets`. Output
validation tolerates one optional ```json fence around that strict two-key
object, rejects extra keys, and preserves newlines and bullet lines in cleaned
answers while stripping markup, HTML and URLs. The answer language check accepts short
Vietnamese venue answers ("Hội trường A.") when Vietnamese diacritics or
vocabulary are present, while still rejecting genuinely foreign prose. When a
provider still replies in the messages' language, the same primary is retried
once with an explicit language reminder before fallback/local tiers, so a
fallback that cannot serve the deployment's region does not turn a
cross-lingual answer into `NOT_FOUND`. A rejected/invalid or ungrounded
provider answer never collapses into `NO_EVIDENCE`: it degrades through the
local extractive flow with a truthful `PROVIDER_ERROR` (retryable when an LLM
attempt was made), so grounded local evidence can still answer; a provider
error without any attempted call remains non-retryable `NO_EVIDENCE`. Provider
numeric grounding accepts faithful conversions (thousands separators,
Vietnamese number words, `k`/`tr`/`nghìn`/`triệu`, 12h↔24h clocks, `19h30`↔
`19:30`) while still rejecting invented maximal digit runs.

Provider-first answer routing is gated by
`nexachat.rag.ask.provider-first-enabled` (default `false`). With the default
false the legacy extractive-first route runs; the provider-first behavior
below applies when the switch is enabled.

Provider-first questions need at least one salient term in the admitted pool,
with up to two absent. A clear majority overlap (at least four present and two
more present than absent) also admits a paraphrase such as "Cuộc họp dự án Hoa
Mai tổ chức ở đâu?". Salient terms are cue-cleaned before counting: glued
lower-to-upper tokens are split ("nàyBuoi" becomes "này", "Buoi"),
demonstrative frames such as "việc này", "cái đó", "chuyện đó" are removed,
interrogative/clock/place scaffolding is ignored, and conservative Vietnamese
chat shorthand is expanded on whole tokens (`ko`/`k`/`hok` → `khong`, `dc` →
`duoc`, `j` → `gi`, `vs` → `voi`, `mn` → `moi nguoi`, `cx` → `cung`, `bn` →
`bao nhieu`, `h` → `gio`, `ntn` → `nhu the nao`). Longer salient terms (six or
more characters) also tolerate the same bounded prefix/edit-distance typo
matching used by the evidence gate, so one misspelled key word does not
replace the provider answer with a prefilter rejection. Broad summary, recap,
list and action-item questions (including structural list forms) and
demonstrative event questions bypass this prefilter because their subject is
the whole admitted context. A member
named naturally in the question ("Minh Khoa sẽ gửi gì?") is a soft speaker
mention: it binds only when the name resolves to one eligible sender;
otherwise the ordinary route runs. Agreement recaps ("Mọi người đã thống nhất
được những gì?") are broad questions, and duration/role phrasing ("kéo dài mấy
ngày", "bao lâu", "người phụ trách") is treated as question scaffolding so the
remaining content terms can match the messages.

Provider prompts only expose sender labels such as U1/U2. When a question names
a member whose display name is unambiguous in the prompt context, the question
sent to the provider rewrites that name to the matching label (for example
"What did Minh Khoa say…" becomes "What did U2 say…"); the validated answer is
mapped back to the visible name. Duplicate display names are left untouched.
English named questions stay on this provider-first route; only Vietnamese
natural mention forms use the soft speaker lookup. For clock times the prompt
keeps the source hour as a number (17:00 for "17 giờ", 9:00 for "9 giờ sáng")
and asks for the surrounding words to be translated, so the numeric grounding
check does not reject a faithful translation and the answer stays in the
question language.

When the admitted conversation is longer than the context budget, or a
same-language question would be rejected by the provider-first prefilter, the
server may ask the same consented LLM tier for a retrieval-only query expansion
before answering. `RagQueryExpansionService` receives only the redacted
question and target language; it returns a translation/paraphrase plus 4–8
in-conversation keywords (capped at 400 output tokens and a 5 s timeout, behind
the shared outbound bulkhead and daily token budget). If the primary cloud
target is unusable the fallback target serves the expansion, and a primary 200
response with unusable JSON gets one fallback attempt before failing closed.
Only the current question is sent
for expansion, excluding terms from earlier turns. Generated terms are trimmed
first to preserve the original question. A second retrieval pass uses local
embeddings only, with the lexical term limit raised from 8 to 16 so later
keywords reach the SQL candidate shortlist. Open/provider retrieval terms are
cue-cleaned content terms (interrogatives, clock/place/agent cues and
demonstrative frames removed) rather than the raw first eight tokens, so
question scaffolding cannot crowd out the evidence words. Expansion is skipped for broad
aggregation (which uses the larger context budget) and for receipt-verified
follow-up rewrites, where the deterministic rewriter already adds prior-turn
terms and expanding the bare follow-up added noisy generic keywords.
Reported token usage counts even for malformed expansions. The expansion never enters the answer prompt, is skipped without consent or when the deadline is short, and any
provider/parse failure silently falls back to the ordinary retrieval path.
Accepted and failed expansions are counted as `queryExpansionCalls` /
`queryExpansionFailures` in the RAG stats snapshot.

Exact and semantic answer caches partition by requester as well as conversation,
grounding policy and embedding identity. This prevents a personalized “you”
from being replayed to another member. After a
policy change, old rows expire through normal retention and are skipped by both
exact and semantic replay. Stored message vectors retain their embedding identity.

Explicit attribution such as `According to <name>, …` or
`Theo lời của <tên>, …` selects one eligible sender using the display name and
the reader's admission boundary. No match or multiple eligible senders return
`NO_EVIDENCE`. Ask ranks only that sender's messages for the rest of the
question. The attribution name is resolved before prompt construction.
Vietnamese questions also accept forms such as `Theo lời <tên>, …`,
`Theo <Tên> thì …`, and `<Tên> nhắn là …`.
With consent, the answer provider receives complete messages from the selected
sender and may return one complete source sentence with its single citation.
The server checks the quote against the redacted text actually sent. A Vietnamese
event-date lookup accepts colloquial endings such as `ngày bao nhiêu rồi` or
`mùng mấy vậy` and rejects a date attached only to a reference
event introduced by `trước` or `sau`. A date stated explicitly before the
reference can remain in its full supporting quote. A clock-time or count
lookup requires a clock value or the requested numeric unit in its evidence.
Named lookups bypass the
answer cache and recheck attribution before publication because a profile
rename can leave the message revision unchanged.

## Consent and privacy

- The external embedding provider and the LLM tier are used only when the
  requesting user has `users.ai_summary_consent = true`. Before each HTTP
  attempt, the LLM answer adapter rechecks requester consent, the authors of
  the prepared excerpts, and any verified follow-up dependencies. This also
  applies to retries and fallback. A failed permission check stops the
  prepared request without recording a provider failure. The retrieval-only
  query expansion follows the same consent, deadline, shared bulkhead and
  daily token-budget gates and sends only the redacted question and target
  language, never message text.
- Without consent, retrieval and extractive answers still work using the
  offline lexical provider; no external call is made.
- The requester’s consent is checked before reading that member’s ask-answer cache
  or joining an in-flight ask. Without consent, the request skips cache reads
  and computes locally so a member cannot receive an answer produced by an
  external-model request made under another member’s consent.
- Before responding, the server compares the consent snapshot and serializes
  the selected response while holding a shared lock on the user row. It releases
  the database transaction and connection before writing the serialized bytes
  to the HTTP response. This serialization point orders the response against
  consent changes: a revocation committed before serialization is observed and
  suppresses the answer; a revocation committed afterward is linearized after
  that response, even if a slow client receives the bytes later.
- **Per-conversation opt-out (Flyway V13).** Any member can call
  `PUT /api/v1/conversations/{id}/ai-opt-out` to exclude their own messages
  from AI processing in that conversation; `DELETE` clears it. Both are
  member-only and idempotent, and `GET` returns only the caller's own state
  (`{conversationId, aiOptOut}`); another member's choice is never exposed.
  Opted-out messages are excluded from the candidate set, lexical candidates,
  reply-parent recovery, lazy indexing and the background backfill, including
  for the offline lexical provider. Opting out also deletes the stored vectors
  for that member's messages in the conversation and cached ask answers that
  cite them.
- The ask response carries `contextOmitted`: `true` when at least one eligible
  message in the conversation is currently excluded because its author opted
  out. It is a neutral flag and never identifies the member. The local
  extractive path honors the same exclusion because it is part of the RAG
  retrieval pipeline.
- Sender-only messages are excluded from shared Ask evidence, embeddings,
  citation hashes and summary windows. The sender can still read them in
  chat. Changes confined to those messages do not advance the Ask context
  revision. Moving a message into or out of the shared source set does. The
  same revision covers every RAG-indexed media message: inserting an eligible
  `IMAGE`/`VIDEO`/`AUDIO`/`FILE` row advances the append-only sequence (so old
  exact cache keys stop matching), and editing, deleting, expiring, encrypting
  or suppressing it advances the mutation epoch (so history receipts and
  extractive answers are revalidated). V79 also bumps conversations that
  already held eligible media before the trigger covered it.
- `Redactor` masks selected details in message excerpts, the question, and
  verified recent questions and answers before they are sent to an external
  answer model. It covers patterns such as phone numbers, email addresses,
  URL paths and queries, long digit strings, and token-like strings.
- The prompt labels the conversation and question as untrusted data. The
  server limits which messages are supplied to the model and checks the
  returned citations against that context. `RagPromptInjectionGuard` blocks an
  explicit override/extraction question before retrieval (`NOT_FOUND` with
  `notFoundReason=PROMPT_INJECTION`, no provider call); malicious message
  content stays as inert data because dropping it would corrupt answers about
  that message. `RagOutputValidator` also rejects answers that echo the system
  prompt, prompt-echo fragments or untrusted-data delimiters. A model can
  still misinterpret text within its supplied context.
- Cached answers store the question hash and vector, the answer payload and
  the cited message ids/hashes. A cache hit is available only to a requester
  with account-level AI consent and is replayed only when every cited message
  still exists, is not deleted, its content hash matches, and its author has
  not opted out of AI processing in that conversation.
- Recalling a message purges the conversation's cached ask answers and deletes
  that message's stored vectors for every embedding model in the same
  transaction. Editing a message likewise deletes its stale vectors so they
  can be rebuilt only from the current text.
- Vectors are never exposed by any API. `GET /api/v1/rag/stats` returns
  aggregate counters only. This endpoint is operator telemetry restricted
  to authorized administrator phone numbers (`NEXACHAT_ADMIN_PHONES`);
  non-admin authenticated callers receive `403 FORBIDDEN`.

## Saved answers and follow-ups

Every successful answer and every `NOT_FOUND` result carries additive,
content-free guidance: `suggestedQuestions` (at most three localized ≤120-char
follow-up/rephrasing prompts from fixed templates) and `clarificationHint`
(localized explanation plus what to add when rephrasing; null on successful
answers). They never read message text or excluded/opted-out content. Operator
logs record only fixed branch outcome codes (`prefilter_rejected`,
`grounding_rejected`, `abstained`, `provider_error`, `degraded_extractive`,
`validator_invalid`) plus existing aggregate counters, never questions or
message content.

A successful Ask response can include a signed `historyReceipt` with a
maximum lifetime of 15 minutes. It binds the exact question and answer to the
requesting user, conversation, membership admission, consent epoch and
source revision. Receipts contain no answer text or source messages. The
receipt tracks the mutation epoch rather than the append-only context
sequence, so a new shared text message keeps an earlier receipt valid even
though the eligible conversation grew. Editing, recalling, expiring,
suppressing, encrypting or opting out a source advances the mutation epoch and
invalidates the receipt (`STALE`) even if its citations remain.

Confine saved answers and citation buttons to the original requester and
show them only after `POST /api/v1/conversations/{conversationId}/ask/history/validate`
returns the matching `valid` position as true. Send `{"receipts":["…"]}` with
at most eight receipts. The response is private, uses `Cache-Control: no-store`
and returns `{"valid":[true,false],"reasons":["VALID","REVOKED"]}`: one verdict
and one reason per receipt in request order. `reasons` is `VALID` for a valid
receipt, `STALE` for an authentic receipt whose context epoch moved on or that
expired, and `REVOKED` for an identity or consent mismatch, an undecodable or
forged token, or changed content from a cited speaker. Validation omits answer
text and citations, uses a separate 60/minute budget and does not contact an AI
provider. Non-members receive `403 NOT_MEMBER` and an unknown conversation
returns `404 CONVERSATION_NOT_FOUND`. Revalidate when resuming the sheet or opening
a saved source. A missing or invalid receipt leaves the draft available for
a new independent question.

To attach explicit follow-up context, send up to three `verifiedPriorTurns`
with `question`, `answer`, and `receipt` fields. Each pair must exactly match
its receipt. The service rejects stale context with `CONTEXT_CHANGED` and
checks permission again before provider attempts. Follow-up results are kept
out of shared answer caches and inherit earlier expirations. The legacy
`priorTurns` field still parses and its answer data is ignored.

## Cost controls

| Control | Default |
|---|---|
| Exact question cache | 24 h TTL. Case and whitespace are normalized, while accents and punctuation are preserved. |
| Negative cache | 10 min TTL (1–60 min configurable), capped by context expiry; only non-retryable `NO_EVIDENCE`/`LOW_SCORE`/provider-abstain outcomes; same consent epoch, language and context revision/sequence; replay as `NOT_FOUND` with `provenance.cacheType=negative`; invalidated by new/edit/recall/opt-out/E2EE/consent changes |
| Semantic cache | Aggregation requests without prior turns, cached LLM result, cosine ≥ 0.92, same model, cited messages unchanged; under the local `lexical` provider a conservative normalized token skeleton (preserving entities, numbers, time words and negation) can also match summary paraphrases |
| Cache-hit fast path | Rate-limit day/minute upserts share one CTE statement; response scope locks conversation + membership once; cached hits avoid repeated context-snapshot scans |
| Answerability gate | lookup-like questions require raw lexical or vector evidence, then fused score < 0.18 → `NOT_FOUND` |
| Extractive gate | lookup-like question and fused score ≥ 0.62 |
| Context budget | 3,000 characters (broad aggregation: up to 12,000 characters) |
| Query expansion | Only long conversations (recent text over the context budget) or same-language prefilter misses, not broad aggregation or rewritten follow-ups; one consent-gated LLM call, 5 s / 400 output-token cap, term limit 8→16 |
| Lazy indexing per request | 500 candidate messages; at most 32 new external vectors per ask |
| Background backfill | 200 messages/minute; steady-state ticks use persisted checkpoints (created/edited high-water marks) with a periodic full wrap-around sweep (1 h default, 6 h on `render`). V86 stores `rag_backfill_state`; V87 scopes the partial `messages(edited_at DESC, id DESC)` index to eligible non-deleted message types so per-conversation edit-delta scans keep their conversation-leading index. |
| Ask rate limit | 20/minute, 200/day per user |

The background backfill always indexes with the local `lexical` provider, even
when an external embedding provider is configured. It holds a PostgreSQL
advisory lock (`ScheduledAdvisoryLock`), so with several application instances
only the node that acquires the lock runs a tick. External embeddings are used
only on the consent-gated request path; the former
`NEXACHAT_HARDENING_P8_BACKFILL_EXTERNAL_ENABLED` switch has been removed and
has no effect. Operators must have a lawful basis (for example user consent)
before setting `NEXACHAT_RAG_EMBEDDING_PROVIDER=openai-compatible`.
The default `lexical` provider keeps all message text on the server.

Incremental summaries: the ask cache already avoids re-answering unchanged
questions. Merging new messages into an existing summary instead of
re-sending the whole window is a follow-up for the summary path.

## LLM provider fallback

The ask path uses the same LLM tier as summaries. The primary cloud provider
(`nexachat.summary.llm.*`) can be paired with a fallback provider
(`nexachat.summary.llm-fallback.*`), disabled by default and activated only
when its key is configured. On a primary transport error, timeout, HTTP 5xx,
HTTP 429 or an open circuit, the fallback is tried once with the same
already-redacted prompt and the same output validation; a primary 4xx other
than 429 (bad request, auth) is not retried against the fallback, and the
provider error body is never leaked. If both providers fail, the ask router
degrades to `EXTRACTIVE` or `NOT_FOUND` as before.

Successful response bodies are read under the original request deadline and
byte cap. Error bodies are discarded after reading the status, so a slow
response body cannot hold a retry or fallback indefinitely.

`usage.provider` is `primary` or `fallback` for an `LLM` answer and `null`
otherwise. `GET /api/v1/rag/stats` exposes `llmFallbackCalls` next to
`llmCalls`. A fallback call counts toward the same per-user rate limit and the
same question cache as a primary call; a cache hit never calls either provider.

## Configuration

| Configuration key | Environment variable | Default |
|---|---|---|
| `nexachat.rag.enabled` | `NEXACHAT_RAG_ENABLED` | `true` |
| `nexachat.rag.query-expansion-enabled` | `NEXACHAT_RAG_QUERY_EXPANSION_ENABLED` | `true` |
| `nexachat.rag.retrieval.broad-max-context-chars` | `NEXACHAT_RAG_BROAD_MAX_CONTEXT_CHARS` | `12000` |
| `nexachat.rag.embedding.provider` | `NEXACHAT_RAG_EMBEDDING_PROVIDER` | `lexical` |
| `nexachat.rag.embedding.mode` | `NEXACHAT_RAG_EMBEDDING_MODE` | `openai-compatible` |
| `nexachat.rag.embedding.base-url` | `NEXACHAT_RAG_EMBEDDING_BASE_URL` | — |
| `nexachat.rag.embedding.model` | `NEXACHAT_RAG_EMBEDDING_MODEL` | `gemini-embedding-001` |
| `nexachat.rag.embedding.api-key` | `NEXACHAT_RAG_EMBEDDING_API_KEY` | falls back to `NEXACHAT_SUMMARY_LLM_API_KEY` |
| `nexachat.rag.embedding.dim` | `NEXACHAT_RAG_EMBEDDING_DIM` | `256` |
| `nexachat.rag.embedding.timeout-ms` | `NEXACHAT_RAG_EMBEDDING_TIMEOUT_MS` | `20000` |
| `nexachat.rag.embedding.batch-size` | `NEXACHAT_RAG_EMBEDDING_BATCH_SIZE` | `32` |
| `nexachat.rag.retrieval.max-context-chars` | `NEXACHAT_RAG_MAX_CONTEXT_CHARS` | `3000` |
| `nexachat.rag.retrieval.not-found-threshold` | `NEXACHAT_RAG_NOT_FOUND_THRESHOLD` | `0.18` |
| `nexachat.rag.retrieval.extractive-threshold` | `NEXACHAT_RAG_EXTRACTIVE_THRESHOLD` | `0.62` |
| `nexachat.rag.retrieval.lexical-answer-min-coverage` | `NEXACHAT_RAG_LEXICAL_ANSWER_MIN_COVERAGE` | `1.0` |
| `nexachat.rag.retrieval.vector-answer-threshold` | `NEXACHAT_RAG_VECTOR_ANSWER_THRESHOLD` | `0.60` |
| `nexachat.rag.retrieval.semantic-cache-threshold` | `NEXACHAT_RAG_SEMANTIC_CACHE_THRESHOLD` | `0.92` |
| `nexachat.rag.index.lazy-limit` | `NEXACHAT_RAG_INDEX_LAZY_LIMIT` | `500` |
| `nexachat.rag.index.external-lazy-limit` | `NEXACHAT_RAG_INDEX_EXTERNAL_LAZY_LIMIT` | `32` |
| `nexachat.rag.index.backfill-rate-per-minute` | `NEXACHAT_RAG_BACKFILL_RATE_PER_MINUTE` | `200` |
| `nexachat.rag.index.backfill-interval-ms` | `NEXACHAT_RAG_BACKFILL_INTERVAL_MS` | `60000` (`1800000` on `render`) |
| `nexachat.rag.index.backfill-sweep-interval-ms` | `NEXACHAT_RAG_BACKFILL_SWEEP_INTERVAL_MS` | `3600000` (`21600000` on `render`) |
| `nexachat.rag.ask.rate-limit-per-minute` | `NEXACHAT_RAG_ASK_RATE_LIMIT_PER_MINUTE` | `20` |
| `nexachat.rag.ask.rate-limit-per-day` | `NEXACHAT_RAG_ASK_RATE_LIMIT_PER_DAY` | `200` |
| `nexachat.rag.ask.cache-ttl-hours` | `NEXACHAT_RAG_ASK_CACHE_TTL_HOURS` | `24` |
| `nexachat.rag.ask.negative-cache-ttl-minutes` | `NEXACHAT_RAG_ASK_NEGATIVE_CACHE_TTL_MINUTES` | `10` |
| `nexachat.rag.ask.single-flight-wait-ms` | `NEXACHAT_RAG_ASK_SINGLE_FLIGHT_WAIT_MS` | `110000` (clamped 1..110000; model default 100000) |
| `nexachat.rag.ask.deadline-ms` | `NEXACHAT_RAG_ASK_DEADLINE_MS` | `110000` |
| `nexachat.rag.ask.max-inline-embedding-computations` | `NEXACHAT_RAG_ASK_MAX_INLINE_EMBEDDING_COMPUTATIONS` | `500` |
| `nexachat.rag.ask.provider-first-enabled` | `NEXACHAT_RAG_PROVIDER_FIRST_ENABLED` | `false` |
| `nexachat.rag.llm.max-concurrent` | `NEXACHAT_RAG_LLM_MAX_CONCURRENT` | `8` |
| `nexachat.rag.llm.bulkhead-wait-ms` | `NEXACHAT_RAG_LLM_BULKHEAD_WAIT_MS` | `500` |
| `nexachat.hardening.p6.single-flight-follower-wait-ms` | `NEXACHAT_HARDENING_P6_SINGLE_FLIGHT_FOLLOWER_WAIT_MS` | `15000` (cap for duplicate-ask followers) |
| `nexachat.security.admin-phones` | `NEXACHAT_ADMIN_PHONES` | — (empty ⇒ stats endpoint denied to all) |
| `nexachat.summary.llm-fallback.enabled` | `NEXACHAT_SUMMARY_LLM_FALLBACK_ENABLED` | `false` |
| `nexachat.summary.llm-fallback.base-url` | `NEXACHAT_SUMMARY_LLM_FALLBACK_BASE_URL` | `https://api.deepseek.com` |
| `nexachat.summary.llm-fallback.model` | `NEXACHAT_SUMMARY_LLM_FALLBACK_MODEL` | `deepseek-chat` |
| `nexachat.summary.llm-fallback.api-key` | `NEXACHAT_SUMMARY_LLM_FALLBACK_API_KEY` | — (absent ⇒ fallback unavailable) |
| `nexachat.summary.llm-fallback.timeout-ms` | `NEXACHAT_SUMMARY_LLM_FALLBACK_TIMEOUT_MS` | `30000` |

All settings work offline with no key.

## Benchmark

`tools/rag-eval/run-benchmark.sh` runs `RagBenchmarkEvaluationTest`, a
synthetic Vietnamese + English corpus (32 conversations, 6,400 messages, 192
lookup questions with gold message ids), 192 augmented questions, 192
no-evidence questions whose facts are absent, and 96 distractor questions
against an unrelated conversation. Every no-evidence and distractor question
must return `NOT_FOUND` with no LLM call and no citation. Latest reported
result (`9b4db8b0`, 2026-12-19):

```
recall@3=1.000 recall@5=1.000 mrr=1.000 citationValidity=1.000
zeroLlm=85.0% meanInputChars=1582.9 baselineChars=7594.0 reduction=79.2%
negativeQuestions=192 negativeNotFound=1.000 negativeLlm=0 negativeCitations=0
augmentedQuestions=192 augmentedRecall@3=1.000 augmentedRecall@5=1.000 augmentedMRR=1.000
distractorQuestions=96 distractorNotFound=1.000 distractorLlm=0 distractorCitations=0
```

Targets: recall@5 ≥ 0.85 on lookup questions with the lexical provider,
≥ 40% of requests with zero LLM calls, input characters reduced by ≥ 70%
against the whole-window baseline, and 100% `NOT_FOUND` on the no-evidence and
distractor sets.
