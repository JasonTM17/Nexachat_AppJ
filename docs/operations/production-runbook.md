# Production Runbook

Operational runbook for the NexaChat production deployment. The primary API is
an always-on Azure VM behind Caddy; Render Free is the manual backup/failover
target, and the database, Azure Blob container and Vercel site are shared.
Primary rollout steps live in [deploy-azure.md](deploy-azure.md); backup
deployment lives in [deploy-render.md](deploy-render.md).

## 1. Production Topology

| Component | Provider / Tier | Region | Coordinates / Endpoints | Notes |
|---|---|---|---|---|
| **Primary API** | Azure Linux VM `nexachat-vm` (resource group `NEXACHAT-PROD-RG`) | Operator-managed VM | `104.208.81.127` (SSH user `azureuser`), app directory `/opt/nexachat`, service `nexachat-app` | Always-on primary. Caddy terminates TLS for `https://api.nexachat.io.vn`; image `ghcr.io/jasontm17/nexachat_appj/nexachat-server:sha-<7>` with revision label checked before rollout. Compose/env files on the VM are not tracked in the repository. Rollout and rollback: [deploy-azure.md](deploy-azure.md). |
| **Backup Web Service** | Render Free Tier (512 MB RAM, 0.1 vCPU) | Singapore (`singapore`) | `https://nexachat-api-rl1v.onrender.com` (service `srv-dbq87hon74is73cdqhkg`) | Manual-deploy backup/failover only; not kept warm. TLS terminated by Render reverse proxy. The older `nexachat-api.onrender.com` hostname is not the NexaChat API. See [deploy-render.md](deploy-render.md). |
| **Database** | Azure Database for PostgreSQL Flexible Server (PostgreSQL 18.7), shared by primary and backup; compute/storage tier and host are Azure portal settings not recorded in the repository | Provider region shown in the Azure portal | Azure PostgreSQL Flexible Server endpoint (`*.postgres.database.azure.com:5432`, database `nexachat`) | TLS required (`sslmode=require`). Use a direct PostgreSQL connection; a transaction-mode pooler conflicts with session advisory locks used by Flyway and ScheduledAdvisoryLock (`docs/operations/deploy-render.md` §1). Provider-native backup/PITR retention and plan tier are Azure portal settings; the historical Neon Serverless setup is optional/standalone only and not the production database. |
| **Object Storage** | Azure Blob Storage (shared private container with the primary Azure API); legacy Supabase Storage S3 bucket | Shared with the primary Azure API | Azure Blob endpoint (`NEXACHAT_STORAGE_PROVIDER=azure`) | New uploads: user avatars (`avatars/`), message attachments (`attachments/`) and feed media; max file size 25 MB. The former Supabase S3 bucket retains historical files only. |
| **Push Notifications** | Firebase Cloud Messaging (FCM v1) | Global / Google Cloud | `fcm.googleapis.com` | OAuth2 service-account authentication via `FCM_SERVICE_ACCOUNT_JSON`. |
| **Realtime Bridge (Opt-in)** | Firebase Realtime Database (RTDB) | Singapore / Asia-SE1 | `https://<project>-default-rtdb.asia-southeast1.firebasedatabase.app` | Ephemeral presence, typing, and call-status projection. Security rules in `tools/firebase-rules/database.rules.json`. |
| **Static Web Site** | Vercel (Hobby Free tier), project `prj_eanbAYRy8PomolDiKMnfT1NLOpPh` | Global Edge | `https://nexachat.io.vn` | Serves `site/` static landing page, `/admin/` bundle, `/.well-known/assetlinks.json`, `/join/*` fallback, `/delete-account.html`, and the `/api/social/*` rewrite to the API. |
| **Client Distribution** | GitHub Releases | Global CDN | `github.com/JasonTM17/Nexachat_AppJ/releases/latest` | Signed release APK (`nexachat-vX.Y.Z.apk`) and Play bundle (`.aab`) published directly on tag release. |

---

## 2. Deploy and Rollback Procedures

### Primary API (Azure VM)

The primary release is an immutable-image rollout on `nexachat-vm`; follow
[deploy-azure.md](deploy-azure.md). In short:

1. **Verify the SHA**: the target 40-character SHA on `main` has a green CI run
   including `publish-container`, which pushes
   `ghcr.io/jasontm17/nexachat_appj/nexachat-server:sha-<7>` with
   `org.opencontainers.image.revision=<full-sha>`.
2. **Rollout**: pull that `sha-<7>` tag, verify its revision label, tag the
   previous image for rollback, retag `nexachat-app:azure-prod`, run
   `docker compose up -d --pull never --no-build --no-deps nexachat-app`, wait
   for `running`/`healthy` with zero restarts, and confirm the `.env`/compose
   config hash is unchanged.
3. **Post-deploy**: check `/actuator/health`, `/actuator/health/readiness`,
   `tools/ops/prod-smoke.sh` and the site/admin smoke, and verify
   `NEXACHAT_TRUSTED_PROXY_CIDRS` / `NEXACHAT_VERCEL_ORIGIN_SECRET` behavior
   when the edge changes.
4. **Rollback**: retag the saved previous image ID as `nexachat-app:azure-prod`
   and recreate `nexachat-app`; see the migration constraint below.

### Backup API (Render)

