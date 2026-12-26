# Operations

This guide covers the single-node Compose demo and the repository's local CI
checks. Compose reads its settings from the ignored root `.env` file; use
`.env.example` as a placeholder-only template and replace the password and JWT
secret before starting the stack. Do not commit `.env` or signing files.

## Temporary API maintenance during writer-incompatible migrations

Set `NEXACHAT_MAINTENANCE_ONLY=true` only on a replica being drained. This starts
a small HTTP listener on `PORT` (default 8080) without Spring, database access,
scheduled tasks or Flyway. Only GET `/actuator/health/liveness` returns 200.
Other requests return 503 with Retry-After. Verify the maintenance header and
wait for the old replica to terminate. Stop all remaining writers and verify
the final encrypted backup before starting the migrated primary. Unset the
flag or set it to false and redeploy the same revision on the drained replica.
Check full health and schema before promoting the website. Never restart a
pre-V74 writer against V74 or newer, or a pre-V76 avatar sweep after covers
are in use.

## Configuration

Boolean feature flags and `*.enabled` settings (for example `FCM_ENABLED`,
`NEXACHAT_RAG_ENABLED`) must be exactly `true` or `false` in the environment or
`.env` file. Use these literal values consistently across Compose and Spring Boot.

| Variable | Required in production | Compose default | Placeholder example |
|---|---|---|---|
| `DATABASE_URL` | Yes outside Compose; Compose supplies a default | `jdbc:postgresql://db:5432/nexachat` | `jdbc:postgresql://db:5432/nexachat` |
| `DATABASE_USER` | Yes | None; set in `.env` | `nexachat` |
| `DATABASE_PASSWORD` | Yes | None; set in `.env` | `replace-with-a-local-only-password` |
| `JWT_SECRET` | Yes; at least 32 UTF-8 bytes, not the repository development value, at least 8 distinct characters | None; set in `.env` | `replace-with-at-least-32-random-characters-before-running` |
| `STORAGE_ROOT` | Required in production when provider is `local`; optional for `s3`/`azure` | `/app/data/uploads` | `/app/data/uploads` |
| `NEXACHAT_STORAGE_PROVIDER` | No (`local`, `s3`, or `azure`) | `local` | `local` |
| `NEXACHAT_STORAGE_S3_ENDPOINT` | Yes when provider is `s3` | Empty | Not shown |
| `NEXACHAT_STORAGE_S3_REGION` | Used when provider is `s3` | `auto` | `auto` |
| `NEXACHAT_STORAGE_S3_BUCKET` | Yes when provider is `s3` | Empty | Not shown |
| `NEXACHAT_STORAGE_S3_ACCESS_KEY_ID` | Yes when provider is `s3`; secret store | Empty | Not shown |
| `NEXACHAT_STORAGE_S3_SECRET_ACCESS_KEY` | Yes when provider is `s3`; secret store | Empty | Not shown |
| `NEXACHAT_STORAGE_AZURE_ENDPOINT` | No (defaults to `https://<account-name>.blob.core.windows.net`) | Empty | Not shown |
| `NEXACHAT_STORAGE_AZURE_ACCOUNT_NAME` | Yes when provider is `azure` | Empty | Not shown |
| `NEXACHAT_STORAGE_AZURE_ACCOUNT_KEY` | Yes when provider is `azure`; secret store | Empty | Not shown |
| `NEXACHAT_STORAGE_AZURE_CONTAINER` | Yes when provider is `azure` | Empty | Not shown |
| `NEXACHAT_STORAGE_S3_API_CALL_TIMEOUT` | No (overall S3 call deadline, including retries) | `60s` | `60s` |
| `NEXACHAT_STORAGE_S3_API_CALL_ATTEMPT_TIMEOUT` | No (one S3 attempt; must not exceed the call deadline) | `30s` | `30s` |
| `NEXACHAT_STORAGE_S3_CONNECTION_TIMEOUT` | No (S3 TCP connect deadline) | `5s` | `5s` |
| `NEXACHAT_STORAGE_S3_SOCKET_TIMEOUT` | No (S3 socket read-inactivity deadline) | `30s` | `30s` |
| `NEXACHAT_MULTIPART_TEMP_DIR` | No (multipart scratch directory; empty keeps the servlet-container temp directory) | Empty | `/app/data/multipart` |
| `MANAGEMENT_SERVER_PORT` | No (opt-in loopback isolation; shares API port 8080 by default) | Empty | `8081` |
| `MANAGEMENT_SERVER_ADDRESS` | No (bind address for management server) | Empty | `127.0.0.1` |
| `MANAGEMENT_EXPOSURE` | No (actuator endpoints to expose) | `health` | `health,metrics,prometheus` |
| `MANAGEMENT_DISK_THRESHOLD` | No (local disk warning threshold; does not measure an S3 bucket) | `1GB` | `1GB` |
| `NEXACHAT_CORS_ALLOWED_ORIGINS` | No (comma-separated browser origins; empty admits no web caller) | Empty | `https://web.nexachat.com` |
| `NEXACHAT_ADMIN_ALLOWED_ORIGINS` | No (comma-separated browser origins of the admin console for `/api/v1/admin/**` and admin login/refresh; empty blocks every cross-origin admin caller) | Empty | `https://nexachat.io.vn` |
| `NEXACHAT_MAIL_PROVIDER` | No (required only to enable recovery-email delivery; `smtp`, `resend`, or empty to disable) | Empty | `smtp` |
| `MAIL_SMTP_HOST` | No (when SMTP is selected) | `smtp.gmail.com` | `smtp.gmail.com` |
| `MAIL_SMTP_PORT` | No (when SMTP is selected; STARTTLS required) | `587` | `587` |
| `MAIL_SMTP_USERNAME` | No (when SMTP is selected) | Empty | Gmail account name |
| `MAIL_SMTP_PASSWORD` | No (when SMTP is selected; keep in `.env` or deployment secret store) | Empty | Gmail app password |
| `MAIL_FROM` | No (sender address when SMTP is selected) | Empty | `NexaChat <mail@example.com>` |
| `RESEND_API_KEY` | No (when Resend is selected; deployment secret store) | Empty | Not shown |
| `RESEND_FROM` | No (sender on a verified domain when Resend is selected) | Empty | `NexaChat <no-reply@example.com>` |
| `NEXACHAT_ADMIN_EMAILS` | No (comma-separated verified emails with the same operator-telemetry access as `NEXACHAT_ADMIN_PHONES`, subject to staff-role check) | Empty | `owner@example.com` |
| `NEXACHAT_ADMIN_PHONES` | No (comma-separated admin E.164 phones; startup bootstrap promotes operator-seeded accounts, and staff-role accounts with these phones/verified emails may read `/api/v1/rag/stats` and non-health actuator endpoints) | Empty | `+84900000001` |
| `NEXACHAT_MAX_JSON_BODY_BYTES` | No (ceiling for JSON request bodies) | `1048576` (1 MiB) | `1048576` |
| `NEXACHAT_VALIDITY_CACHE_TTL_SECONDS` | No (validity cache TTL in seconds, `0` reads current validity from PostgreSQL) | `60` | `0` on a shared primary |
| `NEXACHAT_TRUSTED_PROXY_CIDRS` | No (comma-separated CIDRs/exact IPs of reverse proxies that may set `X-Forwarded-For`; empty = rate limits always use the socket peer; keep it to the exact proxy hop, never a broad RFC1918 range) | Empty | `127.0.0.1/32` (exact local Caddy hop; add `::1/128` or the specific Docker bridge subnet only if that is the real peer) |
| `NEXACHAT_CLIENT_IP_HEADER` | No (header read for the client address when the peer is a trusted proxy; `X-Forwarded-For` is read right to left) | `X-Forwarded-For` | `CF-Connecting-IP` |
| `NEXACHAT_VERCEL_ORIGIN_SECRET` | No (32+ byte shared secret or comma-separated rotation pair; Vercel's `site/vercel.json` route sets `X-NexaChat-Origin-Secret` on `/api/*` rewrites, and Render uses Vercel's `X-Vercel-Forwarded-For` visitor address only when it matches) | Empty | Same value in Vercel Production and Render |
| `NEXACHAT_AUTH_SIGN_IN_BUDGET_MAX_FAILURES` | No (shared per-account failed-sign-in budget on `/auth/login`; `429 SIGN_IN_LOCKED` when exhausted, reset by a successful sign-in; values below 1 fail startup) | `10` | `10` |
| `NEXACHAT_AUTH_SIGN_IN_BUDGET_WINDOW_SECONDS` | No (refill window for the per-account budget; refills greedily, one attempt per `window/max-failures` after a drain) | `900` (15 min) | `900` |
| `NEXACHAT_GOOGLE_SIGNIN_ENABLED` | No (optional "Sign in with Google"; all Google routes answer 404 while off) | `false` | `false` |
| `NEXACHAT_GOOGLE_WEB_CLIENT_ID` | Yes when Google sign-in is enabled; startup fails closed without it | Empty | `<id>.apps.googleusercontent.com` |
| `NEXACHAT_GOOGLE_ANDROID_CLIENT_IDS` | Yes when Google sign-in is enabled (comma-separated Android OAuth client IDs trusted as token `azp`) | Empty while disabled | `<id>.apps.googleusercontent.com` |
| `NEXACHAT_GOOGLE_SIGNIN_ISSUER` | No (comma-separated exact ID-token `iss` allow-list; blank or empty fails startup) | `accounts.google.com,https://accounts.google.com` | `accounts.google.com,https://accounts.google.com` |
| `NEXACHAT_GOOGLE_JWKS_URI` | No (Google's rotating public keys; override only for tests) | `https://www.googleapis.com/oauth2/v3/certs` | `https://www.googleapis.com/oauth2/v3/certs` |
| `NEXACHAT_GOOGLE_NONCE_TTL_SECONDS` | No (single-use sign-in nonce lifetime) | `300` | `300` |
| `NEXACHAT_E2EE_V1_ACTIVATION_ENABLED` | No (fallback gate for newly enabling E2EE in a direct chat when no explicit runtime policy override exists; V102 sets `activation_enabled=true` in `e2ee_settings` by default; not a kill switch - see [docs/architecture/e2ee.md](../architecture/e2ee.md)) | `false` | `false` |
| `FCM_ENABLED` | No (optional push notifications) | `false` | `false` (set `true` only with valid credentials) |
| `FCM_PROJECT_ID` | Yes when `FCM_ENABLED=true` or the Firebase bridge is enabled | Empty | `your-firebase-project-id` |
| `FCM_SERVICE_ACCOUNT_JSON` | Yes when `FCM_ENABLED=true` or the Firebase bridge is enabled | Empty | Inline service-account JSON or a path to the key file |
| `FCM_TOKEN_URI` | No (local testing only) | Empty (Google token endpoint) | `https://oauth2.googleapis.com/token` |
| `FCM_API_URL` | No (local testing only) | Empty (Google FCM endpoint) | `https://fcm.googleapis.com/v1/projects/<id>/messages:send` |
| `FCM_CONNECT_TIMEOUT_SECONDS` | No | `5` | `5` |
| `FCM_READ_TIMEOUT_SECONDS` | No | `10` | `10` |
| `FCM_MAX_RETRIES` | No | `2` | `2` |
| `FCM_RETRY_BASE_DELAY_MS` | No | `200` | `200` |
| `FIREBASE_REALTIME_ENABLED` | No (opt-in Firebase Auth bridge) | `false` | `false` |
| `FIREBASE_DATABASE_URL` | Required when the bridge is enabled | Empty (bridge stays disabled) | `https://<database>.<region>.firebasedatabase.app` |
| `FIREBASE_REALTIME_DEFAULT` | No (reserved rollout default) | `stomp` | `stomp` |
| `FIREBASE_CALL_STATUS_ENABLED` | No (project call status to Firebase RTDB; requires `FIREBASE_REALTIME_ENABLED=true` and `FIREBASE_DATABASE_URL`) | `false` | `false` |
| `FIREBASE_CONNECT_TIMEOUT_SECONDS` | No | `5` | `5` |
| `FIREBASE_READ_TIMEOUT_SECONDS` | No | `10` | `10` |
| `NEXACHAT_SUMMARY_LLM_ENABLED` | No (optional external summary LLM) | `false` | `false` |
| `NEXACHAT_SUMMARY_LLM_BASE_URL` | Yes when summary LLM enabled | `https://generativelanguage.googleapis.com/v1beta/openai` | `https://generativelanguage.googleapis.com/v1beta/openai` |
| `NEXACHAT_SUMMARY_LLM_MODEL` | Yes when summary LLM enabled | `gemini-3.1-flash-lite` | `gemini-3.1-flash-lite` |
| `NEXACHAT_SUMMARY_LLM_API_KEY` | Yes when summary LLM enabled | None | `your-gemini-api-key` |
| `NEXACHAT_SUMMARY_LLM_TIMEOUT_MS` | No | `30000` | `30000` |
| `NEXACHAT_SUMMARY_LLM_MAX_INPUT_CHARS` | No | `24000` | `24000` |
| `NEXACHAT_SUMMARY_LLM_MAX_OUTPUT_TOKENS` | No | `4000` | `4000` |
| `NEXACHAT_SUMMARY_LLM_FALLBACK_ENABLED` | No (optional fallback cloud LLM) | `false` | `false` |
| `NEXACHAT_SUMMARY_LLM_FALLBACK_BASE_URL` | Yes when fallback LLM enabled | `https://api.deepseek.com` | `https://api.deepseek.com` |
| `NEXACHAT_SUMMARY_LLM_FALLBACK_MODEL` | Yes when fallback LLM enabled | `deepseek-chat` | `deepseek-chat` |
| `NEXACHAT_SUMMARY_LLM_FALLBACK_API_KEY` | Yes when fallback LLM enabled | None | `your-deepseek-api-key` |
| `NEXACHAT_SUMMARY_LLM_FALLBACK_TIMEOUT_MS` | No | `30000` | `30000` |
| `NEXACHAT_SUMMARY_LOCAL_LLM_ENABLED` | No (optional local Ollama/vLLM tier) | `false` | `false` |
| `NEXACHAT_SUMMARY_LOCAL_LLM_BASE_URL` | No | `http://host.docker.internal:11434/v1` | `http://host.docker.internal:11434/v1` |
| `NEXACHAT_SUMMARY_LOCAL_LLM_MODEL` | No | `qwen2.5:3b` | `qwen2.5:3b` |
| `NEXACHAT_SUMMARY_LOCAL_LLM_API_KEY` | No | `local-ollama` | `local-ollama` |
| `NEXACHAT_SUMMARY_LOCAL_LLM_TIMEOUT_MS` | No | `60000` | `60000` |
| `NEXACHAT_RAG_ENABLED` | No (optional conversation RAG) | `true` | `true` |
| `NEXACHAT_RAG_EMBEDDING_PROVIDER` | No | `lexical` | `lexical` (or `openai-compatible`) |
| `NEXACHAT_RAG_ASK_PROVIDER_FIRST_ENABLED` | No (provider-first answer routing; `false` keeps legacy extractive-first routing) | `false` | `false` |
| `NEXACHAT_RAG_ASK_DEADLINE_MS` | No (server ask deadline, kept below Android's 130 s read timeout) | `110000` | `110000` |
| `NEXACHAT_RAG_ASK_SINGLE_FLIGHT_WAIT_MS` | No (duplicate-question follower wait, bounded by the ask deadline) | `110000` | `110000` |
| `NEXACHAT_RAG_BACKFILL_SWEEP_INTERVAL_MS` | No (periodic full wrap-around RAG backfill sweep; incremental/edited passes still run each `NEXACHAT_RAG_BACKFILL_INTERVAL_MS`) | `3600000` | `21600000` |

Translation provider calls share the `NEXACHAT_SUMMARY_LLM_*` stack (primary,
fallback and local timeouts/models/keys); translation-specific bounds use
`NEXACHAT_TRANSLATE_*` (`application.yml` `nexachat.translate.*`). Expired
translation cache rows and stale request windows are deleted only when global
retention, dry-run off and the specific job flags are all enabled
(`NEXACHAT_RETENTION_ENABLED=true`, `NEXACHAT_RETENTION_DRY_RUN=false`,
`NEXACHAT_RETENTION_TRANSLATION_CACHE_ENABLED=true`,
`NEXACHAT_RETENTION_TRANSLATION_LIMITS_ENABLED=true`).

Summary and ask requests spend the configured LLM tier timeouts sequentially
within one client call, so `NEXACHAT_SUMMARY_LLM_TIMEOUT_MS` +
`NEXACHAT_SUMMARY_LLM_FALLBACK_TIMEOUT_MS` + `NEXACHAT_SUMMARY_LOCAL_LLM_TIMEOUT_MS`
must sum below the Android AI read timeout of 130 s
(`AiRequestTimeoutInterceptor`); the defaults (30 + 30 + 60 s) leave headroom.
The `deepseek-chat` fallback model keeps completion inside the 4000-token output budget; do not switch to a reasoning-mode model such as `deepseek-flash` without raising that budget and handling `reasoning_content`.

### Android app-update metadata and release webhook

`GET /api/social/v1/config` exposes `appUpdate` from the static
`nexachat.social.app-update.*` environment values (`NEXACHAT_APP_UPDATE_*`) and
live metadata persisted in `app_update_announcements` (V97) by the signed
release webhook. `NEXACHAT_APP_UPDATE_ENABLED` is the master switch (default
`false`). The unified release publisher
(`.github/workflows/publish-release.yml`) calls the webhook after publishing a
GitHub Release so update metadata advances without a restart or environment
edit.

| Variable | Purpose | Default |
|---|---|---|
| `NEXACHAT_APP_UPDATE_WEBHOOK_SECRET` | Shared HMAC-SHA256 secret for `POST /api/v1/internal/app-update/publish`; must match the GitHub Actions secret `APP_UPDATE_WEBHOOK_SECRET`. Blank disables the endpoint fail-closed (`503 WEBHOOK_NOT_CONFIGURED`). | Empty |
| `NEXACHAT_APP_UPDATE_WEBHOOK_ALLOWED_APK_PREFIX` | Required HTTPS prefix for accepted `apkUrl` payloads. | `https://github.com/JasonTM17/Nexachat_AppJ/releases/download/` |
| `NEXACHAT_APP_UPDATE_WEBHOOK_MAX_CLOCK_SKEW_SECONDS` | Allowed difference between `X-NexaChat-Timestamp` and server time; older timestamps return `401 INVALID_TIMESTAMP`. | `300` |
| `NEXACHAT_APP_UPDATE_ENABLED` | Master switch for exposing `appUpdate` and accepting live metadata. | `false` |
| `NEXACHAT_APP_UPDATE_LATEST_VERSION_CODE`, `NEXACHAT_APP_UPDATE_LATEST_VERSION_NAME`, `NEXACHAT_APP_UPDATE_MIN_SUPPORTED_VERSION_CODE`, `NEXACHAT_APP_UPDATE_RELEASED_AT`, `NEXACHAT_APP_UPDATE_GRACE_PERIOD_DAYS`, `NEXACHAT_APP_UPDATE_APK_URL`, `NEXACHAT_APP_UPDATE_SHA256`, `NEXACHAT_APP_UPDATE_RELEASE_NOTES` | Static fallback metadata (also seeded by `render.yaml`). Live webhook-persisted metadata wins when its version code is equal or newer. | Disabled/empty (`GRACE_PERIOD_DAYS=15`) |

The GitHub Actions secrets are `APP_UPDATE_WEBHOOK_URL` (for example
`https://api.nexachat.io.vn/api/v1/internal/app-update/publish`) and
`APP_UPDATE_WEBHOOK_SECRET`; `publish-release.yml`'s `notify` job logs a notice
and skips the webhook when either is unset. A transient webhook failure is
retried by re-running the failed `notify` job only. Manual fallback,
`tools/release/notify_app_update_webhook.py`, and static env-only recovery are
documented in
[release-checklist.md](../release/release-checklist.md#4-production-release-sequence).

### Production database timeouts (Hikari/Flyway)

The `prod` profile bounds pooled statements and lock waits with Hikari
`connection-init-sql`: `NEXACHAT_DB_STATEMENT_TIMEOUT_MS` (default `10000`)
and `NEXACHAT_DB_LOCK_TIMEOUT_MS` (default `3000`). Flyway in `prod` uses its
own direct connection (`DATABASE_URL`/`DATABASE_USER`/`DATABASE_PASSWORD`) with
`init-sqls` disabling both timeouts so long DDL is not cut off and session
`SET` values do not leak into pooled connections. Existing `render` profile
pool overrides remain unchanged; retention jobs set their own longer
`SET LOCAL statement_timeout` where needed.

### Recovery email delivery

Recovery-email delivery is disabled when `NEXACHAT_MAIL_PROVIDER` is empty.
Authenticated add/change-email requests then return `503 MAIL_UNAVAILABLE`; the
public password-reset and account-deletion request endpoints keep their neutral
`202 {}` response and send no message. Select `smtp` or `resend` to enable one
provider. Each security code goes out as one message written in the language of
the request (`Accept-Language`: Vietnamese for `vi`, English otherwise). Resend
delivery uses a five-second connect and eight-second read timeout, sends an
`Idempotency-Key` per code, and retries once after a rate limit, a server error
or a network failure; a rejected message is not retried. A failed delivery
withdraws the code, and logs carry only the status and Resend's error name.
Actuator readiness does not probe the SMTP/Resend provider; delivery failures
are handled by the recovery endpoints and generic application logs.

For a small deployment, Gmail SMTP uses `smtp.gmail.com:587` with STARTTLS
required. Set `MAIL_SMTP_USERNAME`, `MAIL_SMTP_PASSWORD`, and `MAIL_FROM`; keep
the Gmail app password only in the ignored local `.env` or the deployment secret
store. Gmail limits daily sends, so switch to a verified-domain sender such as
Resend before increasing volume.

For Resend, verify the sending domain first, then set
`NEXACHAT_MAIL_PROVIDER=resend`, `RESEND_FROM` to an address on that domain, and
`RESEND_API_KEY` in the deployment secret store. To rotate the key, put the
replacement in the secret store, deploy and verify delivery in a controlled
environment, then revoke the old key. Never place SMTP passwords or Resend
keys in source control or logs. OTPs are short-lived, and the application logs
do not include codes, recipient addresses, phone numbers, or provider keys.

#### Local development with Mailpit

To test OTP emails locally without external provider credentials, run [Mailpit](https://github.com/axllent/mailpit):

```bash
docker run -d --name mailpit -p 127.0.0.1:1025:1025 -p 127.0.0.1:8025:8025 axllent/mailpit:v1.35.1
```

Configure `.env`:
```properties
NEXACHAT_MAIL_PROVIDER=smtp
MAIL_SMTP_HOST=localhost
MAIL_SMTP_PORT=1025
MAIL_SMTP_USERNAME=
MAIL_SMTP_PASSWORD=
MAIL_FROM=noreply@nexachat.io.vn
```

Open `http://localhost:8025` to view delivered OTP emails for email verification, password reset, and web account deletion.

The Compose app uses `db:5432` on the private Compose network. A server started
directly with Maven on the host uses `localhost:5433` from `application.yml`;
if overriding environment variables for that process, use the host address.
The database stores its initial role/password in the named volume on first
initialization, so changing `DATABASE_PASSWORD` alone does not rotate an
already-initialized database role.

### Production profile

Compose starts the app with `SPRING_PROFILES_ACTIVE=prod,json-logs`. In
`server/src/main/resources/application-prod.yml` the prod profile also:

- has no defaults for `DATABASE_URL`, `DATABASE_USER`, `DATABASE_PASSWORD`,
  or `JWT_SECRET` (startup fails if one is unset); provider `local` also
  requires `STORAGE_ROOT`, provider `s3` requires its endpoint, bucket,
  access key ID and secret access key, and provider `azure` requires the
  account name, account key and container (the endpoint is optional),
- validates Flyway checksums (`validate-on-migrate: true`) and turns
  `spring.jpa.open-in-view` off,
- caps Hikari at 10 connections per instance (size the pool against the
  Flexible Server SKU's `max_connections`, leaving headroom for Flyway/direct
  connections and the 5-connection Render backup) and enables gzip response
  compression,
- keeps only `/actuator/health` exposed; the Compose and image health checks
  probe its `liveness` group, while `readiness` covers `db`, `flyway`,
  `diskSpace` and `refreshReplay`.

The `server/Dockerfile` runs as the non-root `nexachat` user and adds
`-XX:+ExitOnOutOfMemoryError` to `JAVA_OPTS`, so a container is replaced rather
than left alive after an OOM. A JVM OOM logs
`Terminating due to java.lang.OutOfMemoryError: <pool>` and exits with code 3
(Render `server_failed` events report `nonZeroExit: 3`); a cgroup kill reports
exit code 137.

The default Compose `app` service uses a read-only root filesystem: uploads
persist only on the `app-uploads` volume mounted at `/app/data`, and a
`tmpfs` at `/tmp` (uid/gid `10001`) covers JVM and multipart scratch I/O.
`cap_drop: [ALL]`, `security_opt: [no-new-privileges:true]`, and
`stop_grace_period: 25s` (above the prod graceful-shutdown budget of 20s) apply
to the app container. The Postgres service image is pinned by the linux/amd64
manifest digest in `docker-compose.yml` (not the floating `postgres:16-alpine`
tag). **ARM64 hosts** (Apple Silicon or Linux aarch64) cannot run that digest as
written: Docker pulls a platform-specific manifest, so `docker compose up` fails
unless you change the pin (for example use the multi-arch index digest from the
registry, pin the `linux/arm64` manifest for that tag, or set `platform:
linux/amd64` on the `db` service and accept QEMU emulation).

The Compose `app` service declares `deploy.resources.limits` of **2 CPUs** and
**2G RAM** plus the cgroup hardening above. On a plain `docker compose up`
without Swarm, those limits are not always enforced the same way as on a cluster;
this repository has **not** re-measured effective limits with `docker stats`.
Treat the YAML values as a starting budget and tune for your host before
production.

The Compose template also bounds container logs with the `json-file` driver
(`max-size: "10m"`, `max-file: "5"`) on both `app` and `db`. The live Azure VM
runs an untracked compose override, so verify the running container with
`docker inspect nexachat-app --format '{{json .HostConfig.LogConfig}}'`
([deploy-azure.md](deploy-azure.md) §3) and apply the same block there if the
limits are missing.

### File storage

`NEXACHAT_STORAGE_PROVIDER` defaults to `local`, which stores files under
`STORAGE_ROOT`. Supported providers are `local`, `s3` (S3-compatible) and
`azure` (Azure Blob Storage). For `s3`, configure
`NEXACHAT_STORAGE_S3_ENDPOINT`, `NEXACHAT_STORAGE_S3_BUCKET`,
`NEXACHAT_STORAGE_S3_ACCESS_KEY_ID`, and
`NEXACHAT_STORAGE_S3_SECRET_ACCESS_KEY`. For `azure`, configure
`NEXACHAT_STORAGE_AZURE_ACCOUNT_NAME`,
`NEXACHAT_STORAGE_AZURE_ACCOUNT_KEY`, and
`NEXACHAT_STORAGE_AZURE_CONTAINER`; `NEXACHAT_STORAGE_AZURE_ENDPOINT` is
optional and defaults to `https://<account-name>.blob.core.windows.net`.

The deployed production topology uses **Azure Blob Storage**
(`NEXACHAT_STORAGE_PROVIDER=azure` in `render.yaml`; a private container shared
with the primary Azure API). New uploads go to Azure. The former **Supabase
Storage** S3-compatible bucket (region `ap-southeast-1`, private, path-style)
retains historical files only. **Cloudflare R2** is a supported `s3`
alternative using region `auto` and endpoint
`https://<account-id>.r2.cloudflarestorage.com`. Keep S3/Azure credentials in
the runtime secret store. The server enforces path-style requests
(`forcePathStyle(true)`) for `s3` and keeps buckets/containers private.

Multipart parts are written to disk before the controller runs
(`spring.servlet.multipart.file-size-threshold: 0B`). They go to
`NEXACHAT_MULTIPART_TEMP_DIR` when set, otherwise to the servlet container's
temp directory (Tomcat's `work/` directory under its base). A configured
directory is created at boot and probe-written by the runtime user, so an
unwritable mount fails startup instead of the first upload. The container
deletes every part when the request ends, on success, a validation error, a
storage failure, and a client abort. Object-store calls are bounded by
`NEXACHAT_STORAGE_S3_API_CALL_TIMEOUT`,
`NEXACHAT_STORAGE_S3_API_CALL_ATTEMPT_TIMEOUT`,
`NEXACHAT_STORAGE_S3_CONNECTION_TIMEOUT` and
`NEXACHAT_STORAGE_S3_SOCKET_TIMEOUT` (defaults `60s`, `30s`, `5s`, `30s`);
the attempt deadline may not exceed the call deadline, and non-positive
values fail startup.

Downloads continue through `/api/v1/files/{key}` after the server's existing
authorization checks; responses do not contain a bucket/storage-provider URL.
The avatar orphan sweep lists `avatars/` objects through the configured active
provider (paginated S3 ListObjectsV2 calls for `s3`, paginated container list
requests for `azure`, local directory listing for `local`).
The Compose `app-uploads` volume is used only by the `local` provider.

### Feature configuration and retention

The V12–V20 feature flags, rate limits and ceilings are listed in
[`docs/architecture/api-contract.md`](../architecture/api-contract.md#operational-notes). The operational
schedulers and retention windows are:

| Property | Default | Meaning |
|---|---|---|
| `nexachat.reminders.enabled` | `true` | Enables the reminder due-time poll (`ReminderScheduler`). |
| `nexachat.reminders.poll-interval-ms` | `1000` | Reminder poll cadence. |
| `nexachat.reminders.initial-delay-ms` | `5000` | First poll delay after startup. |
| `nexachat.reminders.batch-size` | `10` | Due reminders claimed per poll. |
| `nexachat.reminders.claim-lease-seconds` | `600` | Claim lease; a crashed claim becomes due again after this. |
| `nexachat.reminders.push-timeout-ms` | `10000` | Reminder FCM fan-out timeout. |
| `nexachat.sync.reaction-retention-days` | `30` | Reaction-event retention horizon for delta sync; purged only when `NEXACHAT_RETENTION_REACTION_EVENTS_ENABLED=true` (see [Data retention and cleanup](#data-retention-and-cleanup)). |
| `nexachat.sync.max-reaction-updates` | `200` | Reaction events scanned per conversation per delta request. |
| `nexachat.group.max-members` | `100` | Group capacity enforced on invite joins and approvals. |
| `nexachat.streaks.enabled` | `true` | Master switch for recording streak progress from sends and check-ins. |
| `nexachat.streaks.reminders-enabled` | `true` | Runs the daily `STREAK_REMINDER` push job (`StreakReminderJob`). |
| `nexachat.streaks.zone` | `UTC` | IANA zone streak days are measured in; invalid ids fail startup. |
| `nexachat.streaks.reminder-hour` | `20` | Local hour (0–23, in `nexachat.streaks.zone`) the reminder goes out at. |
| `nexachat.streaks.reminder-min-count` | `3` | Smallest chain length that triggers a reminder push. |
| `nexachat.retention.jobs.public-feed.retention-days` | `30` | Soft-deleted feed posts/comments are hard-purged after this many days; opt-in (`nexachat.retention.jobs.public-feed.enabled`, default `false`). |
| `nexachat.retention.jobs.public-feed.unbound-hours` | `24` | Uploaded feed images never bound to a post are purged after this many hours. |

Reminder delivery is at-least-once: a crash after FCM accepts a push but before
the database advance can produce a duplicate. Completed one-off reminders stay in
the database until an operator enables the corresponding retention job (see
[Data retention and cleanup](#data-retention-and-cleanup)); repeating reminders keep
`fired_at IS NULL` and advance to their next future occurrence.

Reaction events (`reaction_events`, V10) and idempotency rows (`request_idempotency`,
V10) are purged by `RetentionJobRunner` only when their job switches are enabled.
A delta request whose `since` is older than `nexachat.sync.reaction-retention-days`
receives `reactionsFullRefresh=true` even when no purge has run yet.

Flyway `V22` adds retention-oriented indexes; bounded cleanup jobs live in
`RetentionJobRunner` and are disabled by default (`NEXACHAT_RETENTION_ENABLED=false`).

### Push notifications (FCM)

The server binds `nexachat.fcm.*` in `application.yml` and `FcmProperties.java`.
When `FCM_ENABLED=true` it activates `GoogleHttpFcmGateway`, which sends FCM v1
data messages. When `FCM_ENABLED=false` (the default) it activates
`MockFcmGateway`, which records pushes without any network access.

`GoogleHttpFcmGateway` uses Google's OAuth2 service-account flow: it reads the
service-account JSON, signs an RS256 JWT assertion with the JDK, exchanges it at
the account's `token_uri` for an access token scoped to
`https://www.googleapis.com/auth/firebase.messaging`, caches the token in memory
until five minutes before expiry, and sends `Authorization: Bearer <token>` on
every request. A `401` refreshes the token once and retries once; transient
token-endpoint failures (for example HTTP 5xx or transport errors) retry within
the same bounded retry budget as transient FCM failures. A token that
comes back `UNREGISTERED` or `INVALID_ARGUMENT` is removed through the existing
device-token cleanup path. The private key, access token, token-endpoint
response, and device tokens are never written to logs.

`FCM_SERVICE_ACCOUNT_JSON` accepts either the JSON inline or a filesystem path
to a JSON file. With `FCM_ENABLED=true`, a missing or malformed value, or an
empty `FCM_PROJECT_ID`, stops startup with a clear message instead of failing
on the first send.

#### Google service-account credentials

Both FCM and the Firebase bridge read the key through
[`GoogleServiceAccountCredentialsFactory`](../../server/src/main/java/com/nexachat/google/support/GoogleServiceAccountCredentialsFactory.java).
`FCM_SERVICE_ACCOUNT_JSON` must be a service-account private-key JSON: either
the JSON document itself or a readable path to it. The document must contain
`"type": "service_account"`, `client_email`, `token_uri` and `private_key`;
anything else stops startup with a clear message. Application Default
Credentials (`GOOGLE_APPLICATION_CREDENTIALS`, the Compute metadata server, or
workload identity) are **not** used: ADC alone does not configure FCM or the
Firebase bridge.

The key must belong to the project in `FCM_PROJECT_ID`, the same project as
`android/app/google-services.json`.
[`FirebaseRealtimeConfiguration`](../../server/src/main/java/com/nexachat/firebase/config/config/FirebaseRealtimeConfiguration.java)
requires `FCM_PROJECT_ID` when the bridge is enabled and rejects a key whose
`project_id` differs; FCM sends would also fail against the wrong project.

`FCM_TOKEN_URI` and `FCM_API_URL` are optional overrides for running the server
against a local fake Google endpoint; leave them empty in production.

Compose interpolates `${FCM_ENABLED:-false}` from the **host environment before**
the `.env` file. An exported host `FCM_ENABLED=true` therefore overrides the
`.env` value and selects the real Google gateway; if you want the mock gateway,
unset it in the shell (`env -u FCM_ENABLED docker compose up -d app`) before
starting Compose.

Real delivery requires an active Firebase project, a service account with the
Firebase Cloud Messaging API enabled, and an Android client with a matching
`android/app/google-services.json` that registers its device token. None of
these external credentials or files are bundled in the repository, and
end-to-end delivery is not covered by CI.

### Firebase realtime auth bridge (staged rollout)

The Firebase bridge is disabled by default. It creates its Spring beans and
contacts Firebase only when `FIREBASE_REALTIME_ENABLED=true` **and**
`FIREBASE_DATABASE_URL` is non-empty. If either condition is false, the bridge
routes are absent and the existing STOMP service continues to work. A non-empty
URL must be the HTTPS root URL of a Firebase Realtime Database; an invalid URL
fails startup. Keep the URL empty in `.env` until the Firebase project and rules
are ready.

This bridge reuses `FCM_PROJECT_ID` and `FCM_SERVICE_ACCOUNT_JSON`; FCM push can
remain disabled independently with `FCM_ENABLED=false`. The service account
must belong to the same project and have the Firebase Authentication and
Realtime Database permissions required by the deployment. Provide it through
the process environment or a protected key file; never commit the key. The
backend uses it to sign custom auth tokens, revoke Firebase refresh tokens, and
write private lease state over the RTDB REST API.

Before enabling the bridge in a Firebase project:

1. Enable Firebase Authentication and create a Realtime Database in the chosen
   region. Keep the database in locked mode during setup.
2. Review and install the complete rules candidate at
   `tools/firebase-rules/database.rules.json`. The rules contract, its offline
   emulator suite and its tests are documented in [firebase-realtime.md](../architecture/firebase-realtime.md);
   the `firebase-rules` CI job runs that suite without credentials.
3. Configure a project budget and billing alerts, then monitor database reads,
   writes, and download volume during a staged rollout.

#### Presence privacy v2 and DIRECT reader edges

- **Presence privacy version 2 (`control/presencePrivacyVersion`)**:
  Peer presence reads require `control/presencePrivacyVersion == 2` in `database.rules.json`.
  Offline presence records zero all metadata (`lastSeen: 0`, `updatedAt: 0`, `leaseUntil: 0`)
  to prevent last-seen timestamp leakage. On startup, `FirebaseAuthorizationBackfillJob`
  closes admission (`control/enabled: false`), removes legacy offline presence rows with
  positive `lastSeen` values across all accounts via `removeLegacyOfflinePresenceEntries`,
  and atomically publishes `control/presencePrivacyVersion: 2` with `control/enabled: true`.
  Peer reads remain denied until this marker is published; client presence deletes are denied.
  The backfill also checks the operator-owned `control/adminDisabled` RTDB marker before work and before reopening admission. A true marker leaves admission closed and is never changed by the server.
- **DIRECT vs group reader edges**:
  The projection service only creates reader edges at `/presenceReaders/{subjectUid}/{viewerUid}`
  for `Conversation.Type.DIRECT` with shape `{"cid": "<conversationId>", "type": "DIRECT"}`.
  Group conversations never project presence reader edges; group presence visibility is
  denied by rules. Group typing (`/typing/{conversationId}/{uid}`) remains enabled for any
  active group member.

#### Call status projection

Optional display-only call status projection publishes to `/calls/{callId}`:
- **Paths & Payload**: `/calls/{callId}` contains `{cid, callerId, calleeId, state, updatedAt, expiresAt}`.
  States are `RINGING` (TTL <= 45s), `ACTIVE` (TTL <= 120s, renewed every 60s by `renewActiveCallProjections`),
  and `ENDED` (TTL <= 60s).
- **Rule enforcement**: Read access is restricted to participants (`callerId` or `calleeId`) who hold
  active membership leases in `cid` and have active, unblocked accounts. Client writes are denied (`.write: false`).
- **Flags**: Enabled on the server via `FIREBASE_CALL_STATUS_ENABLED=true` (`nexachat.firebase.call-status-enabled`),
  which requires `FIREBASE_REALTIME_ENABLED=true` and `FIREBASE_DATABASE_URL`. Enabled in Android via
  Gradle property `firebaseCallStatusEnabled=true` (`BuildConfig.FIREBASE_CALL_STATUS_ENABLED`, gated on
  `firebaseRealtimeEnabled`). It never acts as a signaling channel or call authority.

#### Safe rollout order

1. **Deploy RTDB rules first**:
   Review `tools/firebase-rules/database.rules.json` and verify with `cd tools/firebase-rules && npm test`.
   Deploy rules to the target Firebase project via the Firebase CLI or Console before enabling backend flags.
   Rules default to deny, enforce `control/presencePrivacyVersion == 2`, validate DIRECT reader edges,
   and deny client writes to `/calls` and typing/presence deletions.
2. **Enable backend flags and run reconciliation**:
   Drain older backend instances that could write timestamped offline presence records.
   Deploy the backend with `FIREBASE_REALTIME_ENABLED=true`, `FIREBASE_DATABASE_URL`, and optionally
   `FIREBASE_CALL_STATUS_ENABLED=true`. On startup, `FirebaseAuthorizationBackfillJob` closes admission
   (`control/enabled: false`), purges legacy offline presence rows with timestamps, rebuilds DIRECT reader edges,
   and atomically publishes `control/enabled: true` and `control/presencePrivacyVersion: 2`.
3. **Ship Android client**:
   Build and release the Android app with `firebaseRealtimeEnabled=true` (and `firebaseCallStatusEnabled=true`).
   Roll out in staged cohorts. Clients obtain custom tokens, maintain membership leases, and stream presence,
   typing, and call status, falling back automatically to STOMP if Firebase is unreachable.

#### Compose deployment

`docker-compose.yml` forwards the `FIREBASE_*` settings the server reads:
`FIREBASE_REALTIME_ENABLED`, `FIREBASE_REALTIME_DEFAULT`,
`FIREBASE_CALL_STATUS_ENABLED`, `FIREBASE_DATABASE_URL`,
`FIREBASE_CONNECT_TIMEOUT_SECONDS` and `FIREBASE_READ_TIMEOUT_SECONDS`. They
default to off and empty exactly like `application.yml`, so values in `.env`
reach the app container; an exported host value still wins over `.env` (the
same interpolation rule as `FCM_ENABLED` above).

The bridge also needs `FCM_PROJECT_ID` and the service-account key in
`FCM_SERVICE_ACCOUNT_JSON`, even while `FCM_ENABLED=false`. To mount a key file
instead of inlining it, use the opt-in
[`docker-compose.firebase.yml`](../../docker-compose.firebase.yml) override. It
mounts the host file read-only at `/run/secrets/nexachat-firebase.json` and
points `FCM_SERVICE_ACCOUNT_JSON` there:

```sh
NEXACHAT_FIREBASE_KEY_HOST_FILE=/secure/nexachat-firebase.json \
  docker compose -f docker-compose.yml -f docker-compose.firebase.yml up -d app
```

The app container runs as uid/gid `10001`, so the mounted file must be readable
by that user. `NEXACHAT_FIREBASE_KEY_HOST_FILE` is a Compose interpolation
input, not a server setting. The key's project must match `FCM_PROJECT_ID`; see
[Google service-account credentials](#google-service-account-credentials).

#### Rollback

- **Emergency kill switch**: In RTDB, set `control/adminDisabled: true`, then set `control/enabled: false`.
  The reviewed security rules deny all client reads and writes while the marker is true, even if a backfill
  or another server replica writes `control/enabled: true`. Deploy rules containing this check before relying
  on the marker. The backfill leaves admission closed when it observes the marker and never changes it, so
  the disable persists across scheduled runs, restarts, and replicas. Also set the master
  `FIREBASE_REALTIME_ENABLED=false` on every backend instance and restart or drain them to stop bridge
  endpoints and writers. Android clients fall back to STOMP over WebSocket.
- **Restore after an administrative disable**: Keep `control/enabled: false` while bridge flags are off.
  Configure the intended backend instances, clear `control/adminDisabled` (`false` or remove), then let a
  successful backfill reopen admission. Do not clear the marker while `control/enabled` is true.
- **Disable call status**: Set `FIREBASE_CALL_STATUS_ENABLED=false` on the server and restart. Existing call
  projections expire within at most 120 seconds; presence and typing continue over RTDB.
- **Disable full bridge**: Set `FIREBASE_REALTIME_ENABLED=false` on the server and restart. Bridge routes
  answer 404 and Android clients cleanly fall back to STOMP over WebSocket.

To turn the bridge off, set `FIREBASE_REALTIME_ENABLED=false` and restart the
backend. Existing STOMP clients and routes remain available.

Bridge issue, renewal, and single-session deletion hold a lock on that user's
PostgreSQL row through the Firebase request so they serialize with logout and
password-change revocation on every server instance sharing the database. RTDB
REST calls use the configured connect/read timeouts; Firebase Admin requests
use the same timeout settings. Google service-account token refresh has retries
disabled and uses the Google Auth HTTP client's bounded 20-second connect/read
defaults. A slow Firebase request can therefore delay another bridge operation
or logout for that same user until its timeout; other users use different rows.
If a database commit fails after a lease write, the response is not returned and
the orphaned lease expires within 120 seconds.

**Mute gating.** `NEW_MESSAGE` pushes are skipped for members who muted the
conversation (per-member `muted` / `muted_until` on `conversation_members`; a
past `muted_until` no longer mutes), including `SYSTEM` membership and title
notices. A muted member still receives a data-only push pointer when the
message explicitly mentions them or has `mentionAll: true`
(`mentioned="true"`), and when a `SYSTEM` event is about that member — they
were removed from the group or their role changed — so nobody is removed or
demoted silently. A removed member's mute row is deleted with their membership,
so the removal notice still reaches them. Avatar-only changes broadcast
`CONVERSATION_UPDATED` and post no SYSTEM message, so they produce no
`NEW_MESSAGE` push to gate. The payload contains no message content.
`CALL_INVITE` pushes are never gated. A muted conversation still receives
messages, receipts and live WebSocket events, and its `unreadCount` keeps
advancing.

Direct call delivery also sends a high-priority `CALL_ENDED` pointer after the
call transitions: `ACCEPTED` clears other callee devices after one device
answers, and `MISSED`, `CANCELLED`, `REJECTED`, `COMPLETED` or `FAILED` dismiss
stale ringing and let a closed app surface the missed-call alert. The payload
carries only ids, bounded caller name/call type, terminal reason, timestamp and
a 120-second expiry; `BUSY` invitations never rang and are not pushed. Android
background `NEW_MESSAGE` pointers immediately enqueue a durable deferred
notification worker before any signed-in audience lookup or inline delivery
work, and the worker resolves the current account audience, hydrates a missing
conversation and fetches the message through retrying WorkManager execution
instead of requiring a conversation row during the short FCM callback. An
inline fast path may publish first during the FCM wake window; the durable
occurrence ledger dedupes both paths and suppresses stale older message
sequences in the same conversation. A notification is suppressed only for the
conversation currently open in the foreground chat screen (when that screen is
backgrounded or another screen is visible, the alert posts normally).

#### Reminder delivery

By default, the scheduler starts after five seconds and polls once per second.
It reads due reminders from PostgreSQL and persists each claim with a lease
before sending pushes. `FOR UPDATE SKIP LOCKED` lets multiple instances
claim different rows; expired leases make abandoned work eligible again after a
crash. Repeating reminders send one catch-up push after downtime, then advance
to the next future occurrence. Delivery is at-least-once: a crash after FCM
accepts a push but before the database advance can produce a duplicate. See
`ReminderScheduler`, `ReminderClaimService` and `ReminderSchedulerIT`.

#### Android client: `google-services.json`

The Android app must be registered in the same Firebase project so it can
obtain an FCM registration token. The app id is `com.nexachat` and debug builds
append `.debug`, so the debug application id is `com.nexachat.debug`; register
both ids if release builds should receive pushes too.

1. Open the Firebase console (<https://console.firebase.google.com/>) and select
   your Firebase project.
2. Project settings (gear icon) → **Your apps** → **Add app** → **Android**.
3. Register `com.nexachat.debug` as the Android package name, then repeat for
   `com.nexachat`.
4. Download `google-services.json` and place it at
   `android/app/google-services.json`. The root `.gitignore` already excludes
   `google-services.json`, so the file stays out of git unless you decide
   otherwise; never commit it.
5. Build and run the app. It requests an FCM token on first launch and registers
   it through `POST /api/v1/users/device-token`; the server then has a token it
   can send to.

Without this file the app cannot obtain a token, so the server-side checks above
pass while no phone ever receives a push.

To verify a setup with one test push:

1. Put the service-account JSON inline in `FCM_SERVICE_ACCOUNT_JSON` (or set it
   to a key file path) and set `FCM_PROJECT_ID`.
2. Start the server. A successful start logs
   `FCM gateway initialised for project <id>`; a missing or malformed key stops
   startup.
3. Register a device token for a user (the access token is a NexaChat JWT from
   login):

   ```sh
   curl -X POST http://localhost:8080/api/v1/users/device-token \
     -H "Authorization: Bearer <access-token>" \
     -H "Content-Type: application/json" \
     -d '{"token":"<fcm-registration-token>","platform":"ANDROID","deviceLabel":"Test phone"}'
   ```

4. From another account, send that user a message. The server dispatches a
   data-only push (`type=NEW_MESSAGE`) that the client uses to sync; message
   content never passes through FCM.

For ordinary messages, the dispatcher selects current members who were admitted
when the message was created. The same database query applies current mute
settings. The subject of a removal notice can still receive that specific push.

### Android client (FCM)

`android/app/google-services.json` is gitignored and must be supplied locally. The
Google Services Gradle plugin (`com.google.gms.google-services`, pinned in
`android/gradle/libs.versions.toml`) is applied only when that file exists, so a
fresh clone still builds and the no-Firebase code path stays exercised.
`./gradlew :app:checkFirebaseConfig` prints `Firebase configured: yes|no` per variant
plus the resolved client package name; it never prints keys or app ids.

The debug variant uses application id `com.nexachat.debug` and release uses
`com.nexachat`; both clients must exist in the same Firebase project. The plugin
matches the client by application id and generates `google_app_id` for each variant.

Token registration is a silent sync wake-up, not a visible notification:

1. `NexaFirebaseMessagingService.onNewToken` stores the token and enqueues
   `DeviceTokenSyncWorker` when a session exists; login and session restoration do the
   same through `DeviceTokenRegistrationManager.onSessionAvailable`.
2. The worker requires an active session snapshot, fails fast with
   `PLAY_SERVICES_UNAVAILABLE` when Google Play Services is absent, refreshes the
   current Firebase token on every pass (so a rotated token replaces the cached
   value), and registers through `POST /api/v1/users/device-token`. Transient
   network/HTTP 408/425/429/5xx failures retry with exponential backoff (initial
   30 s, up to 7 retries); other 4xx failures stop retrying. A periodic 6-hour
   reconciliation covers late recovery.
3. The token and pending logout-unregister owner are stored encrypted in
   DataStore and never logged. Logout waits briefly (bounded 5 s) for the server
   DELETE while the bearer is still valid; offline/failed requests keep an
   encrypted pending unregister and schedule WorkManager retry. Removing the
   token of the account currently signed in on a shared device also clears older
   logged-out account rows for that install; a pending unregister owned by a
   different account is preserved and never sent with the new account's bearer.

Message pushes are not silent: the server sends data-only `NEW_MESSAGE`
pointers (never message content), and Android posts per-conversation
`MessagingStyle` notifications on the `messages_v2` HIGH channel with inline
reply, bubbles, dynamic shortcuts, private lockscreen content and a generic
public version. Alerts are suppressed only for the foreground conversation the
user is actively viewing; other screens, background and killed/swiped states
show heads-up notifications. The legacy `messages` channel is migrated once to
`messages_v2` preserving user choices, and the Inbox/Profile health UI surfaces
muted or too-quiet message/call channels plus the Android 13+
`POST_NOTIFICATIONS` and Android 14+ full-screen-call-access prompts. On devices
without Firebase configuration or Google Play Services, a best-effort local
STOMP bridge feeds the same deferred worker while the process is alive and its
socket is connected; killed/backgrounded delivery still requires FCM.

Emulator verification (needs a Google Play system image):

1. `cd android && ./gradlew :app:assembleDebug` and
   `adb -s emulator-5560 install -r app/build/outputs/apk/debug/app-debug.apk`.
2. Log in. The app registers its token by itself; read it back from the server:
   `docker compose exec -T db psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -c "SELECT platform, device_label, created_at FROM user_device_tokens ORDER BY created_at DESC LIMIT 5;"`.
3. Send the app to the background (Home, not force-stop), then from another account
   send that user a message with the FCM-enabled server running. The data-only push
   wakes the app to sync; on next launch the message must be present without a
   manual refresh. Android does not deliver FCM to an app the user force-stopped,
   so a force-stopped device only recovers through the launch sync.

## Security

The server stores account credentials (bcrypt password hashes, E.164 phones),
refresh-token hashes, message and attachment content, and short-lived access
JWTs. The trust boundaries are the network edge (TLS terminated at the reverse
proxy), the REST/STOMP authentication layer, and per-conversation authorization.

### Google sign-in (OpenID Connect)

Google sign-in is disabled by default (`NEXACHAT_GOOGLE_SIGNIN_ENABLED=false`). While disabled,
all `/api/v1/auth/google/*` endpoints answer `404 NOT_FOUND`.

#### Key Properties & Security Controls
- **No client secret needed:** Token validation uses Google's public JWKS (`https://www.googleapis.com/oauth2/v3/certs`) via Spring Security's `NimbusJwtDecoder`. Only the Web Client ID (expected `aud`) and trusted Android OAuth Client IDs (expected `azp`) are configured.
- **Link-first policy:** To protect against account takeover, Google sign-in only works for Google accounts already linked to an existing NexaChat account. Users cannot register new accounts directly through Google sign-in, and auto-linking by email is disallowed. Linking requires the account's password.
- **Single-use nonces:** Replay is prevented via `POST /api/v1/auth/google/nonce` (`NEXACHAT_GOOGLE_NONCE_TTL_SECONDS: 300`). Nonces are bound to their purpose (`signin` or `link`) and the requester's identity.

#### Server Configuration (`.env`)
```properties
NEXACHAT_GOOGLE_SIGNIN_ENABLED=true
NEXACHAT_GOOGLE_WEB_CLIENT_ID=your-web-client-id.apps.googleusercontent.com
NEXACHAT_GOOGLE_ANDROID_CLIENT_IDS=your-android-client-id.apps.googleusercontent.com
NEXACHAT_GOOGLE_JWKS_URI=https://www.googleapis.com/oauth2/v3/certs
NEXACHAT_GOOGLE_NONCE_TTL_SECONDS=300
```
Startup fails closed if `NEXACHAT_GOOGLE_SIGNIN_ENABLED=true` but `NEXACHAT_GOOGLE_WEB_CLIENT_ID` or `NEXACHAT_GOOGLE_ANDROID_CLIENT_IDS` is blank.

#### Android Configuration
In `android/local.properties` (or via `./gradlew -PgoogleWebClientId=...`):
```properties
GOOGLE_WEB_CLIENT_ID=your-web-client-id.apps.googleusercontent.com
```
When `GOOGLE_WEB_CLIENT_ID` is empty, Google sign-in UI buttons are automatically hidden.

### Account deletion (app and web page)

NexaChat supports self-service account deletion across two channels:
1. **In-app deletion:** Authenticated user navigates to Profile / Settings -> Delete account, confirms with their password (`DELETE /api/v1/users/me`).
2. **Web self-service deletion:** For users without device access, `site/delete-account.html` enables deletion using a 6-digit OTP sent to their verified recovery email (`POST /api/v1/account-deletion/request` and `confirm`).

#### What is deleted and what is preserved:
- **Tombstoned / Deleted:** User row is soft-deleted (`users.deleted_at = now()`, Flyway V26), `users.phone` is set to `NULL` (freeing the E.164 phone number for re-registration), display name resets to `Deleted account`, and avatar URL is cleared. Active sessions are revoked via `users.tokens_valid_after` and refresh token families are cleared. The user automatically leaves all group chats (promoting a successor admin if needed). Contacts, push device tokens, private labels, group join requests, linked Google identities, email OTPs, unbound uploads, and AI caches are scrubbed. The unreferenced avatar object is deleted from the configured storage provider after commit.
- **Preserved:** Direct and group chat messages and bound attachments remain visible to the other conversation participants to avoid broken history, rendered under the neutral author label `Deleted account`.

### Access-token revocation

Access tokens are HS256 JWTs with a 15-minute default lifetime. Every access
revocation advances `users.access_token_version` (Flyway V49) under the user
row lock and updates `users.tokens_valid_after` (Flyway V11). Authentication
requires the current signed version and an `iat` after the cutoff, including
when two revocations share one timestamp.

- V49 sets existing accounts to version zero. Pre-upgrade tokens follow the
  previous cutoff rule for version-zero accounts. The first revocation of
  an account also expires every token of that account without a version.
- Positive TTL values cache account validity, version, cutoff and role per
  user in a bounded LRU. The default is 60 seconds and the TTL is capped at
  the access-token lifetime. Logout, logout-all and password change evict the
  local entry after commit.
- With multiple instances, set `NEXACHAT_VALIDITY_CACHE_TTL_SECONDS=0` on
  every instance and use the same PostgreSQL primary. Each authenticated REST
  request that starts after revocation commits reads current validity. With a
  positive TTL, an instance can keep its own cached entry through the TTL.
  Verify DB capacity and authenticated request latency before scaling out.
  Older binaries clamp zero to one second, so verify the deployed image on
  every instance before relying on this setting.
- After the revocation transaction commits, the local `StompSessionRegistry`
  closes that user's tracked WebSocket sessions. The event is process-local;
  multi-instance deployments do not broadcast the close to other servers.
- V49 is additive. Verify the database migration and use a single application
  version for authorization. A pre-V49 binary understands only the timestamp
  cutoff and can accept tokens already rejected because of their version.
  Before rolling back to that binary, stop access-token issuance and retire
  tokens under the existing signing key. Use a signing-key rotation or wait
  until all previously issued access tokens have reached their latest possible
  expiration before reopening access.

Logout revokes only the presented refresh-token lineage. It leaves other
lineages' cached replay responses intact. The account-wide access version
invalidates their existing access JWTs. Logout-all and password
change still invalidate replay responses for the sessions they revoke.

### Keyed refresh replay

`NEXACHAT_REFRESH_REPLAY_KEY` enables response recovery for a refresh request
that includes a canonical UUIDv4 `Idempotency-Key`. Generate a Base64 value from
32 cryptographically random bytes (for example, `openssl rand -base64 32`),
store it in the deployment secret manager, and inject the same value into every
server instance. Do not commit it, print it in logs, or reuse `JWT_SECRET`.
`.env.example` intentionally leaves the local value blank.

The first keyed rotation stores the encrypted response with its predecessor for
30 seconds. Keep the key stable across restarts and replicas. There are no key
versions or grace-key lookup: changing or removing the key during that window
makes an outstanding retry return `409 REFRESH_RECOVERY_UNAVAILABLE`. Rotate
only after the previous key has been unused for at least 30 seconds.

If the key is missing or malformed, startup logs one warning and keyed requests
fall back to legacy strict rotation; they do not return `503` for configuration
absence and do not store recovery payloads. A retry of that spent predecessor
returns `401 TOKEN_REUSED` and revokes the family. The readiness component
`refreshReplay` is `DOWN` in the `prod` profile while the key is unavailable;
the process still starts and serves strict refresh rotation, so this check does
not block the fallback request path.

### Cross-origin and headers

- CORS is an explicit allow-list from `nexachat.security.cors-allowed-origins`
  (env `NEXACHAT_CORS_ALLOWED_ORIGINS`, comma-separated). The default is empty:
  no cross-origin caller is admitted. `*` is rejected at startup. Credentials
  are disabled on public and admin API routes and enabled only on the three
  admin browser-session auth routes (`/api/v1/auth/login`, `/refresh`,
  `/logout`) for exact origins from `NEXACHAT_ADMIN_ALLOWED_ORIGINS`. The
  native Android client sends no `Origin` header and is unaffected.
- The WebSocket handshake (`/ws`) uses the same allow-list.
- Every response carries `X-Content-Type-Options: nosniff`,
  `X-Frame-Options: DENY` and `Referrer-Policy: no-referrer`. Auth responses
  additionally carry `Cache-Control: no-store`.
- Only `/actuator/health` (including its `liveness` and `readiness` groups) is
  public. Every other actuator endpoint requires a Bearer token and only
  `health` is exposed.

### Admin-only telemetry

`GET /api/v1/rag/stats` returns aggregate RAG counters (no message text,
questions, vectors or user identifiers) but is operator telemetry, not user
data. It is restricted to staff-role accounts whose phone is in
`nexachat.security.admin-phones` (env `NEXACHAT_ADMIN_PHONES`) or whose
verified email is in `NEXACHAT_ADMIN_EMAILS`; when both lists are empty the
endpoint is denied to everyone. Non-health `/actuator/**` endpoints use the
same authorization. The decision is re-evaluated per request from the user
row, so removing a phone or email takes effect immediately, and a
self-registered `USER` account cannot read operator telemetry by merely
claiming a configured number. Startup also promotes operator-seeded
`NEXACHAT_ADMIN_PHONES` accounts to ADMIN (see
[known-limitations.md](../quality/known-limitations.md)).

### Admin Ops/Release dashboard

The admin console's Ops/Release page is backed by the following endpoints (all
answers are `Cache-Control: no-store`):

- `GET /api/v1/admin/ops/status` - staff (`ADMIN`, `MODERATOR`, `AUDITOR` or
  `SUPPORT`). Returns own release metadata, expected release, Flyway current
  version/applied/failed counts and DB health, app-update metadata
  (`latestVersionName`/`latestVersionCode`), effective alert pipeline settings,
  alert queue counters/capacity/retention flags, `contentSafetyQueue`
  (`depth, dropped, scanned, signalsChanged, failures, enabled, dryRun`; the
  flags mirror `AdminProperties` because the content-safety queue does not read
  the runtime override), peer checks for Azure primary, Render backup and the
  Vercel site (release/version, `appUpdate`, TLS certificate expiry days),
  backup manifest freshness and restore-drill evidence, `healthy` (true only
  when `driftFlags` is empty), plus a `driftFlags` list (`deploy_drift`,
  `version_drift`, `peer_down`, `cert_expiring`, `backup_stale`,
  `restore_drill_missing`, `restore_drill_stale`, `alert_pipeline_disabled`,
  `alert_pipeline_dry_run`, `alert_queue_dropped`, `alert_queue_failures`,
  `content_safety_queue_dropped`, `content_safety_queue_failures`,
  `flyway_failed`, `database_down`). Outbound peers are probed in parallel with
  short bounded timeouts and cached for `NEXACHAT_OPS_PROBE_CACHE_SECONDS`
  (default 30 s); a down peer is reported as `DOWN`/`UNREACHABLE` and never
  fails the endpoint.
- `GET|PUT|DELETE /api/v1/admin/ops/alert-pipeline` - `ADMIN` only (with a live
  active-admin check on writes). `GET` returns effective `{enabled, dryRun,
  referenceOnly, revision, source, overrides, defaults, updatedBy, updatedAt}`
  (`source` is `runtime` with revision ≥ 1 when a row exists, otherwise
  `defaults` with revision 0 and null overrides/provenance). `PUT` body:
  `{enabled, dryRun, referenceOnly, expectedRevision, reason}`. `reason` is
  mandatory (≤500 chars); `expectedRevision=0` inserts revision 1 and a
  positive value updates only at that revision. A stale `expectedRevision`
  answers `409 ADMIN_OPS_SETTINGS_CONFLICT` and records an attempt audit row.
  Success writes before/after audit action
  `ADMIN_OPS_ALERT_PIPELINE_UPDATE` and updates runtime behavior without a
  restart: immediately on the handling instance and on other instances within
  ~2 s (short hot-path cache; if the DB read fails the last-known value or
  env/`AdminProperties` default is used). Runtime flags drive
  enqueue/drain/process behavior; the stored row lives in
  `admin_runtime_settings` (migration `V92`). `DELETE` body `{expectedRevision,
  reason}` removes the stored override so every instance inherits
  `AdminProperties` again: stale `expectedRevision` answers `409
  ADMIN_OPS_SETTINGS_CONFLICT` with an attempt audit, an absent override
  (`revision` already 0) returns the `defaults` view as an idempotent 200 no-op
  with no audit row, and a real delete writes `ADMIN_OPS_ALERT_PIPELINE_RESET`
  with before flags/revision and `newRevision: 0`.
- `GET|PUT|DELETE /api/v1/admin/ops/release-expectation` - `GET` is
  staff-readable; `PUT`/`DELETE` are `ADMIN` only with a live check. Response
  `{sha, version, tag, revision, source, updatedBy, updatedAt}`; when no row
  exists the expected release derives from the instance's own release metadata
  (`source: own_instance`, revision 0, `tag: null`). `PUT` body
  `{sha, version, tag, expectedRevision, reason}`; `sha` must be 7-64 hex
  characters (normalized lowercase), `version`/`tag` 1-64 safe characters and
  at least one field is required; success audits
  `ADMIN_OPS_RELEASE_EXPECTATION_UPDATE`. `DELETE` body `{expectedRevision,
  reason}` removes the override so the dashboard compares peers against this
  instance's own release again: stale `expectedRevision` answers `409
  ADMIN_OPS_SETTINGS_CONFLICT` with an attempt audit, an absent override returns
  the own-instance view with no audit row, and a real delete writes
  `ADMIN_OPS_RELEASE_EXPECTATION_RESET`.
- `GET /api/v1/admin/system/health` and `GET /api/v1/admin/overview` -
  `alertQueue` / `kpis.queue` `enabled` and `dryRun` report the effective
  runtime alert-pipeline settings (DB override, env fallback);
  `contentSafetyQueue` flags mirror `AdminProperties` only.
- `GET /api/v1/admin/retention/preview` and `GET
  /api/v1/admin/retention/status?purpose=` - ADMIN-only (`no-store`).
  `preview` (30/min per actor, audited `RETENTION_PREVIEW`) counts eligible
  rows using existing predicates without deleting; `status` (60/min per actor,
  audited `RETENTION_STATUS_VIEW`) returns read-only retention configuration
  and per-job counters since this process started. Counters are process-local
  (not cluster-wide), never reset per read, and run counts include preview
  dry-run observations, as stated in `metricsScope`; neither route executes a
  job predicate or deletes rows.
- `GET /api/v1/meta/runtime` — anonymous minimal deployment metadata
  `{releaseSha, version, builtAt}` (sanitized; never hostnames, paths, env
  values or secrets). CI's `publish-container` job bakes
  `NEXACHAT_BUILD_SHA`, `NEXACHAT_BUILD_VERSION`, and `NEXACHAT_BUILD_BUILT_AT`
  into the final container stage (after AppCDS, so layer caches stay warm);
  runtime environment variables still override those defaults. Values come from
  `nexachat.build.*` / `NEXACHAT_BUILD_SHA` / `SOURCE_COMMIT` / `GITHUB_SHA` /
  `RENDER_GIT_COMMIT` / `VERCEL_GIT_COMMIT_SHA` (fallback `"unknown"`), and
  `NEXACHAT_BUILD_BUILT_AT` / `BUILD_TIMESTAMP` / `SOURCE_DATE_EPOCH` for
  `builtAt`.

Ops configuration (`nexachat.admin.ops.*`, all optional; defaults in
`application.yml`): `NEXACHAT_OPS_AZURE_API_URL`
(`https://api.nexachat.io.vn`), `NEXACHAT_OPS_RENDER_API_URL`
(`https://nexachat-api-rl1v.onrender.com`), `NEXACHAT_OPS_SITE_URL`
(`https://nexachat.io.vn`), `NEXACHAT_OPS_BACKUP_DIR`,
`NEXACHAT_OPS_RESTORE_DRILL_FILE`, `NEXACHAT_OPS_PROBE_CACHE_SECONDS` (30),
`NEXACHAT_OPS_CONNECT_TIMEOUT_MS` (3000), `NEXACHAT_OPS_READ_TIMEOUT_MS`
(4000), `NEXACHAT_OPS_CERT_EXPIRY_WARN_DAYS` (14),
`NEXACHAT_OPS_BACKUP_STALE_HOURS` (24), `NEXACHAT_OPS_RESTORE_DRILL_MAX_AGE_DAYS`
(90). Backup freshness and restore-drill evidence are reported only when the
directory/file is configured; otherwise `configured=false`/`UNKNOWN` with no
endpoint failure. See
[backup-recovery.md](backup-recovery.md#scheduled-offsite-backup-automation-design-owner-operated)
for the manifest/evidence layout and `tools/backup/verify_freshness.py`.

For the Azure VM's untracked `.env` / `docker-compose.override.yml`, run the
read-only key-name audit script (never prints secret values):

```sh
python tools/ops/vm_env_drift.py \
  --env-file /opt/nexachat/.env \
  --compose-file docker-compose.yml \
  --override-file docker-compose.override.yml
# optional running-container check:
docker inspect nexachat-app --format '{{range .Config.Env}}{{println .}}{{end}}' \
  > /tmp/nexachat-container.env
python tools/ops/vm_env_drift.py --env-file /opt/nexachat/.env \
  --compose-file docker-compose.yml --override-file docker-compose.override.yml \
  --container-env-file /tmp/nexachat-container.env
```

Exit codes: `0` no drift, `2` drift found (stale env keys not forwarded, compose
keys missing from the env file, or container/env mismatch), `1` usage/read
error. It is an audit helper only; production `.env` files are never edited by
automation.

### Vercel static cache caveat

`site/vercel.json` applies immutable caching (`public, max-age=31536000, immutable`)
to `/admin/assets/(.*)` and `public, max-age=0, must-revalidate` to unversioned
`/social/*.js|css` and other static assets. Vercel header rules have no status
condition, so a missing asset path (such as an old content-hashed admin chunk
after a deploy) can receive the same `Cache-Control` on its 404 response, and
the immutable admin header keeps that 404 cached. Vercel's static config cannot
condition headers on 404; the admin bundle stays content-hashed and `/social/*`
stays on mandatory revalidation so a deploy never pairs new HTML with stale
scripts. This limitation is documented in `site/README.md` and
`docs/quality/known-limitations.md`. After a deploy that changes the admin
bundle, hard-refresh stale clients or purge the affected asset path if a
cached 404 is reported.

### Reverse proxies and client IP for rate limits

Production enables `server.forward-headers-strategy=framework` so Spring honors
`X-Forwarded-Proto` and `X-Forwarded-Host` from a TLS terminator. That filter
can also rewrite `getRemoteAddr()` from `X-Forwarded-For`, which clients could
otherwise spoof when they reach the app directly.

Per-IP rate-limit buckets (credential endpoints, invite resolve/join, and the
small IP fallbacks on authenticated interceptors) therefore use the **socket peer
address** captured before the forwarded-header filter runs. Only when the peer
matches an entry in `nexachat.security.trusted-proxy-cidrs` (env
`NEXACHAT_TRUSTED_PROXY_CIDRS`, comma-separated CIDRs or exact IPs) does
`ClientIpResolver` read the client address from `nexachat.security.client-ip-header`
(env `NEXACHAT_CLIENT_IP_HEADER`). The default `X-Forwarded-For` is walked right to
left and the first address outside the trusted ranges wins, so a caller-supplied
left-most entry is never used. A single-value header such as `CF-Connecting-IP`
(Render) must hold exactly one address; anything else falls back to the peer. The
default empty list is safe for direct exposure; set it to the subnet your reverse
proxy connects from when TLS terminates in front of the JVM. Render's values are in
[deploy-render.md](deploy-render.md#8-client-ip-behind-renders-proxy); its
`10.0.0.0/8,::1/128` pair is a Render-platform-specific exception and must not
be copied to other hosts. On the primary Azure VM, Caddy is the
reverse proxy; set `NEXACHAT_TRUSTED_PROXY_CIDRS` to only the local Caddy-to-app
peer (exact loopback address such as `127.0.0.1/32` (plus `::1/128` when Caddy
connects over IPv6 loopback) or the specific Docker bridge subnet, not a broad
RFC1918 range) and keep `NEXACHAT_CLIENT_IP_HEADER=X-Forwarded-For` when Caddy
appends to it. Never copy a broad RFC1918 default as a shortcut: it trusts
spoofed forwarding headers from any peer in that range. An empty CIDR list collapses every client into one per-IP bucket
(e.g. 10 failed logins per 5 minutes platform-wide), and an overly broad CIDR
trusts spoofed forwarding headers. Verify with the two-network probe in
[deploy-azure.md](deploy-azure.md) after any edge change. Browser Social traffic
proxied through Vercel additionally needs the same `NEXACHAT_VERCEL_ORIGIN_SECRET`
as the Vercel production project; without it those requests share Vercel's
egress bucket.

### Rate limits and body bounds

- Credential endpoints are limited per source IP (login 10/5 min, register
  10/5 min, refresh 30/5 min) **and** per normalized phone (login and register
  20/5 min), so rotating IPs cannot brute-force one account.
- V12–V20 feature writes use per-user token buckets: labels 30/min (shared),
  polls 10/min create / 120/min vote / 30/min manage, invite resolve 60/min and
  join 20/min (also per client IP), reminders 30/min create, message edit/delete
  30/min and search 60/min. Keys and defaults are in
  [`docs/architecture/api-contract.md`](../architecture/api-contract.md#operational-notes).
- JSON request bodies larger than `nexachat.security.max-json-body-bytes`
  (env `NEXACHAT_MAX_JSON_BODY_BYTES`, default 1 MiB) are rejected with
  `413 PAYLOAD_TOO_LARGE` before the dispatcher parses them. Multipart uploads
  keep their own 25 MB ceiling. A chunked/streamed body without a
  `Content-Length` is counted on the request input stream against the same
  limit, so the bound does not depend on a reverse proxy; a proxy
  (`client_max_body_size`) remains useful as defence in depth.
- `/api/v1/files/**` normalizes the storage key and rejects any key containing
  `..` or `\`; the storage layer re-checks key safety before opening an object
  in either backend.

## Start, stop, and health

```sh
docker compose up -d db app
docker compose ps
curl -fsS http://127.0.0.1:8080/actuator/health
```

| Service | Host → container | Use |
|---|---:|---|
| App | `8080 → 8080` | REST API, STOMP WebSocket |
| PostgreSQL | `5433 → 5432` | Local tools and integration tests |

The app also serves STOMP WebSocket at `ws://localhost:8080/ws`. Only the
health actuator endpoint is exposed by default; metrics and Prometheus stay
behind `MANAGEMENT_EXPOSURE` (see [Observability](#observability)). The named
`pgdata` and `app-uploads` volumes persist database rows and uploads across
container replacement.

Stop and resume the services without deleting those volumes:

```sh
docker compose stop app db
docker compose start db app
```

Use `http://10.0.2.2:8080` from the Android emulator. A physical phone needs
the LAN URL printed by `demo/lan-up.sh`; the script binds the app to
`0.0.0.0:8080` for that LAN exposure (override with `APP_BIND_ADDR`; a plain
`docker compose up` keeps the loopback default) and refuses
to start if a non-NexaChat process is listening on host port `8080` or `5433`.

## Production smoke test

`tools/ops/prod-smoke.sh` is the post-deploy check. Run it against the public API
origin after a deploy (bash, curl and Python 3.8+ are required; JSON parsing
uses Python):

```sh
bash tools/ops/prod-smoke.sh https://api.nexachat.io.vn
```

It polls `/actuator/health` for up to 120 s (Render Free wakes in about a
minute), then checks: health `UP`; TLS certificate verification on an HTTPS
origin and, when the origin sends `Strict-Transport-Security`, a positive
`max-age` (a missing API header is a warning unless `--require-hsts` is
passed); the browser CORS preflight that `site/delete-account.js` needs
from `https://nexachat.io.vn` for both account-deletion routes; unauthenticated
`GET /api/v1/users/me` → `401`; exactly one public password-reset OTP request
with the reserved fake phone `+84908000000` → `202 {}`; and the `/ws` STOMP
upgrade (`101`). A failed CORS preflight means the origin is missing from
`NEXACHAT_CORS_ALLOWED_ORIGINS`.

In the `prod` profile, `/actuator/health` is `DOWN` (HTTP 503) while
`NEXACHAT_REFRESH_REPLAY_KEY` is unset, because the aggregate includes the
`refreshReplay` component. Set a valid 32-byte base64 key (see
[Keyed refresh replay](#keyed-refresh-replay)) before the post-deploy run; the
smoke prints the failing component body instead of only the status code.

`--write` additionally registers two disposable accounts in the reserved
`+84908` phone range, logs in, uploads a 1×1 PNG avatar through
`POST /users/me/avatar`, fetches it back byte-for-byte, deletes both accounts,
and verifies that login and the old access token are rejected (`401`) and the
avatar returns `404 FILE_NOT_FOUND`. The second account is the observer that
can still authenticate after the first is deleted. Nothing is written without
`--write`; that mode creates and deletes real rows, so use it only on an
environment you operate.

Options: `--wait SECONDS` (default 120), `--timeout SECONDS` (per request,
default 20), and `--require-hsts` (fail when an HTTPS origin sends no
`Strict-Transport-Security`; by default a missing API HSTS header is a warning
because the TLS edge may add it). `--self-test` runs an offline stub-server
suite that proves the pass path, the wake-up failure, every degraded check and
an avatar-cleanup leak are detected.

## Logs

Spring Boot and PostgreSQL log to container stdout/stderr; Docker retains them.
Follow one service or inspect both:

```sh
docker compose logs --tail=200 -f app
docker compose logs --tail=200 db
```

Do not paste raw logs into public issues; they may contain account identifiers
or request metadata.

## Observability

The server exposes three observability surfaces. Only health is reachable by
default, on the API port; metrics and Prometheus are opt-in. Health remains
public; every other exposed Actuator endpoint requires a valid JWT for a
staff-role account whose phone is in `NEXACHAT_ADMIN_PHONES` or whose verified
email is in `NEXACHAT_ADMIN_EMAILS`:

| Surface | Default | How to enable |
|---|---|---|
| Health (`/actuator/health`) | Exposed | Always |
| Metrics (`/actuator/metrics`) | Hidden | `MANAGEMENT_EXPOSURE=health,metrics` |
| Prometheus (`/actuator/prometheus`) | Hidden | `MANAGEMENT_EXPOSURE=health,metrics,prometheus` |

Enabling `MANAGEMENT_EXPOSURE` does not remove the JWT check, and the
repository ships no Prometheus/Grafana/log-shipping service or long-lived
scraper token. A production scraper therefore needs one of: a loopback-bound
management port (`MANAGEMENT_SERVER_PORT=8081`,
`MANAGEMENT_SERVER_ADDRESS=127.0.0.1`) scraped by an agent on the same host
(primary Azure VM or Render container), or an authenticated proxy/allow-listed
forwarder that adds a valid staff token. A short-lived interactive admin token
is not a practical scrape credential. Keep the management port off the public
interface; `tools/observability/prometheus-alerts.yml` contains example rules
only and nothing in the repository deploys or evaluates them. The only
automated production check is the 10-minute GitHub Actions readiness canary,
which files a GitHub issue (not a page) on failure.

By default the actuator shares the application API port `8080` (so default container and host health checks against `http://localhost:8080/actuator/health` work without configuring an extra port). Operators can opt in to moving the management server to an isolated loopback port by setting `MANAGEMENT_SERVER_PORT=8081` and `MANAGEMENT_SERVER_ADDRESS=127.0.0.1`:

```yaml
management:
  server:
    port: 8081
    address: 127.0.0.1
```

Keep the management port bound to loopback. If you expose it through an edge,
retain the admin-JWT check and add network controls. When you move the port,
point the Compose and Dockerfile health checks at it too.

### Health

`/actuator/health` is public and returns component names and statuses only
(`show-details: never`). It includes:

- `db` — a `SELECT 1` validation query against the configured DataSource.
- `flyway` — Flyway validation plus the applied version and pending count
  (details hidden).
- `diskSpace` — free space at `nexachat.storage.root` with a configurable
  threshold (`MANAGEMENT_DISK_THRESHOLD`, default `1GB`). This checks local
  runtime disk space; it does not measure S3, Azure Blob or legacy Supabase bucket capacity.
- `ping` — liveness.

Two groups are exposed and both are public:

- `/actuator/health/liveness` — `ping`; this is what the Compose and Dockerfile
  health checks call.
- `/actuator/health/readiness` — `db`, `flyway`, `diskSpace`, `refreshReplay`.

### Metrics

Metrics use Micrometer. Tags are bounded; no user ids, phone numbers, email
addresses, message text or tokens are used as tag values. The names are:

| Name | Type | Tags |
|---|---|---|
| `nexachat.messages.sent` | counter | `type`, `outcome` (`CREATED`/`REPLAY`) |
| `nexachat.outbox.replays` | counter | — |
| `nexachat.idempotency.replays` | counter | — |
| `nexachat.stomp.events` | counter | `event` (`CONNECT`/`SUBSCRIBE`/`UNSUBSCRIBE`/`DISCONNECT`) |
| `nexachat.delta_sync.duration` | timer (histogram buckets) | `outcome` (`SUCCESS`/`ERROR`) |
| `nexachat.delta_sync.response_bytes` | summary | `size_bucket` (`<1KB`, `1KB-10KB`, `10KB-100KB`, `100KB-1MB`, `>1MB`) |
| `nexachat.push.sends` | counter | `result` (`SUCCESS`/`FAILURE`/`UNREGISTERED`/`ERROR`) |
| `nexachat.call.transitions` | counter | `action`, `to`, `reason` |
| `nexachat.rag.requests` | counter | `mode` (`CACHE`/`EXTRACTIVE`/`LLM`/`NOT_FOUND`), `provider` |
| `nexachat.summary.requests` | counter | `provider`, `mode`, `fallback` |
| `nexachat.llm.duration` | timer | `source` (`rag`/`summary`), `provider`, `outcome`, `fallback` |
| `nexachat.ratelimit.rejections` | counter | `reason` (rule prefix) |
| `nexachat.auth.failures` | counter | `reason` (`TOKEN_EXPIRED`/`TOKEN_INVALID`/`UNAUTHORIZED`/`FORBIDDEN`) |
| `nexachat.repository.calls` | timer | `method`, `outcome` |
| `nexachat.storage.operations` | counter | `operation` (`STORE`/`OPEN`/`OPEN_RANGE`/`DELETE`), `provider` (`local`/`s3`/`azure`), `outcome` (`SUCCESS`/`FAILURE`) |
| `nexachat.storage.operation.duration` | timer | `operation`, `provider`, `outcome` |
| `nexachat.storage.operation.bytes` | summary | `operation`, `provider`, `outcome` |
| `nexachat.storage.stream.duration` | timer | `operation`, `provider`, `outcome` (`COMPLETE`/`CLOSED`/`FAILURE` for streams) |
| `nexachat.storage.stream.bytes` | summary | `operation`, `provider`, `outcome` |
| `nexachat.rag.stats.*` | counters | aggregate RAG counts (requests, cache hits, LLM calls/failures, embeddings, indexed messages) |

`http.server.requests`, JVM, HikariCP and process metrics come from
Spring Boot Actuator automatically. The storage meters are explained, with the
manual free-tier checks, in
[free-tier-observability.md](free-tier-observability.md).

### Scraping

Prometheus scrapes the management port (loopback only by default). Requiring a
staff JWT means the scraper must run beside the loopback port (agent/sidecar on
the same host) or behind an authenticated proxy; never expose the management
port publicly to work around the token check. In Compose, map the port to the
host loopback if you need local scraping:

```yaml
ports:
  - "127.0.0.1:8081:8081"
```

```yaml
scrape_configs:
  - job_name: nexachat
    metrics_path: /actuator/prometheus
    static_configs:
      - targets: ["127.0.0.1:8081"]
```

### Alerts

Example alerts (also in `tools/observability/prometheus-alerts.yml`) cover HTTP
5xx rate and average latency, delta sync, push, LLM and repository latency,
storage, WebSocket capacity, readiness 5xx, plus Spring Boot Actuator JVM
(heap, metaspace, GC pause), HikariCP (pool saturation, pending connections,
acquisition timeouts) and disk-free rules. They stay inert until a loopback
scraper is deployed:

```promql
# 5xx rate above 1% over 5 minutes
sum(rate(http_server_requests_seconds_count{outcome="SERVER_ERROR"}[5m]))
  / sum(rate(http_server_requests_seconds_count[5m])) > 0.01

# delta-sync p95 above 2 seconds
histogram_quantile(0.95,
  sum(rate(nexachat_delta_sync_duration_seconds_bucket[5m])) by (le)) > 2

# push failure rate above 5%
sum(rate(nexachat_push_sends_total{result!="SUCCESS"}[15m]))
  / sum(rate(nexachat_push_sends_total[15m])) > 0.05

# LLM fallback rate above 20%
sum(rate(nexachat_llm_duration_seconds_count{outcome="FAILURE"}[15m]))
  / sum(rate(nexachat_llm_duration_seconds_count[15m])) > 0.20
```

### Structured JSON logs

Compose already sets `SPRING_PROFILES_ACTIVE=prod,json-logs`. For a standalone
deployment, set the same value (or add `json-logs` to the active profiles) to
emit one JSON object per line:

```json
{"timestamp":"2026-11-08T12:00:00Z","level":"INFO","logger":"com.nexachat.auth.AuthService","thread":"http-nio-8080-exec-1","traceId":"6f1c2e0e-...","message":"Registered new account"}
```

The `traceId` comes from `X-Request-Id` (accepted when it matches
`[A-Za-z0-9._-]{1,64}`, otherwise generated) and is echoed on the response.
The JSON layout masks bearer tokens, JWTs, phone numbers, FCM registration
tokens, API keys and `content`/`body`/`text`/`message` fields before writing.
The same redaction is applied to exception text. Only the `json-logs` profile
installs this redacting layout; the default console pattern has no redaction
filter, so the primary Azure VM must include `json-logs` in
`SPRING_PROFILES_ACTIVE` ([deploy-azure.md](deploy-azure.md)). No central log
shipping is configured in the repository.

### Slow repository calls

Repository calls slower than `nexachat.observability.slow-query-threshold-ms`
(default `500`) are logged at WARN with the method name only:

```
Slow repository call MessageRepository.findRowsAfter took 812 ms
```

Arguments are never logged, because they can carry user data or message text.

## Backup and restore

This section covers the local Compose demo only. Production backup scope,
shared Azure Blob + legacy Supabase S3 handling, the owner-action schedule and
restore-drill checklist, and RPO/RTO recommendations live in
[backup-recovery.md](backup-recovery.md) and
[production-runbook.md](production-runbook.md).

Create a timestamped SQL backup under the gitignored `demo/backups/` directory:

```sh
bash demo/backup.sh
```

The script discovers the database name and user from the running DB container,
keep existing backup files, and remove a partial temporary dump on failure.

Restore is destructive to the current database contents. Stop the app first,
choose a backup file, then run the following from Bash/Git Bash at the repo
root; the dump uses `--clean --if-exists` and replaces schema objects/data:

```sh
docker compose stop app
DB_CID="$(docker compose ps -q db)"
BACKUP=demo/backups/nexachat-YYYYMMDD-HHMMSS.sql # replace with the chosen backup file
docker exec -i "$DB_CID" sh -c 'exec psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB"' < "$BACKUP"
docker compose start app
```

Keep a second backup before restoring. The restore command was not run during
this audit because it changes database data.

For paired PostgreSQL and object-storage capture/restore beyond the local Compose
demo, `tools/backup/backup.py` and `tools/backup/restore.py` support `local`, `s3`
and `azure` storage (`azure` uses standard-library SharedKey REST GET; for the
production Azure-new plus legacy-Supabase-S3 split set `BACKUP_LEGACY_S3_FALLBACK=1`
with the legacy S3 env vars so Azure 404 keys fall back to the legacy bucket).
See [backup-recovery.md](backup-recovery.md). Capture remains operator-run and
restore remains local-fixture only.

## Troubleshooting

If a port is in use, inspect the services first:

```sh
docker compose ps
```

`demo/lan-up.sh` stops with an error when host port 8080
or 5433 belongs to a process outside this Compose project. Stop that process
or choose another deployment host before retrying; do not remove the database
volume to resolve a port conflict.

If the app is unhealthy while PostgreSQL is starting, inspect readiness and
the database log before restarting the app:

```sh
docker compose ps db
docker compose logs --tail=100 db
docker compose logs --tail=100 app
```

The Compose dependency waits for the database health check before starting the
app. From the Android emulator, use `http://10.0.2.2:8080`; `localhost` inside
the emulator points back to the emulator itself. A physical phone must use the
LAN address printed by the demo script and be on the same network.

## Upgrade

Back up before replacing the app image. Flyway applies the forward-only versioned
migrations bundled with the server image on startup. Keep applied SQL intact
and add a new migration for each schema change. The full migration list with intent is in
[`docs/architecture/api-contract.md`](../architecture/api-contract.md#migration-history); the migrations after
V11 introduce:

- `V12__conversation_member_mute_archive.sql`: per-member `muted` /
  `muted_until` / `archived` columns on `conversation_members`.
- `V13__conversation_ai_opt_outs.sql`: `conversation_ai_opt_outs`.
- `V14__conversation_reminders.sql`: `conversation_reminders` plus the due-scan,
  active-board and fired-retention indexes.
- `V15__group_polls.sql`: `polls`, `poll_options`, `poll_votes` and the
  `poll_version_seq` change-feed sequence.
- `V16__conversation_pin_seen_privacy.sql`: per-member `pinned` / `pinned_at`
  and `users.show_seen`.
- `V17__message_mentions.sql`: `message_mentions` and `messages.mention_all`.
- `V18__conversation_labels.sql`: `conversation_labels` and
  `conversation_label_assignments`.
- `V19__query_performance_indexes.sql`: partial delta-sync indexes
  `idx_messages_conv_edited` / `idx_messages_conv_deleted`.
- `V20__group_invite_links.sql`: `group_invite_links`, `group_join_requests`,
  `group_invite_bans`.

`V21` is reserved for the recall-window worker and `V23` is intentionally
unused; neither has a file. `V22__retention_cleanup_indexes.sql` adds the
retention indexes, `V24__hot_path_perf.sql` drops the unused `idx_conv_inbox`,
and `V25__refresh_rotation_replay.sql` adds encrypted refresh-response replay
metadata and cleanup support. `V26__user_account_deletion.sql` adds account
tombstoning, `V27__account_recovery_email_otp.sql` adds recovery email/OTP data,
`V28__google_signin.sql` adds Google identity links and single-use nonces,
`V29__user_ai_summary_consent_epoch.sql` adds `users.ai_summary_consent_epoch`
for fencing in-flight AI summary generation against consent revocation, and
`V30__refresh_token_user_index.sql` drops partial index `idx_refresh_user` and
creates composite index `idx_refresh_user_id` on `refresh_tokens (user_id, id)`,
`V31__reminder_claim_lease_wakeup_index.sql` adds the partial `idx_reminders_claim_lease`
index for reminder scheduler wakeups,
`V32__message_change_cursors.sql` adds bounded per-conversation change cursors and
sync generation (quiesce writers before deploying on a live database),
`V33__google_signup.sql` allows Google-only accounts with nullable `password_hash`
when verified email is the sign-in anchor,
`V34__e2ee_direct_chats.sql` adds the E2EE device registry, the DIRECT-only
`e2ee_enabled` flag and message encryption columns, and
`V35__backfill_unversioned_messages.sql` repairs rows left without a
`change_version` by pre-V32 writes such as an old `demo/seed.sql`.
`V48__message_embeddings_model_key.sql` widens the embedding primary key to
`(message_id, model)`; because the old message-id-only key is stricter, existing
rows cannot violate the new key. PostgreSQL holds the table lock for the full
primary-key index rebuild, so deploy in a quiet window and stop or replace old
writers together: a pre-V48 writer using `ON CONFLICT (message_id)` cannot run
against the migrated schema. Once any message carries multiple model rows the
change is effectively irreversible without deduplication, so rollback is a
forward fix, not a key shrink.
`V65__pending_storage_deletion_retry_backoff.sql` adds `attempts` and
`next_attempt_at` (default `now()`) to `pending_storage_deletions`; existing
queued keys remain immediately eligible.
Before rebuilding the dev app container, verify it packages the
[versioned migration resources](../../server/src/main/resources/db/migration/)
from the target revision. The migration history records which version numbers
are reserved.

#### V29 and V30 migration lock impacts

- `V29__user_ai_summary_consent_epoch.sql`: Adds `ai_summary_consent_epoch BIGINT NOT NULL DEFAULT 0 CHECK (ai_summary_consent_epoch >= 0)` to `users`. In PostgreSQL 11+, adding a column with a constant default updates system catalog metadata only without table rewrite (instant, brief `ACCESS EXCLUSIVE` lock).
- `V30__refresh_token_user_index.sql`: Replaces the partial `idx_refresh_user` (`WHERE revoked_at IS NULL`) with full composite index `idx_refresh_user_id` on `refresh_tokens (user_id, id)` to accelerate user-scoped token reads (password change `FOR UPDATE`, logout-all, account deletion replay invalidation).
  - **Lock impact on a large `refresh_tokens` table**: Because Flyway executes migrations within transactions where PostgreSQL disallows the `CONCURRENTLY` option, `CREATE INDEX` runs without `CONCURRENTLY` and acquires a `SHARE` lock on the `refresh_tokens` table. A `SHARE` lock permits concurrent `SELECT` queries but **blocks all concurrent writes** (`INSERT`, `UPDATE`, `DELETE`). Since every user authentication, token refresh rotation, and logout writes to `refresh_tokens`, any write traffic during this migration will queue behind the `SHARE` lock. On a table with a large volume of refresh tokens, building this index can block authentication writes for seconds or minutes, risking connection pool saturation and HTTP timeouts. In high-traffic deployments, operators should pre-create the index concurrently out-of-band (`CREATE INDEX CONCURRENTLY idx_refresh_user_id ON refresh_tokens (user_id, id);`) and drop the old index (`DROP INDEX CONCURRENTLY idx_refresh_user;`) before applying Flyway migrations, or execute the deployment during a planned maintenance window.

```sh
bash demo/backup.sh
docker compose build app
docker compose up -d app
```

If a migration fails, keep the app stopped while investigating. Recovery to a
pre-upgrade database state requires restoring the pre-upgrade backup; starting
an older app against a newer schema is not a rollback procedure.

## Data retention and cleanup

Retention cleanup runs in the server process. Every job is disabled by default,
and the global switch is also off. When enabled, the scheduler executes at most
one ordered batch per enabled job per interval. Database batches use
`SKIP LOCKED`; batch size, statement timeout, and transaction timeout are
validated and bounded. Start with dry-run counts, review the metrics and
retention policy, then explicitly disable dry-run before allowing deletion.

For example, this enables only the expired idempotency cleanup in dry-run mode:

```sh
export NEXACHAT_RETENTION_ENABLED=true
export NEXACHAT_RETENTION_IDEMPOTENCY_ENABLED=true
export NEXACHAT_RETENTION_DRY_RUN=true
```

The same three-switch rule applies to translation cleanup: set
`NEXACHAT_RETENTION_ENABLED=true`, `NEXACHAT_RETENTION_DRY_RUN=false` after
review, and `NEXACHAT_RETENTION_TRANSLATION_CACHE_ENABLED=true` /
`NEXACHAT_RETENTION_TRANSLATION_LIMITS_ENABLED=true` as needed. The provider
stack and timeouts for translation are the shared `NEXACHAT_SUMMARY_LLM_*`
values; `NEXACHAT_RAG_ASK_PROVIDER_FIRST_ENABLED` (default `false`) selects
provider-first RAG ask routing.

After reviewing `nexachat.retention.rows.observed`, set
`NEXACHAT_RETENTION_DRY_RUN=false` to delete eligible rows in batches. Restart
the server after changing environment values. Supply these values to the server
process through the deployment's environment configuration; setting them only
in a host shell does not pass them into a container. The checked-in Compose demo forwards every `NEXACHAT_RETENTION_*` variable from
`.env` into the `app` service (defaults keep all jobs off). Do not enable the
global switch alone if no cleanup job should run.

All retention properties, their environment variables, and defaults are listed
below. Every job-level `enabled` switch defaults to `false`.

| Property | Environment variable | Default | Effect / validation |
| --- | --- | --- | --- |
| `nexachat.retention.enabled` | `NEXACHAT_RETENTION_ENABLED` | `false` | Global opt-in. |
| `nexachat.retention.dry-run` | `NEXACHAT_RETENTION_DRY_RUN` | `true` | Count candidates without deleting. |
| `nexachat.retention.batch-size` | `NEXACHAT_RETENTION_BATCH_SIZE` | `100` | Rows per job batch; 1–500. |
| `nexachat.retention.statement-timeout-ms` | `NEXACHAT_RETENTION_STATEMENT_TIMEOUT_MS` | `2000` | PostgreSQL statement timeout; 100–30000 ms. |
| `nexachat.retention.transaction-timeout-seconds` | `NEXACHAT_RETENTION_TRANSACTION_TIMEOUT_SECONDS` | `15` | Per-job transaction timeout; 5–60 s. |
| `nexachat.retention.interval-ms` | `NEXACHAT_RETENTION_INTERVAL_MS` | `3600000` | Scheduler delay; 60000–86400000 ms. |
| `nexachat.retention.jobs.join-requests.enabled` | `NEXACHAT_RETENTION_JOIN_REQUESTS_ENABLED` | `false` | Remove only reviewed requests after the retention age. |
| `nexachat.retention.jobs.join-requests.retention-days` | `NEXACHAT_RETENTION_JOIN_REQUESTS_RETENTION_DAYS` | `30` | Age from `reviewed_at`; 1–3650 days. Pending requests are preserved. |
| `nexachat.retention.jobs.invite-bans.enabled` | `NEXACHAT_RETENTION_INVITE_BANS_ENABLED` | `false` | Remove link-specific bans after the grace period only when the same user has no pending request on that link. Global bans are preserved. |
| `nexachat.retention.jobs.invite-links.enabled` | `NEXACHAT_RETENTION_INVITE_LINKS_ENABLED` | `false` | Remove expired, revoked, or used-up links after grace, once requests and link-specific bans are gone. |
| `nexachat.retention.jobs.invite-links.grace-days` | `NEXACHAT_RETENTION_INVITE_LINKS_GRACE_DAYS` | `30` | Grace after expiry/revocation/last use; 1–365 days. |
| `nexachat.retention.jobs.idempotency.enabled` | `NEXACHAT_RETENTION_IDEMPOTENCY_ENABLED` | `false` | Remove expired request replay records. |
| `nexachat.retention.jobs.idempotency.ttl-hours` | `NEXACHAT_RETENTION_IDEMPOTENCY_TTL_HOURS` | `24` | Idempotency record age; 1–8760 hours. |
| `nexachat.retention.jobs.refresh-tokens.enabled` | `NEXACHAT_RETENTION_REFRESH_TOKENS_ENABLED` | `false` | Remove expired or revoked refresh tokens after the retention age. |
| `nexachat.retention.jobs.refresh-tokens.retention-days` | `NEXACHAT_RETENTION_REFRESH_TOKENS_RETENTION_DAYS` | `30` | Age; 1–3650 days. |
| `nexachat.retention.jobs.device-tokens.enabled` | `NEXACHAT_RETENTION_DEVICE_TOKENS_ENABLED` | `false` | Remove stale device tokens. |
| `nexachat.retention.jobs.device-tokens.stale-days` | `NEXACHAT_RETENTION_DEVICE_TOKENS_STALE_DAYS` | `180` | Age since last use, or since update for never-used tokens; 1–3650 days. |
| `nexachat.retention.jobs.reminders.enabled` | `NEXACHAT_RETENTION_REMINDERS_ENABLED` | `false` | Remove only fired one-shot reminders. |
| `nexachat.retention.jobs.reminders.retention-days` | `NEXACHAT_RETENTION_REMINDERS_RETENTION_DAYS` | `30` | Age since fire; 1–3650 days. Recurring and unfired reminders remain. |
| `nexachat.retention.jobs.polls.enabled` | `NEXACHAT_RETENTION_POLLS_ENABLED` | `false` | Redact aged poll payloads and remove options/votes. The poll row remains as a change-feed tombstone. |
| `nexachat.retention.jobs.polls.retention-days` | `NEXACHAT_RETENTION_POLLS_RETENTION_DAYS` | `365` | Age from the earliest close, scheduled close, or deletion time; 1–3650 days. |
| `nexachat.retention.jobs.call-records.enabled` | `NEXACHAT_RETENTION_CALL_RECORDS_ENABLED` | `false` | Remove only ended call records. |
| `nexachat.retention.jobs.call-records.retention-days` | `NEXACHAT_RETENTION_CALL_RECORDS_RETENTION_DAYS` | `365` | Age since end; 1–3650 days. |
| `nexachat.retention.jobs.attachments.enabled` | `NEXACHAT_RETENTION_ATTACHMENTS_ENABLED` | `false` | Remove eligible attachment rows after safe-key/reference checks and queue their objects for post-commit deletion. |
| `nexachat.retention.jobs.attachments.unbound-hours` | `NEXACHAT_RETENTION_ATTACHMENTS_UNBOUND_HOURS` | `24` | Age for uploads not bound to a message; 1–8760 hours. |
| `nexachat.retention.jobs.attachments.deleted-message-days` | `NEXACHAT_RETENTION_ATTACHMENTS_DELETED_MESSAGE_DAYS` | `30` | Age since message soft deletion; 1–3650 days. |
| `nexachat.retention.jobs.message-tombstones.enabled` | `NEXACHAT_RETENTION_MESSAGE_TOMBSTONES_ENABLED` | `false` | Clear old tombstone content, mention flags, embeddings, and mention rows; message rows remain. |
| `nexachat.retention.jobs.message-tombstones.retention-days` | `NEXACHAT_RETENTION_MESSAGE_TOMBSTONES_RETENTION_DAYS` | `30` | Age since soft deletion; 1–3650 days. |
| `nexachat.retention.jobs.reaction-events.enabled` | `NEXACHAT_RETENTION_REACTION_EVENTS_ENABLED` | `false` | Remove old reaction delta events. |
| `nexachat.sync.reaction-retention-days` | `NEXACHAT_SYNC_REACTION_RETENTION_DAYS` | `30` | Reaction event retention horizon; 1–3650 days. Clients older than this window receive a full reaction refresh. |
| `nexachat.retention.jobs.summaries.enabled` | `NEXACHAT_RETENTION_SUMMARIES_ENABLED` | `false` | Remove expired message summaries. |
| `nexachat.retention.jobs.summary-limits.enabled` | `NEXACHAT_RETENTION_SUMMARY_LIMITS_ENABLED` | `false` | Remove expired summary request windows. |
| `nexachat.retention.jobs.summary-limits.minute-retention-days` | `NEXACHAT_RETENTION_SUMMARY_LIMITS_MINUTE_DAYS` | `1` | Keep minute windows for 1–30 days. |
| `nexachat.retention.jobs.summary-limits.day-retention-days` | `NEXACHAT_RETENTION_SUMMARY_LIMITS_DAY_DAYS` | `2` | Keep day windows for 1–365 days. |
| `nexachat.retention.jobs.rag-cache.enabled` | `NEXACHAT_RETENTION_RAG_CACHE_ENABLED` | `false` | Remove expired RAG answer cache records. |
| `nexachat.retention.jobs.rag-limits.enabled` | `NEXACHAT_RETENTION_RAG_LIMITS_ENABLED` | `false` | Remove expired RAG request windows. |
| `nexachat.retention.jobs.rag-limits.minute-retention-days` | `NEXACHAT_RETENTION_RAG_LIMITS_MINUTE_DAYS` | `1` | Keep minute windows for 1–30 days. |
| `nexachat.retention.jobs.rag-limits.day-retention-days` | `NEXACHAT_RETENTION_RAG_LIMITS_DAY_DAYS` | `2` | Keep day windows for 1–365 days. |
| `nexachat.retention.jobs.translation-cache.enabled` | `NEXACHAT_RETENTION_TRANSLATION_CACHE_ENABLED` | `false` | Remove expired translation cache rows (`message_translations.expires_at`). |
| `nexachat.retention.jobs.translation-limits.enabled` | `NEXACHAT_RETENTION_TRANSLATION_LIMITS_ENABLED` | `false` | Remove stale translation request windows. |
| `nexachat.retention.jobs.translation-limits.minute-retention-days` | `NEXACHAT_RETENTION_TRANSLATION_LIMITS_MINUTE_DAYS` | `1` | Keep minute windows for 1-30 days. |
| `nexachat.retention.jobs.translation-limits.day-retention-days` | `NEXACHAT_RETENTION_TRANSLATION_LIMITS_DAY_DAYS` | `2` | Keep day windows for 1-365 days. |

The scheduler reports Micrometer counters `nexachat.retention.job.runs`
(tagged by job and outcome), `nexachat.retention.rows.observed`,
`nexachat.retention.rows.deleted`, `nexachat.retention.files.deleted`, and
`nexachat.retention.job.errors`. Dry-run rows are reported as observed; deletion
and file counters increase only when the corresponding removal succeeds.
Attachment, public-feed image, and expired presigned-upload cleanup deletes
the database row together with a `pending_storage_deletions` queue entry in one
transaction, then removes the storage object only after that commit; a failed
object delete stays queued and is retried by the next run of the job, so a
rollback can never leave a DB row pointing at a missing object or delete an
object whose reservation row survived. The first retry stays immediately
eligible; after repeated failures a key backs off exponentially up to one day
(V65) so a small set of failing objects cannot starve newer pending deletes.

Message, conversation, and user rows are never removed by these jobs. Poll
records stay as compact versioned tombstones so existing change-feed cursors
continue to work. Enable retention in a private/staging environment first and
compare the dry-run counts with your organization's retention requirements.

### Reconciling interrupted uploads

Uploads store the object before a short database bind transaction. A failed or
rolled-back bind attempts to delete that object; a cleanup failure is logged as
`Could not delete stored file`. A process crash after storage succeeds and
before the bind cannot run compensation. There is no durable upload ledger or
automatic attachment-object sweep. The avatar sweep below is disabled by
default and covers only `avatars/`.

For a bounded reconciliation, use a maintenance window:

1. Pause uploads and all writers that can adopt or remove file references
   (message sends, profile/group changes, account deletion and retention), and
   disable the avatar sweep. Drain in-flight requests and storage calls before
   taking inventories; if draining cannot be proved, postpone deletion. Keep a
   restorable database/object backup.
2. Inventory only `attachments/` and `avatars/` in the configured storage root
   or private bucket, recording exact key and last-modified time. Use local file
   listing or the provider's paginated object inventory; do not expose private
   objects or credentials. Start with one reviewed batch of at most 100 old
   keys, with an age margin beyond the longest in-flight upload/incident window.
   Age alone does not prove an orphan.
3. Export **all** `message_attachments.storage_key` values, including unbound
   uploads and rows attached to deleted messages. Also export non-null
   `users.avatar_url` and `conversations.avatar_url`; normalize their URI paths
   under `/api/v1/files/` to storage keys (including legacy absolute URLs,
   queries and percent encoding). An attachment key may also be a group avatar.
   Preserve every referenced key. Treat malformed/ambiguous references as a
   reason to keep the object and investigate.
4. Compare the inventories offline. Record candidate keys, timestamps and why
   no row references them. Recheck those exact keys against a fresh database
   export while writers remain paused. Back up/quarantine each approved object
   before deleting it through the configured storage backend. Never infer that
   an unbound attachment row or a recent object is disposable.
5. Verify referenced objects still exist, retain the reconciliation receipt and
   backups, then resume writers and restore prior scheduler settings. Restore a
   mistakenly removed object at its exact key from backup. Do not delete DB rows
   or enable a new sweeper as part of this procedure.

### Orphaned-avatar sweep

User and group avatars are written under `avatars/`. Replacement and account
deletion remove the file they supersede, but files orphaned before that
behaviour (or left by an interrupted upload) need an operator-run sweep. The
sweep is disabled by default and counts only in dry-run mode. Each run lists
`avatars/`, keeps every key referenced by `users.avatar_url` or
`conversations.avatar_url` and every file younger than the grace age, then
deletes at most one bounded batch of the rest. Only keys shaped like a
server-generated avatar are eligible; hand-placed files are ignored. Runs are
serialized across instances with a PostgreSQL advisory lock.

With the `s3` provider, the same sweep uses paginated `ListObjectsV2` requests
for the `avatars/` prefix; with the `azure` provider it uses paginated Azure
container list requests for the same prefix. Age ordering and deletion limits
remain unchanged.

```sh
export NEXACHAT_AVATAR_SWEEP_ENABLED=true
export NEXACHAT_AVATAR_SWEEP_DRY_RUN=true
```

Review the `nexachat.avatar.sweep.files.observed` counter, then set
`NEXACHAT_AVATAR_SWEEP_DRY_RUN=false` to delete eligible files. Each interval
removes at most the configured batch, so a large backlog drains over several
runs. Logs and metrics contain counts only, never file names or user
identifiers.

| Property | Environment variable | Default | Effect / validation |
| --- | --- | --- | --- |
| `nexachat.avatar-sweep.enabled` | `NEXACHAT_AVATAR_SWEEP_ENABLED` | `false` | Opt-in scheduler switch. |
| `nexachat.avatar-sweep.dry-run` | `NEXACHAT_AVATAR_SWEEP_DRY_RUN` | `true` | Count candidates without deleting. |
| `nexachat.avatar-sweep.batch-size` | `NEXACHAT_AVATAR_SWEEP_BATCH_SIZE` | `100` | Files per run; 1–500. |
| `nexachat.avatar-sweep.min-age-hours` | `NEXACHAT_AVATAR_SWEEP_MIN_AGE_HOURS` | `24` | Grace age for the upload-to-reference window; 1–720 hours. |
| `nexachat.avatar-sweep.interval-ms` | `NEXACHAT_AVATAR_SWEEP_INTERVAL_MS` | `86400000` | Scheduler delay; 60000–86400000 ms. |

The scheduler reports `nexachat.avatar.sweep.runs` (tagged by outcome),
`nexachat.avatar.sweep.files.observed`, `nexachat.avatar.sweep.files.deleted`,
`nexachat.avatar.sweep.files.kept` (tagged by reason), and
`nexachat.avatar.sweep.errors`.

## JWT secret rotation

`JWT_SECRET` signs access JWTs. In the `prod` profile,
`ProductionJwtSecretGuard` refuses to start with the repository's development
default or a secret with fewer than eight distinct characters; HS256 still
requires at least 32 bytes. Replacing the secret and restarting the app
invalidates all access JWTs signed with the old value; clients must refresh or
sign in again. Refresh tokens are separate opaque values stored in the database as
SHA-256 hashes, so rotating the signing secret does not revoke those refresh
tokens. All app instances in a deployment must use the same current secret.

## Android release

The Android release build produces hardened, minified, and resource-shrunk artifacts (`app-release.apk` / `app-release.aab`) with R8 full mode enabled.

### Signing configuration hygiene

Signing credentials must never be committed to the repository. The build configuration in `android/app/build.gradle` resolves release signing inputs from environment variables, Gradle properties, or an untracked `release/keystore/signing.properties` file:

- **Environment variables**: `RELEASE_STORE_FILE`, `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS`, `RELEASE_KEY_PASSWORD`
- **Gradle project properties**: `releaseStoreFile`, `releaseStorePassword`, `releaseKeyAlias`, `releaseKeyPassword`
- **Local properties file**: `release/keystore/signing.properties` (gitignored) with keys `storeFile`, `keystore.storePassword`, `keyAlias`, `keyPassword`

If release packaging is requested (`assembleRelease`, `packageRelease`, `bundleRelease`) without complete signing credentials and without the unsigned flag, the build fails immediately with a descriptive error.

For CI pipelines, local testing, or verification without signing keys, pass `-PskipSigning` (or set `SKIP_SIGNING=true`) to build an unsigned release artifact:

```sh
cd android
./gradlew :app:assembleRelease -PskipSigning --no-parallel --max-workers=2
```

The resulting unsigned APK is located at `android/app/build/outputs/apk/release/app-release-unsigned.apk`.

`tools/release/sign-release.sh` accepts `MAJOR.MINOR.PATCH` tags, optionally with a
leading `v`; it sets Android `versionName` to the normalized tag and derives
`versionCode = MAJOR * 1000000 + MINOR * 1000 + PATCH`. Minor and patch
components are limited to 0–999 and Android's version-code ceiling is enforced.
Direct Gradle builds can set `-PreleaseVersionName` and
`-PreleaseVersionCode`; without them, project defaults remain `1.0.0` and `1`.

### Hardening and security boundaries

1. **R8 full mode and resource shrinking**: Enabled via `android.enableR8.fullMode=true` in `gradle.properties`, and `minifyEnabled true`, `shrinkResources true` in `build.gradle`. Dead code, unused resources, and unneeded metadata are stripped.
2. **Reflective ProGuard keep rules**: Rules in `android/app/proguard-rules.pro` retain names and signatures for reflective Moshi DTOs (network/STOMP, ask, summary, archive, poll, label, invite and reminder models), Retrofit API interfaces, Room entities/DAOs/migrations, Hilt entry points, WorkManager workers (`OutboxSyncWorker`, `DeviceTokenSyncWorker`), Media3/ExoPlayer components, Glide modules, WebRTC native JNI methods, and Firebase Messaging. After building a release variant, run `python tools/checks/check-release-r8-mapping.py` to check the mapping file for the app's reflective class names.
3. **Network security**: Cleartext HTTP/WS is disabled globally in production (`android/app/src/main/res/xml/network_security_config.xml` has `cleartextTrafficPermitted="false"` with zero exemptions). Cleartext access to `10.0.2.2` (emulator) and LAN dev IPs is strictly isolated to the `debug` and `localSmoke` variants (`android/app/src/debug/res/xml/network_security_config.xml`, `android/app/src/localSmoke/res/xml/network_security_config.xml`).
4. **App backup disabled (`android:allowBackup="false"`)**: Backups are disabled to prevent extraction of sensitive local data via `adb backup` or cloud sync. Allowing backup would expose:
   - Decrypted SQLite database containing cached messages, contact lists, conversation watermarks, and drafts.
   - Session tokens and user authentication state stored in DataStore preferences.
   - Downloaded attachment files and cached media in the application cache directory.
5. **No sensitive logging**: `HttpLoggingInterceptor` is stripped in release builds (`BuildConfig.DEBUG` guarded), and no tokens, credentials, or payload bodies are logged.

## Static site: web account deletion (lost device)

The public page `site/delete-account.html` can call the unauthenticated account-deletion OTP endpoints when the API origin is configured at deploy time. The repository ships with an empty API base so browsers make no cross-origin requests until an operator enables the flow.

1. **HTML meta** — Set `content` on `<meta name="nexachat-api-base" content="...">` in `site/delete-account.html` to the HTTPS API origin (no trailing slash), e.g. `https://api.nexachat.io.vn`. Rebuild or redeploy the static site after editing.
2. **Content-Security-Policy** — In `site/vercel.json`, set the global `connect-src` directive to the same API origin (replacing `'none'`). The meta value and the CSP value must change together; an empty meta with a configured origin, or a configured meta with `connect-src 'none'`, fails the site gate.
3. **Server CORS** — Set `NEXACHAT_CORS_ALLOWED_ORIGINS` on the API to include exactly `https://nexachat.io.vn` (and `https://www.nexachat.io.vn` only if you serve the apex redirect host). No wildcard; omitting the site origin blocks browser `fetch` from the deletion form.

`python site/check.py` gates the meta tag, external `delete-account.js`, the default-or-configured `connect-src` pair, and these operator notes.

## Run CI checks locally

The GitHub workflow runs Maven verification with a job-local PostgreSQL 16
service, Android unit tests/lint/debug assembly, Markdown link and static-site
checks, Android string/plural/a11y checks, `actionlint`, shell syntax checks,
and a committed-secret scan. Equivalent local commands are:

```sh
(cd server && mvn -B verify)
(cd android && ./gradlew testDirectDebugUnitTest testPlayDebugUnitTest lintDirectDebug lintPlayDebug assembleDebug --no-daemon --no-parallel --max-workers=1)
python tools/checks/check-markdown-links.py
python site/check.py
python tools/checks/check-android-strings.py
bash -n demo/*.sh tools/*.sh
```

For local server verification, set `IT_DB_URL`, `IT_DB_USER`, and
`IT_DB_PASSWORD` to a private, disposable PostgreSQL test database; for the
local Compose PostgreSQL host, use port `5433` and create a separate test
database first. Then run `(cd server && mvn -B verify)`. The integration tests
run Flyway and write test data, so do not point them at the app database or a
shared/production database. Unset every inherited `FCM_*` environment variable
before testing: `FCM_ENABLED=true` selects the real Google gateway, while the
credential and URL overrides can enable external calls or route them away from
the local fake endpoints. The default is the mock gateway. The Android command
above limits workers to avoid competing with other local Gradle builds. Run
`shellcheck demo/*.sh tools/*.sh` when ShellCheck is installed.

## Audit command status

These results describe this release-audit run. `NOT_RUN` commands are operator
examples whose effects were intentionally not triggered during the audit.

| Command | Result |
|---|---|
| `docker compose config --quiet` | PASS |
| `python` YAML parse of `.github/workflows/ci.yml` | PASS |
| `.env.example` placeholder-only check | PASS — checked without displaying values |
| `docker compose up -d db app` | NOT_RUN — would start/reconcile shared services |
| `docker compose ps` | PASS — existing `nexachat-app-1` and `nexachat-db-1` were healthy |
| `curl -fsS http://localhost:8080/actuator/health` | PASS — `{"status":"UP"}` |
| `docker compose stop app db` / `docker compose start db app` | NOT_RUN — would change shared service state |
| `docker compose logs --tail=200 -f app` / `docker compose logs --tail=200 db` | NOT_RUN — live log inspection not required |
| `bash demo/backup.sh` | NOT_RUN — would create a local DB backup |
| Restore command above | NOT_RUN — writes/replaces database data |
| `docker compose build app` / `docker compose up -d app` | NOT_RUN — would replace/restart the shared app |
| `docker build --tag nexachat-app:ops-check ./server` | PASS — fresh source snapshot; image size 493 MB; Maven test execution skipped in image build |
| `docker run --rm --entrypoint id nexachat-app:ops-check` | PASS — UID/GID `10001`, non-root `nexachat` |
| `docker image inspect nexachat-app:ops-check` | PASS — layered `JarLauncher` entrypoint, 13 layers |
| `docker image rm nexachat-app:ops-check` | PASS — only the temporary audit tag removed |
| `cd server && mvn -q -Dtest=ProductionConfigurationTest test` | PASS — 6 tests, 0 failures/errors/skips |
| `(cd server && mvn -B verify)` | NOT_RUN — full suite not run by this worker |
| `(cd android && ./gradlew testDebugUnitTest lintDebug assembleDebug --no-daemon --no-parallel --max-workers=1)` | NOT_RUN — another Gradle daemon was BUSY |
| Android release build `android/gradlew.bat :app:assembleRelease -PskipSigning --no-parallel --max-workers=2` | PASS — unsigned APK generated (`app-release-unsigned.apk`, 28.58 MB), R8 full mode minification and resource shrinking enabled, 0 errors |
| `python -B tools/checks/check-markdown-links.py docs/operations/operations.md` | PASS — no broken relative links |
| `python -B tools/checks/check-markdown-links.py` | PASS — 56 relative links checked across 43 files |
| `bash -n demo/*.sh tools/*.sh` | PASS |
| Python syntax and `--help` checks for the root `tools/*.py` scripts | PASS |
| `python -B tools/demo/test_seed_demo_chat.py` | PASS — 5 tests |
| `shellcheck demo/*.sh tools/*.sh` | NOT_RUN — ShellCheck is not installed |
| `actionlint .github/workflows/ci.yml` | NOT_RUN — actionlint is not installed |
| GitHub Actions workflow run | NOT_RUN — static workflow configuration is not live CI evidence |
| Database-readiness and log commands in Troubleshooting | NOT_RUN — conditional operator examples |
| `git diff --check` | PASS — no whitespace errors; Git reported expected line-ending notices |

## Investigating login activity

In Admin → Users, open an account, select a purpose and time window, then **View history**.
Only ADMIN can inspect these records. Choose **Other accounts using this IP** on a specific
event to compare registrations, first/last use, frequency and suspension status. Open a
match to review the account. A shared IP may reflect a household, mobile gateway, VPN
or proxy. Check reports and other evidence before using existing moderation actions.

V71 records successful phone/password, email/password and Google session issuance
(including signup) from native and Social endpoints. No backfill, failures, token
rotation, restore or account linking. The insert shares the login transaction.
A database write failure rolls it back. The address is the one observed by the server.
Configure trusted proxy CIDRs, overwritten client header and Vercel origin secret as in
[Render routing](deploy-render.md). Test distinct clients after deployment. Known
proxy fallback is recorded as unknown. An unconfigured proxy can look like a client.

The server restricts reads to 30 days, runs hourly expiry and erases records on account
deletion. POST under `/api/v1/admin/users/{userId}/login-history` for history or append
`/{eventId}/shared-ip` for matches. Both accept JSON with purpose (FRAUD, IMPERSONATION,
HARASSMENT or SECURITY), days (1–30), page (zero-based), returning items (up to 10)
and hasMore. Reads use a separate per-admin bucket at the configured reveal rate and
log LOGIN_HISTORY_VIEW or LOGIN_IP_COMPARE with actor, purpose, target, window and
page. Target addresses are excluded from audit details. In Users, open the account,
choose a reason and time range, then select **View history**. Compare from a known
IP row and use **Login history** to return to the same page. Changing either filter
clears results and requires another explicit read. Clear the panel before sharing
a screen. Deploy the migrated server before the matching admin bundle.

### V74 and V75 writer cutover

Verify a restorable database backup and the immutable image first. Drain secondary
instances before the last V73 writer stops. Check the live Render health path.
If the service uses the blueprint readiness probe, record the original value
and temporarily select /actuator/health/liveness before deploying maintenance.
On Render set `NEXACHAT_MAINTENANCE_ONLY=true`
for the new revision during the drain. This mode starts only the HTTP listener on
PORT (default 8080). Only GET /actuator/health/liveness returns 200. All other routes
return 503 with Retry-After. Verify the maintenance header and allow old requests to
drain. Confirm that the previous Render deployment is deactivated.
Stop the last old writer, take the final encrypted snapshot and verify it,
then start one new primary. Require successful Flyway history through V75 and
readiness before clearing NEXACHAT_MAINTENANCE_ONLY and deploying the same
revision on the secondary. Verify readiness and restore the original health
path if it was changed.
If cutover stops before migration, restore the prior healthy revision. After migration
use a V75-compatible image and fix forward. Keep the old upload writers offline.

Set HARDEN_P2_QUOTA_STORE_MODE=enforce. Retention review uses NEXACHAT_RETENTION_ENABLED
and NEXACHAT_RETENTION_DRY_RUN both true, with the ATTACHMENTS, PUBLIC_FEED and
PRESIGNED_UPLOADS job switches enabled. Check dry-run metrics before considering
any separate deletion decision. E2EE v2 signing is required by the V102 default
runtime policy; keep the device-verification UX under review.

The direct API rejects declared crawler products listed in denied-agent-products.txt.
The parity test compares the list with site/robots.txt. Headless QA browsers remain
supported. An ordinary browser identifier cannot establish who is using a client.
Keep API authentication and rate limits in place. The weekly security contact
workflow fails within 45 days of expiry so maintainers can review and renew both copies.
