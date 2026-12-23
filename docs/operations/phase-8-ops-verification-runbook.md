# Phase 8 Ops Verification Runbook (Owner-Gated Production Switches)

This runbook captures the operator verification checklist before flipping any paid or destructive environment variables in `render.yaml` on Render Free + Azure Database for PostgreSQL Flexible Server 18.7 + shared Azure Blob Storage (the legacy Supabase S3 bucket retains historical files only; Neon Serverless is optional/legacy standalone only and not the production database).

## 1. Pre-Switch Verification Checklist

| Feature / Env Var | Current Safe Default (`render.yaml`) | Owner Action Required Before Enabling | Verification Gate |
|---|---|---|---|
| **Push Notifications (`FCM_ENABLED`)** | `false` | Provision `FCM_PROJECT_ID`, `FCM_SERVICE_ACCOUNT_JSON` on Render and `GOOGLE_SERVICES_JSON` in GitHub Secrets for APK builds; verify startup with real credentials (`FcmTokenProvider` fails closed on missing credentials). | Check `/actuator/health/readiness` and send test chat push after deploy. |
| **Retention Live Deletion (`NEXACHAT_RETENTION_DRY_RUN`)** | `true` | Run at least one scheduled sweep or `/api/v1/admin/overview` check with `dry-run=true`, inspect candidate counts in logs (`message_tombstones`, `refresh_tokens`, `message_summaries`, `rag_ask_cache`), then flip to `false`. | Confirm zero unexpected tombstones queued before live delete. |
| **Avatar Sweep (`NEXACHAT_AVATAR_SWEEP_DRY_RUN`)** | `true` | Review orphaned avatar counts for the active storage provider (Azure Blob in production) under `dry-run=true` before setting `false`. | Confirm live active avatar keys are untouched. |
| **External LLM Primary (`NEXACHAT_SUMMARY_LLM_ENABLED`)** | `false` | Configure `NEXACHAT_SUMMARY_LLM_API_KEY`; note daily per-user token budget defaults to `50,000` tokens (`NEXACHAT_HARDENING_P6_DAILY_USER_TOKEN_BUDGET`) and cross-lane shared concurrency bulkhead is `2` permits (`NEXACHAT_HARDENING_P6_LLM_PERMITS`). | Run live `LlmSummary` + `Ask` smoke test on an opted-in test user; monitor `/api/v1/admin/rag/stats`. |
| **DeepSeek Fallback Model (`NEXACHAT_SUMMARY_LLM_FALLBACK_ENABLED`)** | `false` | Before enabling `NEXACHAT_SUMMARY_LLM_FALLBACK_ENABLED=true`, verify the configured `NEXACHAT_SUMMARY_LLM_FALLBACK_MODEL` (`deepseek-chat` default) against your live DeepSeek API account model list and confirm positive balance. | Confirm HTTP 200 on `/chat/completions` against `https://api.deepseek.com` with your account key. |
| **External Embedding Backfill (retired)** | — | `NEXACHAT_HARDENING_P8_BACKFILL_EXTERNAL_ENABLED` was removed and has no effect: `RagEmbeddingService.backfill()` always indexes with the local `lexical` provider and never sends message text to an external provider. External embeddings run only on the consent-gated request path. | Confirm `/api/v1/admin/rag/stats` `embeddingFailures == 0`. |

## 2. Database & Memory Verification

1. **PostgreSQL Migrations (`V58`–`V61`)**:
   - `V58__rate_quota_counters.sql`: persistent daily/hourly quotas and daily AI token cap (`rate_quota_counters`).
   - `V59__perf_indexes.sql`: conversation/message creation, notifications, feed post/comment indexes.
   - `V60__rag_context_watermark.sql`: split `ai_context_version` (mutation/revocation epoch) vs `ai_context_seq` (shared inserts).
   - `V61__rag_fts_hybrid.sql`: partial GIN index `idx_messages_rag_fts_simple_unaccent` using immutable `public.f_unaccent` (`V8`).
   - Verify with PostgreSQL query:
     ```sql
     SELECT indexname, indexdef FROM pg_indexes
     WHERE tablename = 'messages' AND indexname = 'idx_messages_rag_fts_simple_unaccent';
     ```
2. **Render 512 MB Container Memory Budget (`render.yaml:48-58`)**:
   - `JAVA_OPTS` keeps `-XX:MaxRAMPercentage=50.0 -XX:+UseSerialGC -XX:MaxMetaspaceSize=192m -Xss512k -XX:TieredStopAtLevel=1 -XX:+ExitOnOutOfMemoryError -XX:SharedArchiveFile=/app/application.jsa`.
   - Shared `LlmBulkhead` (`2` permits, `1s` fail-fast `503 Retry-After: 1`) + `15s` single-flight follower waits + `10`-item/`60s` `translateBatch` bounds protect Tomcat's 20-thread pool from AI stall saturation.
   - `AdminOverviewService.uploadsBytes()` aggregates `message_attachments` + `public_images` via SQL when `NEXACHAT_STORAGE_PROVIDER` is `s3` or `azure` (no full object-store list walk).

## 3. Local & CI RAG Quality Gates

Run both offline RAG evaluation harnesses before merging changes to `rag/`:

```sh
./nexachat/tools/rag-eval/run-benchmark.sh
./nexachat/tools/rag-eval/run-matrix.sh
```