1. **Trigger**: manual deploy of the exact commit SHA via the Render API or
   Dashboard ([deploy-render.md](deploy-render.md)). Pushing to `main` does
   not deploy the backup service.
2. **Build**: Render builds the container using `server/Dockerfile` (multi-stage Maven build with Eclipse Temurin 21 JRE noble runtime).
3. **Startup & Migrations**:
   - JVM flags configure cgroup memory allocation: the `render.yaml` `JAVA_OPTS` block (`render.yaml:58-68`) is the source of truth for the Render backup service (`-XX:MaxRAMPercentage=50.0`, `-XX:+UseSerialGC`, `-Xss512k`, `-XX:MaxMetaspaceSize=192m`, `-XX:TieredStopAtLevel=1`, `-XX:+ExitOnOutOfMemoryError`, and AppCDS archive `-XX:SharedArchiveFile=/app/application.jsa`), overriding the container image default at `server/Dockerfile:113`. Readiness is locally measured at 120–185 s with the archive and 167–328 s without, at 0.1 CPU / 512 MB (readiness on Render not yet measured).
   - `ProductionDataSourceConfiguration` validates that required credentials (`spring.datasource.url`, `spring.datasource.username`, `spring.datasource.password`, and `STORAGE_ROOT` when provider is `local`) are present and non-empty (`server/src/main/java/com/nexachat/config/ProductionDataSourceConfiguration.java:18-30`).
   - `ProductionJwtSecretGuard` validates that `JWT_SECRET` is not the development default and has at least 8 distinct characters (`server/src/main/java/com/nexachat/config/ProductionJwtSecretGuard.java:48`).
   - Flyway executes forward migrations present in the deployed commit (`V1`-`V108`; gaps for reserved versions such as `V21` and `V23` are expected) with validation enabled (`validate-on-migrate: true`, `server/src/main/resources/application-prod.yml:71`).
4. **Health Probe**: Render probes `/actuator/health/readiness` (`render.yaml:37`), which covers `db`, `flyway`, `diskSpace` and `refreshReplay` (Flyway validates at most once per 30 s cache TTL). The Dockerfile `HEALTHCHECK` (`server/Dockerfile:115-116`) and Compose health check probe `/actuator/health/liveness` (`ping` only) and are used by Azure/compose, not Render.
5. **Post-Deploy Smoke Check**: Run `tools/ops/prod-smoke.sh` immediately after deployment completes.

### Rollback Strategy

1. **Primary Azure VM Rollback**:
   - Retag the saved previous image ID (or `nexachat-app:pre-<short>`) as
     `nexachat-app:azure-prod`, recreate `nexachat-app` with
     `docker compose up -d --pull never --no-build --no-deps nexachat-app`, and
     wait for the previous revision label to report healthy. Full steps and
     failure handling: [deploy-azure.md](deploy-azure.md).
2. **Render Backup Redeployment**:
   - Open the Render Dashboard -> Select the backup Web Service -> Navigate to **Deploys**.
   - Locate the previous successful deploy commit and click **Rollback to this deploy**.
3. **Forward-Only Flyway Constraint**:
   - **Critical Rule**: Database migrations are strictly forward-only.
   - If the rolled-back release applied a new Flyway migration (e.g. `V31`), rolling back the application container to an older commit will cause Spring Boot to fail startup because `validate-on-migrate: true` detects applied migrations unknown to the older codebase.
   - **Rollback via Forward Fix**: When a new migration has already run against the shared PostgreSQL database, rollback of application logic must be executed as a **forward fix**:
     1. Create a new commit on `main` that keeps database schema compatibility (or applies a compensating migration `V{N+1}`).
     2. Deploy this new commit to the primary Azure VM (and to the Render backup if it is being kept in sync).
     3. Never manually delete rows from `flyway_schema_history` in production without explicit schema reconciliation.
4. **Backup Topology and Paired Recovery Scope**:
   - **Demo Script Limitation**: `demo/backup.sh` is strictly scoped to local Docker Compose (`docker compose ps -q db`). It cannot connect to the hosted Azure Database for PostgreSQL Flexible Server and cannot back up production object storage (Azure Blob Storage or the legacy Supabase S3 bucket). Running it on production either fails or dumps an unintended local container.
   - **Paired Database and Object Storage Recovery**: Production chat history and media span Azure Database for PostgreSQL Flexible Server 18.7 (relational metadata, messages, users), Azure Blob Storage (new uploads: avatars, attachments, feed media) and the legacy Supabase Storage S3 bucket (historical files). Backups and restores must be coordinated as a consistent pair across the database and both object stores. Restoring database state without corresponding object storage recovery causes dangling attachment references or unrecoverable media loss. **Paired backup tooling:** run `tools/backup/backup.py` with `NEXACHAT_STORAGE_PROVIDER=azure`, the Azure account/container settings, `BACKUP_LEGACY_S3_FALLBACK=1` and the legacy Supabase S3 credentials so one database snapshot captures new Azure uploads and historical Supabase objects (fallback only when Azure returns 404; keys missing from both stores fail closed; see [backup-recovery.md](backup-recovery.md)). Restore remains local-fixture only; retain separate Azure/Supabase-native exports as a backstop for hosted recovery. **No scheduler is included in the repository**: the owner must run scheduled offsite backups (or enable Azure Database for PostgreSQL point-in-time restore/automated backups and Azure Blob protection), record restore-drill evidence and verify freshness with `tools/backup/verify_freshness.py` / the checklist in [backup-recovery.md](backup-recovery.md); RPO/RTO are not yet proven.

---

## 3. Cold-Start Behaviour

### Free-Tier Sleep Cycle

- **Render Web Service (backup/failover)**: Spins down after 15 minutes of zero HTTP traffic because the primary production API is the always-on Azure VM and Render Free is no longer kept warm. The former Supabase `pg_cron` job `nexachat-keep-warm` is retired and inactive. The `prod-keep-warm` GitHub workflow (`.github/workflows/keep-warm.yml`, cron every 10 minutes) remains as a readiness canary for the primary Azure API: it probes `https://api.nexachat.io.vn/actuator/health/readiness` (which includes `db` and `flyway`) and files a `prod liveness failing (keep-warm)` issue when the probe fails, closing it on recovery. Expect Render cold starts when failing over to the backup after idle; the backup is not warmed by the primary canary.
- **Azure Database for PostgreSQL Flexible Server 18.7**: The shared production database is a provisioned Azure Flexible Server instance, not Neon Serverless; it does not use Neon's 5-minute compute auto-suspend or CU-hour free budget. Its compute/storage tier, region and backup retention are Azure portal settings not recorded in the repository (confirm them there). The Render backup's `render` profile keeps a small Hikari pool (`minimum-idle: 0`, 30-minute job cadence) to fit the 512 MB / 0.1 CPU box, while the always-on primary runs default `prod` Hikari settings (`minimum-idle: 2`). Historical standalone Neon deployments remain covered in [deploy-render.md](deploy-render.md#optional-legacy-standalone-neon-setup) and [known-limitations.md](../quality/known-limitations.md).
- **Wake-up Duration**:
  - Total cold start: In local benchmarking capped at 512 MB / 0.1 CPU, Spring Boot reached readiness in 120–185 s with the AppCDS archive and 167–328 s without (readiness on Render not yet measured; the first live Render deploy without AppCDS measured 123 s from container start to a healthy check, with Spring Boot starting in 106.6 s, including the first Flyway run on the shared PostgreSQL database). The Android client waits up to 150 s for health before an auth request, so some cold starts can exceed the client wait.
  - PostgreSQL cold connection open: The Azure Flexible Server instance does not auto-suspend; the first request after Render idle pays container spin-up plus opening a new pooled connection when `minimum-idle: 0`. Legacy standalone Neon deployments add ~1–3 seconds of compute resume on the first query after suspend.

### Upstream and Client Behavior

- **HTTP Status during Wake-up**: Render's ingress proxy may return HTTP `502 Bad Gateway` or `504 Gateway Timeout` to incoming requests while the container is provisioning.
- **Android Client Handling**:
  - The Android networking client intercepts timeouts and `502`/`503`/`504` errors when contacting `api.nexachat.io.vn`.
  - Instead of displaying a hard error, the app displays a localized waiting indicator ("Server is starting, please wait…" / "Máy chủ đang khởi động, vui lòng chờ…").
  - The client executes bounded exponential backoff retries while displaying the waiting state; the retry window is being re-tuned to accommodate cold starts.
- **Connection Pool Safety**:
  - In default production configuration (`server/src/main/resources/application-prod.yml:84-90`), HikariCP is configured with `minimum-idle: 2`, `maximum-pool-size: 10`, `connection-timeout: 30000`, `validation-timeout: 5000`, and `max-lifetime: 1800000`.
  - On Render, the `render` profile (`server/src/main/resources/application-render.yml:20-36`) overrides these defaults with:
    - `maximum-pool-size: 5` (`application-render.yml:27`)
    - `minimum-idle: 0` (`application-render.yml:31`)
    - `idle-timeout: 60000` (`application-render.yml:32`)
    - `connection-timeout: 20000` (`application-render.yml:33`)
    - `validation-timeout: 3000` (`application-render.yml:34`)
    - `max-lifetime: 1200000` (`application-render.yml:35`)
    - `leak-detection-threshold: 60000` (`application-render.yml:36`)
  - Setting `minimum-idle: 0` and `idle-timeout: 60000` releases idle database connections after 1 minute on the Render backup, which keeps the 0.1 CPU / 512 MB instance lean and avoids holding sessions from an asleep Render container. Capping `maximum-pool-size: 5` bounds connection bursts against the shared PostgreSQL server during Render cold wake-up. These overrides do not apply to the primary VM unless its env opts into the `render` profile; the VM runs `prod,json-logs`-style settings with default Hikari sizing unless configured otherwise (not verifiable from the repository).

---

## 4. Where Logs Live

| Log Stream | Location / Access | Format & Content |
|---|---|---|
| **Primary API Application Logs (Azure VM)** | SSH as `azureuser` to `nexachat-vm`, then `docker logs nexachat-app` (or `docker compose logs` in `/opt/nexachat`) | JSON with redaction (`RedactingJsonLayout`, sensitive values scrubbed by `Redactor`) only when the VM profile includes `json-logs`; otherwise the default console pattern has no redaction filter. Not shipped to a central store by the repository; container replacement loses unsaved logs. Container logs should be bounded by Compose `logging` (`max-size: 10m`, `max-file: 5`); verify with `docker inspect nexachat-app --format '{{json .HostConfig.LogConfig}}'` ([deploy-azure.md](deploy-azure.md) §3). |
| **Primary Ingress / TLS** | Caddy on the VM (host logs; not versioned in the repository) | Access/TLS termination for `api.nexachat.io.vn`. |
| **Backup API Application Logs (Render)** | Render Dashboard -> Web Service -> **Logs** tab | Single-line JSON emitted by `RedactingJsonLayout` (`SPRING_PROFILES_ACTIVE=prod,render,json-logs`). Includes timestamp, thread, log level, correlation `traceId`, logger class, and message. Sensitive credentials, JWTs, and message bodies are scrubbed by `Redactor.java`. |
| **Backup Ingress / HTTP Access** | Render Dashboard -> Web Service -> **Metrics** & **Events** tabs | HTTP method, path, response code, request latency, bandwidth egress, and container lifecycle events (spin-down, wake, deploy). |
| **PostgreSQL Logs (Azure)** | Azure portal -> Azure Database for PostgreSQL Flexible Server -> **Monitoring** / **Logs** (metrics, server logs, `pg_stat_statements` if enabled) | Active connections, CPU/memory/storage, slow query logs (>500 ms), failed connections and backup/PITR status. |
| **Vercel Site Logs** | Vercel Dashboard -> Project -> **Deployments** -> Function/Edge logs | Static asset requests, cache hit/miss rates, and edge middleware logs. |
| **Android Client Logs** | Physical device or emulator: `adb logcat -s NexaChat:*` | Release builds disable `HttpLoggingInterceptor` and debug logging; tokens and chat messages are never logged (`docs/operations/operations.md:1116`). |

---

## 5. Production Smoke Testing (`tools/ops/prod-smoke.sh`)

Post-deployment validation is performed using the `tools/ops/prod-smoke.sh` script against the production API.

### Execution Commands

```bash
# 1. Offline self-test (validates script logic and flag parsing without network requests)
bash tools/ops/prod-smoke.sh --self-test

# 2. Read-only production smoke test (safe to run at any time; leaves zero state)
bash tools/ops/prod-smoke.sh https://api.nexachat.io.vn

# 3. Full read/write verification (creates throwaway test account, uploads avatar, deletes account)
bash tools/ops/prod-smoke.sh https://api.nexachat.io.vn --write
```

### Checks Performed by the Script

1. **Cold-Start Health Polling**: Polls `GET /actuator/health` with bounded backoff (up to 120 seconds) until status is `{"status":"UP"}`.
2. **TLS and Security Headers**: Validates HTTPS connectivity with certificate verification. If the API sends `Strict-Transport-Security`, its `max-age` must be positive; a missing header is only a warning because the HTTPS edge may add it, and fails the run only with `--require-hsts`.
3. **CORS Preflight**: Sends `OPTIONS` request with `Origin: https://nexachat.io.vn` for public endpoints and checks `Access-Control-Allow-Origin: https://nexachat.io.vn`.
4. **Authentication Gate**: Probes protected route `GET /api/v1/users/me` without a Bearer token and verifies HTTP `401 Unauthorized` with a documented error code.
5. **Public OTP Endpoint**: Submits `POST /api/v1/auth/password-reset/request` once with a reserved fake phone number; verifies the uniform `202 {}` response without account enumeration.
6. **WebSocket / STOMP Handshake**: Initiates HTTP Upgrade on `/ws` to confirm the realtime gateway is reachable.
7. **Write Verification (when `--write` is specified)**:
   - Registers a temporary user with a reserved test phone number.
   - Authenticates to obtain JWT access and refresh tokens.
   - Uploads a micro-avatar PNG to test production storage persistence (Azure Blob Storage in the current topology).
   - Fetches back the uploaded avatar bytes and verifies content integrity.
   - Calls `DELETE /api/v1/users/me` to exercise account deletion and cleanup.
   - Verifies that subsequent access with the revoked token returns `401 Unauthorized`.

---

## 6. Firebase Emergency Kill Switch (`control/adminDisabled`)

For architecture and security rules details, see [docs/architecture/firebase-realtime.md](../architecture/firebase-realtime.md).

### Contract and Purpose

- In Firebase Realtime Database (RTDB), `/control/adminDisabled` is a persistent operator-controlled boolean flag.
- When set to `true`, every client security rule in `tools/firebase-rules/database.rules.json` denies **all reads and writes** across `/presence`, `/typing`, and `/calls`.
- Client access remains blocked even if a server reconciliation job publishes `/control/enabled: true`.

### Emergency Kill Activation

If client abuse, leaked credentials, or an RTDB loop occurs:

1. **Via Firebase Console**:
   - Open Firebase Console -> Realtime Database -> **Data** tab.
   - Under the root node, navigate to `control`.
   - Set `adminDisabled: true`.
   - Set `enabled: false`.
2. **Via REST API (curl with Google OAuth2 Bearer token)**:
   ```bash
   TOKEN=$(gcloud auth print-access-token)
   RTDB_URL="<FIREBASE_DATABASE_URL value, no trailing slash>"

   # 1. Engage kill switch
   curl -X PUT -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
     -d 'true' "$RTDB_URL/control/adminDisabled.json"

   # 2. Close admission gate
   curl -X PUT -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
     -d 'false' "$RTDB_URL/control/enabled.json"
   ```
3. **Disable Server Bridge**:
   - Set `FIREBASE_REALTIME_ENABLED=false` in `/opt/nexachat/.env` on the primary Azure VM and recreate `nexachat-app` (`docker compose up -d --no-build --no-deps --force-recreate nexachat-app`), and update the Render backup environment variable and redeploy it.
   - Android clients automatically fall back to STOMP over WebSocket.

### Recovery and Re-enabling

1. Verify server health, security rules, and database credentials.
2. In RTDB, set `/control/adminDisabled: false` (or delete the key).
3. Allow the server `FirebaseAuthorizationBackfillJob` to verify migration state, clean up legacy entries, and publish `/control/presencePrivacyVersion: 2` together with `/control/enabled: true`.

---

## 7. Secret Rotation Checklist

Primary secrets live in `/opt/nexachat/.env` on the Azure VM (not tracked in
the repository); the backup copies live in the Render service environment.
Apply each rotation to the primary VM env file and recreate `nexachat-app`
(per [deploy-azure.md](deploy-azure.md)), and apply the same value to the
Render backup where it is kept in sync. The table's Render instructions
describe the backup path; never print secret values or commit the env file.

| Secret | Where It Lives | Impact of Rotation | Step-by-Step Rotation Procedure |
|---|---|---|---|
| **Render API Key** | Operator password manager; CI/CD pipeline secrets (`RENDER_API_KEY`) | CLI/API deploys fail if key is stale; running service is unaffected. | 1. Open Render Dashboard -> Account Settings -> **API Keys**.<br/>2. Click **Create API Key**, label it `nexachat-deploy-<date>`, and copy the value.<br/>3. Update CI/CD secret or local deployment scripts.<br/>4. Test access: `curl -H "Authorization: Bearer $KEY" https://api.render.com/v1/services`.<br/>5. Delete the old API key in Render Dashboard. |
| **Database Password (Azure Database for PostgreSQL Flexible Server)** | Azure portal for the Flexible Server; `/opt/nexachat/.env` on the primary VM and Render environment variables `DATABASE_PASSWORD` / `DATABASE_URL` | Application loses DB connection until both APIs use the new password (temporary 500/503). | 1. In the Azure portal open the PostgreSQL Flexible Server -> **Settings -> Authentication/Passwords** (or run `ALTER ROLE <role> WITH PASSWORD ...` via a privileged maintenance session).<br/>2. Follow Azure's password-reset guidance; keep a direct PostgreSQL connection string with `sslmode=require`.<br/>3. Update `DATABASE_PASSWORD` (and `DATABASE_URL` if the host/user changed) in `/opt/nexachat/.env` on the VM and in Render **Environment**.<br/>4. Recreate `nexachat-app` on the VM (`docker compose up -d --pull never --no-build --no-deps nexachat-app`) and save/redeploy the Render service.<br/>5. Confirm `/actuator/health` and `/actuator/health/readiness` report `UP` on both APIs. |
| **Azure Storage Account Key** | Render environment variable `NEXACHAT_STORAGE_AZURE_ACCOUNT_KEY` (shared with the primary Azure API) | New uploads and downloads fail until both APIs use the same rotated key; existing database rows are unaffected. | 1. In the Azure portal open the shared storage account -> **Access keys**.<br/>2. Regenerate one key, then update `NEXACHAT_STORAGE_AZURE_ACCOUNT_KEY` on Render and on the primary Azure API in a coordinated window (`docs/operations/deploy-render.md` §2) and redeploy the Render service.<br/>3. Verify an avatar upload via `tools/ops/prod-smoke.sh --write`.<br/>4. Regenerate the retired key and swap the other key the same way. |
| **Legacy Supabase Access Token & S3 Keys** | Supabase dashboard; legacy Supabase S3 bucket only (retains historical files; new uploads use Azure Blob Storage) | Rotating or revoking them affects tooling or services that still read/export the legacy bucket, not new uploads. | 1. Open Supabase Dashboard -> Project Settings -> **Storage** -> **S3 Access Keys**.<br/>2. Click **New access key** (Access Key ID and Secret Access Key) and update every consumer of the legacy bucket.<br/>3. Open Supabase Dashboard -> Account -> **Access Tokens** -> generate a new personal token for operator CLI/API use and update the secret store.<br/>4. Verify historical-file reads/exports still work.<br/>5. Revoke previous S3 credentials and access token in Supabase Dashboard. |
| **Firebase Service Account Key** | Google Cloud Console / Firebase Console; Render environment variable `FCM_SERVICE_ACCOUNT_JSON` | Push notifications and RTDB bridge pause until service restarts with new key. | 1. Open Firebase Console -> Project Settings -> **Service accounts**.<br/>2. Click **Generate new private key** and download the JSON file.<br/>3. Open Render Dashboard -> Environment -> update `FCM_SERVICE_ACCOUNT_JSON` with the raw JSON string.<br/>4. Save changes and redeploy Render service.<br/>5. Verify logs for successful FCM gateway and RTDB bridge initialization.<br/>6. Open Google Cloud Console -> **IAM & Admin** -> **Service Accounts** -> select service account -> **Keys** tab -> delete the superseded key. |
| **Vercel Deployment Token** | Local operator environment (`.env`), CI repository secret (`VERCEL_TOKEN`) | Site deployment CLI commands fail; currently live site remains online. | 1. Open [Vercel Account Tokens](https://vercel.com/account/tokens).<br/>2. Click **Create** to generate a new token (e.g. `nexachat-deploy-<date>`).<br/>3. Update `VERCEL_TOKEN` in CI repository secrets and operator environment (`docs/operations/domain-and-app-links.md:154-170`).<br/>4. Validate authentication: `vercel whoami --token=$NEW_TOKEN`.<br/>5. Delete the revoked token in the Vercel Tokens dashboard. |
| **Google OAuth Client Secret** | Google Cloud Console -> APIs & Services -> Credentials; server environment config | Google sign-in token verification fails if client IDs or credentials drift. | 1. Open Google Cloud Console -> **APIs & Services** -> **Credentials**.<br/>2. Under OAuth 2.0 Client IDs, open the Web Client credential.<br/>3. Click **Reset Secret** to generate a new secret.<br/>4. Update `NEXACHAT_GOOGLE_WEB_CLIENT_ID` / secrets in Render Environment if altered.<br/>5. If Android client IDs changed, update `NEXACHAT_GOOGLE_ANDROID_CLIENT_IDS` and rebuild Android app with `-PgoogleWebClientId=...`.<br/>6. Verify Google token verification via `POST /api/v1/auth/google`.<br/>7. Delete expired OAuth credentials in Google Cloud Console. |
| **Resend API Key** | Resend Dashboard; Render environment variable `RESEND_API_KEY` | Account recovery and deletion OTP emails fail (`503 MAIL_UNAVAILABLE`). | 1. Open Resend Dashboard -> **API Keys** -> click **Create API Key** with sending permissions on verified domain.<br/>2. Open Render Dashboard -> Environment -> update `RESEND_API_KEY`.<br/>3. Save changes and redeploy.<br/>4. Test delivery by triggering a password-reset OTP via `tools/ops/prod-smoke.sh`.<br/>5. Delete the old API key in Resend Dashboard (`docs/operations/operations.md:98-100`). |
| **SMTP App Password** | Google Account / Email provider Security settings; Render environment variable `MAIL_SMTP_PASSWORD` | SMTP mail dispatch fails if provider is `smtp`; fallback to Resend if configured. | 1. Open Google Account -> **Security** -> **2-Step Verification** -> **App passwords**.<br/>2. Generate a new 16-character app password named `NexaChat Production`.<br/>3. Open Render Dashboard -> Environment -> update `MAIL_SMTP_PASSWORD`.<br/>4. Save changes and redeploy Render service.<br/>5. Test email dispatch via OTP request.<br/>6. In Google Account security settings, revoke the superseded app password. |
| **JWT Signing Keys (`JWT_SECRET`)** | Render environment variable `JWT_SECRET`; optional `NEXACHAT_REFRESH_REPLAY_KEY` | Existing access tokens become invalid; active mobile clients refresh automatically via DB-stored refresh tokens. | 1. Generate a new cryptographically random string (at least 32 UTF-8 bytes, >=8 distinct characters, e.g. `openssl rand -base64 32`).<br/>2. Open Render Dashboard -> Environment -> update `JWT_SECRET`.<br/>3. If rotating `NEXACHAT_REFRESH_REPLAY_KEY`, generate 32 random bytes Base64 and update.<br/>4. Save changes and redeploy (`docs/operations/operations.md:1066-1076`).<br/>5. Mobile clients will encounter expired access tokens on next call, invoke `POST /api/v1/auth/refresh`, and obtain newly signed JWTs transparently without forcing user logout. |
| **APK Signing Keystore (`nexachat-upload.jks`)** | Secure offline operator vault; GitHub Actions secret `ANDROID_KEYSTORE_BASE64` | **THE KEYSTORE IS NEVER ROTATED.** Android requires monotonic signatures; rotating the key breaks app updates for all existing installs. | **BACKUP ONLY (NO ROTATION)**:<br/>1. The keystore `nexachat-upload.jks` and passwords (`RELEASE_STORE_PASSWORD`, `RELEASE_KEY_PASSWORD`) must be stored in at least two separate secure, encrypted offline media (e.g. encrypted physical drives, password vault).<br/>2. If upload key is lost and Google Play App Signing is active: request an upload key reset via Google Play Console.<br/>3. If self-distributed via GitHub Releases: key loss is catastrophic and requires users to uninstall and reinstall the APK (`docs/release/android-release.md:10-12`). |

---

## 8. Limits, Monitoring, and Upgrade Paths

### 0. Primary Azure VM

- **Topology**: always-on `nexachat-vm` in `NEXACHAT-PROD-RG` behind Caddy; app
  image deployed by immutable `sha-<7>` tag ([deploy-azure.md](deploy-azure.md)).
- **Sizing is not recorded in the repository**: confirm VM size, JVM heap
  options, `NEXACHAT_UPLOADS_MAX_CONCURRENT`, Hikari pool and log profiles from
  the VM env/config. Uploads buffer up to 25 MB per in-flight request and the
  default concurrency outside the `render` profile is 16, so size the heap or
  lower concurrency before heavy attachment use.
- **Monitoring gaps**: no Prometheus/Grafana/log-shipping configuration is
  versioned for the VM; the GitHub Actions readiness canary opens a GitHub
  issue (not a page) on failure. See
  [free-tier-observability.md](free-tier-observability.md) for the scraping
  path requirement and manual checks.

### 1. Render Free Web Service (backup/failover)

- **Role**: backup/failover API only; the primary is the Azure VM. Render is
  not kept warm, so the first request after 15 idle minutes pays a cold start.

- **Limits**:
  - Memory: 512 MB RAM.
  - CPU: 0.1 vCPU.
  - Sleep Policy: Spins down after 15 minutes of inactivity.
  - Monthly Free Hours: 750 free instance hours per month per account.
  - Egress Bandwidth: 100 GB/month.
- **What to Watch**:
  - JVM Out-Of-Memory (OOM): a JVM OOM exits with code 3 and logs `Terminating due to java.lang.OutOfMemoryError: <pool>`; a cgroup kill is exit code 137. Production reserves 50% (~256 MB) for heap and caps metaspace at 192 MB inside the 512 MB box. On 2026-12-15 the old 128 MB metaspace cap caused repeated `Metaspace` OOM restarts (~2 min each) at 03:35, 05:44, 07:32 and 07:58 UTC. Watch Render's memory metric; if OOM repeats or RSS approaches 512 MB, lower heap-dependent concurrency or move to a larger plan.
  - Free instance hours exhaustion: If multiple services share the account, services suspend upon reaching 750 hours.
  - Cold-start user complaints: 50–75s delay on first connection.
- **Operator Actions & Mitigation**:
  - Keep JVM memory lean; prevent unbounded heap caching.
  - Keep `management.endpoints.web.exposure.include=health` to avoid heavy actuator memory overhead.
- **Upgrade Path**:
  - Render **Starter** plan ($7/month): Dedicated 512 MB RAM, no sleeping (zero cold start), persistent uptime.

### 2. Azure Database for PostgreSQL Flexible Server 18.7

Production runs on a shared Azure Database for PostgreSQL Flexible Server
(PostgreSQL 18.7) used by both the always-on Azure primary and the Render
backup. The host name, region, compute/storage tier and backup retention are
Azure portal settings and are not recorded in the repository; confirm them in
the Azure portal before capacity planning. The historical Neon Serverless setup
is optional/standalone only (see
[deploy-render.md](deploy-render.md#optional-legacy-standalone-neon-setup)).

- **Limits** (read the current tier from the Azure portal):
  - Engine: PostgreSQL 18.7.
  - Compute/memory and storage are fixed by the selected Azure Flexible Server
    tier/SKU and can be scaled in the Azure portal.
  - Connections: bounded by the server's `max_connections` and the tier; the
    application pools stay at `maximum-pool-size: 5` on Render via
    `application-render.yml` and `10` in default prod via
    `application-prod.yml`.
- **What to Watch**:
  - Server CPU, memory, storage and connection metrics in Azure Monitor;
    unexpected connection growth from the primary and the Render backup.
  - Slow query logs (`>500 ms`) and `pg_stat_statements` if enabled (enable it
    through the Flexible Server `shared_preload_libraries` parameter;
    PostgreSQL has no SQL Server-style Query Store).
  - Automated backup / point-in-time restore retention configured on the
    Flexible Server; record the retention window and verify restore drills
    ([backup-recovery.md](backup-recovery.md)).
  - HikariCP pool exhaustion: keep `leak-detection-threshold: 60000` and the
    configured pool sizes intact.
- **Operator Actions & Mitigation**:
  - Always use a direct PostgreSQL connection with TLS (`sslmode=require`) for
    Flyway and the application; a transaction-mode pooler conflicts with the
    session advisory locks used by Flyway and ScheduledAdvisoryLock (see
    [deploy-render.md](deploy-render.md) §1).
  - Enable bounded data retention cleanup to purge expired tokens, tombstones,
    and inactive records (`server/src/main/resources/application.yml`). Note:
    retention cleanup is **not** a single flag. It requires:
    1. Global enablement: `NEXACHAT_RETENTION_ENABLED=true` (`RetentionJobRunner.java:66`).
    2. Disabling dry-run mode: `NEXACHAT_RETENTION_DRY_RUN=false` (`RetentionJobRunner.java:84,233-246`; dry-run defaults to `true`, which only logs/counts candidate rows without deleting them).
    3. Per-job enablement: `NEXACHAT_RETENTION_<JOB>_ENABLED=true` for each target entity (`REFRESH_TOKENS`, `DEVICE_TOKENS`, `MESSAGE_TOMBSTONES`, `REMINDERS`, `POLLS`, `CALL_RECORDS`, `ATTACHMENTS`, etc., all default to `false`).
- **Upgrade Path**:
  - Scale compute/storage or increase backup retention in the Azure portal;
    plan capacity from Azure Monitor metrics rather than hard-coded quotas.

### 3. Object Storage (Azure Blob primary + legacy Supabase Storage)

- **Current topology**: new production uploads are stored in the shared private
  **Azure Blob Storage** container (`NEXACHAT_STORAGE_PROVIDER=azure`); the
  former Supabase Storage S3 bucket retains historical files only. Track Azure
  capacity and egress against the shared storage account's plan in the Azure
  portal; the application does not enforce Azure quotas.
- **Legacy Supabase Free tier** (historical bucket only): 1 GB total stored
  objects, 5 GB egress per month, 50 MB max object. The application still
  enforces its 25 MB upload ceiling via
  `server.servlet.multipart.max-file-size=25MB` and
  `StorageService.MAX_FILE_SIZE_BYTES=25MB`.
- **What to Watch**:
  - Active Azure container size/egress and legacy Supabase reads/exports
    approaching the Free tier's 1 GB storage or 5 GB monthly egress.
  - Attachment file leaks: soft-deleted messages retain stored bytes unless
    cleaned up.
  - **Legacy project auto-pause**: Supabase pauses free-tier projects after
    roughly a week of inactivity. While paused, Supabase console/API reads or
    exports from the legacy bucket fail; new uploads are unaffected because
    they go to Azure Blob Storage.
    - Detect: Supabase dashboard shows the project as **Paused**; reads or
      exports from the legacy bucket fail.
    - Recover: Supabase Dashboard → project → **Restore project** (no code
      change or redeploy needed), then retry the legacy read/export.
    - Prevent: any periodic authenticated request to the legacy project counts
      as activity and keeps it from pausing.
- **Operator Actions & Mitigation**:
  - Enable avatar sweep (`NEXACHAT_AVATAR_SWEEP_ENABLED=true`,
    `NEXACHAT_AVATAR_SWEEP_DRY_RUN=false`) to delete unreferenced avatar files
    older than 24 hours through the configured active provider (Azure Blob in
    production; `server/src/main/resources/application.yml`).
  - Enable attachment retention cleanup by setting
    `NEXACHAT_RETENTION_ENABLED=true`, `NEXACHAT_RETENTION_DRY_RUN=false`, and
    `NEXACHAT_RETENTION_ATTACHMENTS_ENABLED=true`. Both global and per-job
    flags must be active and dry-run disabled to remove unreferenced and
    soft-deleted attachment binaries from the active provider
    (`RetentionJobRunner.java`).
  - Legacy Supabase objects are not touched by these jobs; plan a separate
    lifecycle/retention policy or export for historical files.
- **Upgrade Path**:
  - Azure Blob Storage: size the shared storage account plan for current
    uploads and egress.
  - Legacy Supabase **Pro** plan ($25/month): 100 GB storage included, 250 GB
    monthly egress bandwidth, $0.021/GB extra storage, if the historical bucket
    stays on Supabase beyond the Free tier.

### 4. Firebase Free Plan (Spark)

- **Limits**:
  - RTDB Connections: 100 simultaneous concurrent connections.
  - RTDB Storage: 1 GB stored data.
  - RTDB Download Bandwidth: 10 GB per month.
  - FCM: Free unlimited push notifications.
- **What to Watch**:
  - Concurrent RTDB connections exceeding 100 (triggers connection throttling).
- **Operator Actions & Mitigation**:
  - Maintain STOMP over WebSocket as the default transport; treat Firebase RTDB as optional ephemeral acceleration.
  - If RTDB connections cap out, engage `/control/adminDisabled` to gracefully route all clients back to STOMP.
- **Upgrade Path**:
  - Firebase **Blaze** plan (pay-as-you-go).

### 5. Vercel Free Plan (Hobby)

- **Limits**:
  - Bandwidth: 100 GB per month.
  - Build execution: 6,000 build minutes per month.
- **What to Watch**:
  - Bandwidth consumption on `nexachat.io.vn`.
- **Operator Actions & Mitigation**:
  - Static site assets are cached globally at Vercel Edge; asset links JSON is ~1 KB.
- **Upgrade Path**:
  - Vercel **Pro** plan ($20/user/month).

### 6. Web Push (VAPID), Alert Webhook & VM Health Audit (`v1.2.127`)

- **Browser Web Push (`V108`, optional)**:
  - Enabled automatically once `NEXACHAT_WEBPUSH_VAPID_PUBLIC_KEY` and `NEXACHAT_WEBPUSH_VAPID_PRIVATE_KEY` (base64url P-256 public key + raw 32-byte scalar or PKCS#8 private key) are configured on the server. When unset, `GET /api/social/v1/config` omits `webPushPublicKey` and push dispatch safely no-ops.
  - Optional operator contact: `NEXACHAT_WEBPUSH_SUBJECT` (default `mailto:security@nexachat.io.vn`).
  - Generate keys locally with any P-256 VAPID generator (e.g. `npx web-push generate-vapid-keys --json`) and place values directly into `/opt/nexachat/.env` on Azure and the Render environment — never commit them.
- **External Readiness Alert Webhook (optional)**:
  - `.github/workflows/keep-warm.yml` continues opening/closing deduplicated `ops-alert` GitHub Issues. Set repository secret `OPS_ALERT_WEBHOOK_URL` (Discord, Slack, or Telegram webhook bridge) to also emit JSON failure/recovery notifications without exposing the URL in logs.
- **Azure VM Capacity & Health Audit**:
  - Run `tools/ops/vm-health-audit.sh` over SSH to verify container health/restarts, disk %, RAM/swap pressure (warns when available RAM < 256 MiB or swap used >= 256 MiB — consider upgrading the VM to >= 2 GiB RAM), Flyway version, 24h slow-query summary, and Caddy error count. Never reads `.env`.
  - Offline validation: `bash tools/ops/vm-health-audit.sh --self-test`.
