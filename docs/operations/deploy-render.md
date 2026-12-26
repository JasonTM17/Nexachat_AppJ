# Deploy the NexaChat API on Render with Azure Blob Storage

The Render API shares its PostgreSQL database and private Azure Blob container
with the primary Azure API. The site stays on Vercel at `nexachat.io.vn`.
This document covers the Render backup/failover service; the primary Azure VM
rollout and rollback are in [deploy-azure.md](deploy-azure.md).

| Piece | Where | Notes |
|---|---|---|
| API (backup) | Render web service `nexachat-api` (`srv-dbq87hon74is73cdqhkg`) | API-created, manual deploy, ephemeral disk; live backup URL `https://nexachat-api-rl1v.onrender.com` (the older `nexachat-api.onrender.com` hostname is not the NexaChat API) |
| API (primary) | Azure VM `nexachat-vm` behind Caddy | `https://api.nexachat.io.vn`; see [deploy-azure.md](deploy-azure.md) |
| Database | Shared Azure Database for PostgreSQL Flexible Server 18.7 | Use the primary API's database (direct PostgreSQL connection with TLS) |
| Uploads | Azure Blob Storage | Use the same account and private container on both servers |
| Site | Vercel | unchanged |

References: [Render Blueprint spec](https://render.com/docs/blueprint-spec),
[Render Free limits](https://render.com/docs/free), [Render port binding](https://render.com/docs/web-services#port-binding),
[Render health checks](https://render.com/docs/health-checks), [Render custom domains](https://render.com/docs/custom-domains),
[Neon connection pooling](https://neon.com/docs/connect/connection-pooling) (optional legacy Neon setup only).

## 1. Connect to the shared database

For production, use the existing **Azure Database for PostgreSQL Flexible
Server 18.7** credentials and a direct PostgreSQL connection with TLS
(`sslmode=require`) for the JDBC URL
(`jdbc:postgresql://<server>.postgres.database.azure.com:5432/nexachat?sslmode=require`),
then set `DATABASE_URL`, `DATABASE_USER` and `DATABASE_PASSWORD`. Creating a
second database would separate media records and access controls. The server
host, database role/password and firewall rules live in the Azure portal and
the existing primary API environment; never commit them.

Use a direct endpoint, not a transaction-mode pooler: Flyway and the scheduled
jobs use **session-level** advisory locks (`server/src/main/java/com/nexachat/ops/support/ScheduledAdvisoryLock.java:30`),
which a PgBouncer transaction pooler does not support. The Render profile caps
Hikari at 5 connections (`server/src/main/resources/application-render.yml`),
which is ample for one small instance and stays well inside PostgreSQL
`max_connections`.

### Optional legacy standalone Neon setup

The Neon setup and historical performance measurements below describe the
original standalone deployment and are **not** the current production database.
Keep them only for standalone/legacy environments that still use Neon.

1. Create a Neon project in **AWS ap-southeast-1 (Singapore)** — the same region
   as the Render service — with PostgreSQL 18, database `nexachat`, role
   `nexachat`.
2. In **Connect**, turn **Connection pooling off** and copy the **direct**
   connection string. Append `?sslmode=require`.
3. Convert it to JDBC for Render:
   `jdbc:postgresql://<host>/nexachat?sslmode=require`, then set
   `DATABASE_URL`, `DATABASE_USER` and `DATABASE_PASSWORD`.

Use the direct string, not the `-pooler` one (PgBouncer transaction mode does
not support the session advisory locks above). Neon Free includes **100
CU-hours per project per month** — 400 hours at 0.25 CU — so a standalone Neon
Free deployment must let compute suspend after 5 minutes; an always-on database
would exhaust the monthly allowance in about 16 days.

Flyway runs on every boot (`application.yml:33`, validation at
`application-prod.yml:46-47`), so the first start applies all migrations; there
is no separate migration command.

## 2. Configure shared Azure Blob Storage

1. Obtain the storage account name, account key and existing private container
   from the primary API's secure configuration. A new empty container will
   cause 404 responses for existing attachments.
2. Set the three `sync: false` values in §5 on Render before deployment. Keep
   `NEXACHAT_STORAGE_PROVIDER=azure`. Leave `NEXACHAT_STORAGE_AZURE_ENDPOINT`
   unset for the standard HTTPS endpoint derived from the account name.
3. Check that both APIs point to the same account and container without
   printing credentials. Coordinate account key rotation across both APIs.

The former Supabase S3 bucket retains historical files. Azure receives new
uploads. Keep the legacy data intact and keep both APIs on Azure during
application rollbacks. For paired backup capture of both stores against one
database snapshot, use `tools/backup/backup.py` with
`NEXACHAT_STORAGE_PROVIDER=azure` and `BACKUP_LEGACY_S3_FALLBACK=1` plus the
legacy S3 credentials (see
[backup-recovery.md](backup-recovery.md)).

## 3. Render service topology and deployment

The production service `nexachat-api` was created through the **Render API** with
auto-deploy disabled (`autoDeploy: "no"`). It is **not** managed by the
`render.yaml` Blueprint.

Because auto-deploy is disabled and the service is not Blueprint-managed:
- Pushing to `main` does **not** deploy. `render.yaml` sets `autoDeployTrigger: 'off'`,
  so even re-creating the service from the Blueprint requires a manual deploy.
- Environment variables in `render.yaml` are **not** applied automatically.
  `render.yaml` serves as the reference specification for variables and JVM settings.
- Manual service settings must also mirror `render.yaml`: auto-deploy off
  (`autoDeployTrigger: 'off'`), health check path
  `/actuator/health/readiness`, Dockerfile/context `./server/Dockerfile` and
  `./server`, and port `8080`. Confirm them in the Render Dashboard after any
  service recreation; editing `render.yaml` does not change the live service.
- Every release requires an environment variable diff against `render.yaml` and a
  manual deploy of the exact commit SHA.

### Initial service creation

Production was provisioned via the Render API (`POST https://api.render.com/v1/services`)
with runtime `docker`, `dockerfilePath: ./server/Dockerfile`, `dockerContext: ./server`,
and auto-deploy off. If a service is instead created from the Blueprint:
1. Render Dashboard → **New** → **Blueprint** → select repository and apply `render.yaml`.
2. Fill the values prompted by `sync: false` (the secrets listed in §5).

### Environment variable diff

Before deploying, diff the service environment variables against `render.yaml`:

1. Fetch current environment variables from Render:
   ```sh
   curl -fsS -H "Authorization: Bearer <RENDER_API_KEY>" \
     https://api.render.com/v1/services/<service-id>/env-vars
   ```
   (or inspect Render Dashboard → `nexachat-api` → **Environment**).
2. Compare values against the `envVars` block in `render.yaml`.
3. Set or update any added or modified variable with one call per changed key
   (or update that key in the Render Dashboard):
   ```sh
   curl -fsS -X PUT -H "Authorization: Bearer <RENDER_API_KEY>" -H "Content-Type: application/json" \
     -d '{"value": "<VALUE>"}' https://api.render.com/v1/services/<service-id>/env-vars/<KEY>
   ```
   The bulk `PUT .../env-vars` replaces every variable, so never use it for a single change.
   For example, v1.1.1 required setting `JAVA_OPTS` (with
   `-XX:SharedArchiveFile=/app/application.jsa`) and
   `NEXACHAT_MULTIPART_TEMP_DIR=/app/data/multipart`, each with its own call.

### Manual deploy of an exact SHA

Deployments target an exact commit SHA that has passed all CI checks:

```sh
curl -fsS -X POST \
  -H "Authorization: Bearer <RENDER_API_KEY>" \
  -H "Content-Type: application/json" \
  -d '{"commitId": "<commit-sha>"}' \
  https://api.render.com/v1/services/<service-id>/deploys
```

Or in the Render Dashboard: select `nexachat-api` → **Manual Deploy** →
**Deploy a specific commit** → enter `<commit-sha>`.

Wait for the deployment status to become `live`.

### Post-deploy verification

Verify the backup endpoints through its direct `onrender.com` URL (the custom
domain `api.nexachat.io.vn` points at the primary Azure VM unless a failover
DNS switch is in progress):

```sh
curl -fsS https://nexachat-api-rl1v.onrender.com/actuator/health/liveness
curl -fsS https://nexachat-api-rl1v.onrender.com/actuator/health
curl -fsS https://nexachat-api-rl1v.onrender.com/actuator/health/readiness
```

`readiness` covers `db`, `flyway`, `diskSpace` and `refreshReplay`
(`application.yml:75-76`). If `refreshReplay` is DOWN, the generated key was
removed; strict refresh rotation still works, but replay recovery is off.

Run the smoke test (use `https://api.nexachat.io.vn` instead only when DNS is
temporarily switched to the backup during failover):
```sh
bash tools/ops/prod-smoke.sh https://nexachat-api-rl1v.onrender.com
bash tools/ops/prod-smoke.sh https://nexachat-api-rl1v.onrender.com --write
```

Use test accounts to open an existing private photo and video through both
API hosts. Upload a new private photo and video on each host and fetch them
from the other one. Verify identical bytes, HTTP 206 for a video range, and
HTTP 404 for an unrelated account. Remove the test posts afterwards.

For the primary Azure VM deploy, verification and rollback, see
[deploy-azure.md](deploy-azure.md).

### Rollback

To roll back the Render backup:
1. Redeploy a known-good SHA that supports Azure Blob Storage and the current schema.
2. Keep shared Azure storage configured. Restore other changed settings one
   call per key as in the env-var diff above. The bulk `PUT .../env-vars`
   replaces every variable, so never use it for a single change.
3. Database migrations are forward-only (`validate-on-migrate: true`). If a
   migration has already run against PostgreSQL, keep the application
   backward-compatible or deploy a forward fix commit.
4. For primary Azure VM rollback, use the retag/recreate steps in
   [deploy-azure.md](deploy-azure.md).

## 4. Add the custom domain (failover only)

The production `api.nexachat.io.vn` record currently points at the primary
Azure VM's Caddy (`deploy-azure.md`). Only change DNS to Render during a
deliberate failover:

1. Render service → **Settings** → **Custom Domains** → add
   `api.nexachat.io.vn`.
2. At the DNS provider add `CNAME api → <service>.onrender.com` (the exact
   target is shown in the dashboard; the live backup URL is
   `nexachat-api-rl1v.onrender.com`). Remove any `AAAA` record for `api`.
3. Click **Verify**. Render issues the TLS certificate automatically.
4. Leave the apex `nexachat.io.vn` A record on Vercel untouched.
5. After failover, verify health and `prod-smoke.sh` against the custom domain,
   and restore the primary DNS record before failing back.

## 5. Environment variables

`JWT_SECRET` and the database coordinates have no default and fail startup when
missing (`ProductionDataSourceConfiguration.java:16-22`,
`ProductionJwtSecretGuard.java:24-40`); `STORAGE_ROOT` is required only when the
storage provider is `local` (S1). The reference `render.yaml` declares (applied
manually to the service):

| Variable | Source of truth | Notes |
|---|---|---|
| `PORT` | `application.yml:2` | `8080`; Render's default is `10000` |
| `SPRING_PROFILES_ACTIVE` | `logback-spring.xml:10` | `prod,render,json-logs` |
| `JAVA_OPTS` | `render.yaml` (overrides `server/Dockerfile:113`) | 512 MB JVM fit; loads the AppCDS archive built into the image |
| `DATABASE_URL` | `application-prod.yml:81` | direct shared PostgreSQL JDBC URL, `sslmode=require` |
| `DATABASE_USER` | `application-prod.yml:82` | |
| `DATABASE_PASSWORD` | `application-prod.yml:83` | secret |
| `JWT_SECRET` | `application-prod.yml:119` | generated; ≥ 32 bytes (`JwtService.java:37-49`) |
| `NEXACHAT_REFRESH_REPLAY_KEY` | `application.yml:136` | generated; base64 of exactly 32 bytes |
| `NEXACHAT_CORS_ALLOWED_ORIGINS` | `application.yml:165` | `https://nexachat.io.vn` for web account deletion |
| `NEXACHAT_TRUSTED_PROXY_CIDRS` | `application.yml:175` | `10.0.0.0/8,::1/128` for the Render peers described in §8 |
| `NEXACHAT_CLIENT_IP_HEADER` | `application.yml:179` | `CF-Connecting-IP` as overwritten by Cloudflare, see §8 |
| `STORAGE_ROOT` | `application-prod.yml:124` | `/app/data/uploads`; also the `diskSpace` health path |
| `NEXACHAT_STORAGE_PROVIDER` | `render.yaml` | `azure` |
| `NEXACHAT_STORAGE_AZURE_ACCOUNT_NAME` | `application.yml` | Same account as the primary API |
| `NEXACHAT_STORAGE_AZURE_ACCOUNT_KEY` | `application.yml` | Secret supplied in Render |
| `NEXACHAT_STORAGE_AZURE_CONTAINER` | `application.yml` | Same private container as the primary API |
| `NEXACHAT_MAIL_PROVIDER` | `application.yml:124` | `resend`; SMTP ports are blocked on Render Free |
| `RESEND_API_KEY` | `application.yml:133` | secret |
| `RESEND_FROM` | `application.yml:125` | sender on a domain verified in Resend |
| `FCM_ENABLED` | `application.yml:560` | `false` until credentials exist |
| `FCM_PROJECT_ID` | `application.yml:561` | |
| `FCM_SERVICE_ACCOUNT_JSON` | `application.yml:563` | full JSON inline, no file needed (`GoogleServiceAccountCredentialsFactory.java:58-101`) |
| `FIREBASE_REALTIME_ENABLED` | `application.yml:572` | `false` |
| `FIREBASE_DATABASE_URL` | `application.yml:575` | only when the bridge is enabled |
| `NEXACHAT_GOOGLE_SIGNIN_ENABLED` | `application.yml:150` | `false`; all `/api/v1/auth/google/*` answer 404 while off |
| `NEXACHAT_GOOGLE_SIGNUP_ENABLED` | `nexachat.google.signin.signup-enabled` | `false`; Google **account creation** from an unknown Google `sub`; needs sign-in enabled |
| `NEXACHAT_GOOGLE_WEB_CLIENT_ID` | `application.yml:151` | secret when sign-in is enabled; expected ID token `aud` |
| `NEXACHAT_GOOGLE_ANDROID_CLIENT_IDS` | `application.yml:153` | secret when sign-in is enabled; comma-separated Android OAuth IDs trusted as `azp` |
| `NEXACHAT_GOOGLE_JWKS_URI` | `application.yml:154` | public Google JWKS URL; override only in tests |
| `NEXACHAT_GOOGLE_NONCE_TTL_SECONDS` | `application.yml:155` | `300` |

Line numbers reflect the current server codebase on main.

OAuth client IDs are **not** stored in git. After the Blueprint creates the
service, set production values by hand: Render Dashboard → **Environment**, or
the Render REST API with **one `PUT` per key** (same pattern as other secrets in
[docs/operations/production-runbook.md](production-runbook.md)). Keys declared with
`sync: false` in [render.yaml](../../render.yaml) (`NEXACHAT_GOOGLE_WEB_CLIENT_ID`,
`NEXACHAT_GOOGLE_ANDROID_CLIENT_IDS`) must be filled before enabling sign-in.
Combine debug and release Android OAuth client IDs into a single
`NEXACHAT_GOOGLE_ANDROID_CLIENT_IDS` value (comma-separated); the server does
not read separate debug/release env var names. Step-by-step console setup:
[docs/operations/google-signin-setup.md](google-signin-setup.md).

To turn push on, set `FCM_PROJECT_ID` and `FCM_SERVICE_ACCOUNT_JSON`, then
change `FCM_ENABLED` to `true` and redeploy. Enabling FCM with empty
credentials fails startup (`FcmTokenProvider.java:54-63`).

Render Free cannot reach SMTP ports 25/465/587, so Gmail SMTP cannot be used
here. Resend uses HTTPS and is the configured provider.

## 6. Point the site and the app at the API

- **Site:** `site/delete-account.html:19` already sets
  `nexachat-api-base` to `https://api.nexachat.io.vn`, and the CSP in
  `site/vercel.json:116` allows exactly that origin in `connect-src`.
  `python site/check.py` keeps the two in sync. If the API origin changes,
  change both files and the CORS value together. Deploy the API first: with the
  meta set, the page enables the form and shows an error if the API is not
  reachable yet.
- **Android:** build with `-PapiBaseUrl=https://api.nexachat.io.vn`
  (`android/app/build.gradle:76-77,182-183`). Release builds require an HTTPS
  URL.

## 7. Cold starts and free-tier limits

- Render spins a Free service down after **15 minutes without traffic** unless
  an uptime monitor keeps it awake. Spring Boot adds its own boot time on top of
  container provisioning: in local runs capped at 512 MB / 0.1 CPU, readiness
  took **168 s without** the AppCDS archive and **130 s with** it on the same
  host (Spring reported started in 157 s and 120 s); a busier host measured the
  same pair at **330 s** and **216 s**. The spread is host load, so compare runs
  made back to back. Readiness reported `db`, `flyway`, `diskSpace` and
  `refreshReplay` UP. The first live deploy (Singapore, Free) measured **123 s**
  from container start to a healthy check; Spring Boot itself reported started
  in 106.6 s, including the first Flyway run on PostgreSQL. The Android client waits up to 150 s for health before an
  auth request, so documented 120–185 s cold starts can exceed the client wait. Render allows 15 minutes for a new deploy to pass its health
  check. `tools/perf/jvm-footprint.sh` reproduces the local measurement (it
  builds the image, caps the container at 0.1 CPU / 512 MB, starts a throw-away
  Postgres, records time to liveness/readiness, RSS and the native-memory
  summary, then uploads eight 20 MB files).
- **Current production topology:** the primary API is the always-on Azure VM
  deployment ([deploy-azure.md](deploy-azure.md)); Render Free is kept only as
  a backup/failover target and is not kept warm. The former Supabase `pg_cron`
  job `nexachat-keep-warm` (which used `pg_net` to call the public liveness URL)
  is retired; its dashboard showed it inactive/stale on 2026-12-21, so expect
  Render cold starts after 15 idle minutes when the backup is used. The backup's
  live hostname is `https://nexachat-api-rl1v.onrender.com` (service
  `srv-dbq87hon74is73cdqhkg`), not `nexachat-api.onrender.com`.
- **Readiness canary:** the `prod-keep-warm` GitHub workflow
  (`.github/workflows/keep-warm.yml`, now named for historical reasons) pings
  the primary Azure API at
  `https://api.nexachat.io.vn/actuator/health/readiness`
  (`cron: "*/10 * * * *"`, `workflow_dispatch` for a manual ping from `main`
  only, `--max-time 20`, `200` required) and reports the transport/HTTP split
  (`curl_exit`, `http`, DNS/connect/TLS/TTFB timings). A failed probe opens one
  GitHub issue titled `prod liveness failing (keep-warm)` and reuses it while
  it stays open, so a long outage does not file a new issue every 10 minutes; a
  recovery closes it. Treat GitHub's schedule as best-effort: it can start a
  scheduled run late or skip it under load. **The canary probes readiness,
  which includes `db` and `flyway` and therefore queries the database every 10
  minutes** — it is not a liveness-only ping. It does not warm Render.
- Render's 750 free hours cover one always-on service (~720–744 h/month). For
  the backup service, the `render` profile closes idle database connections and
  spaces background jobs so an idle backup container holds minimal resources
  against the shared database. If a second monitor is added in the Render
  dashboard or elsewhere, keep it inside the same 15-minute window. The liveness endpoint
  (`server/src/main/resources/application.yml:73-74`) checks `ping` only; the
  database-checks live under readiness
  (`/actuator/health/readiness`, `application.yml:75-76`). Current production
  uses Azure Database for PostgreSQL Flexible Server 18.7 (no Neon compute
  suspension); see [production-runbook.md](production-runbook.md) §3/§8.
- **Render Free profile and database wake profile:** The `render` profile
  (`server/src/main/resources/application-render.yml`) configures the backup
  instance for 0.1 CPU / 512 MB:
  - Hikari `minimum-idle: 0` (`application-render.yml:29`) and `idle-timeout: 60000`
    (`application-render.yml:30`), so idle database connections are closed after 1
    minute rather than held open while the container is idle;
  - 30-minute background job intervals for RAG backfill (`nexachat.rag.index.backfill-interval-ms: 1800000`,
    `application-render.yml:51`) and refresh-replay token cleanup (`nexachat.auth.refresh-replay.cleanup-interval-ms: 1800000`,
    `application-render.yml:54`), keeping scheduled work infrequent on the small
    container.

  These values also suit legacy standalone Neon deployments where Free compute
  auto-suspends after 5 minutes (100 CU-hours/month; an always-on database would
  exhaust the allowance in about 16 days), but Neon is optional/legacy only and
  not the production database.
- **Reminder scheduler idle fallback:** `ReminderScheduler` arms an in-memory
  timer for the next due moment (`server/src/main/java/com/nexachat/reminder/scheduler/ReminderScheduler.java:166-205`)
  and re-arms after commit (`onScheduleChanged`, lines 144–149), with a 30-minute idle fallback
  configured on Render (`nexachat.reminders.max-idle-ms: 1800000` at `server/src/main/resources/application-render.yml:46-48`).
  Reminders wake the database only when one is due or on the 30-minute safety idle tick.
- The Android client times out at 10 s connect / 15 s read
  (`android/app/src/main/java/com/nexachat/core/network/di/NetworkModule.java:45-46`).
  If a request arrives during a cold start or redeploy, the client displays a
  localized waiting indicator and retries with bounded exponential backoff (the
  retry window is being re-tuned) rather than failing immediately.
- RSS was **348–358 MiB** after startup with the AppCDS archive (**397–400 MiB**
  without it), and the anonymous-memory peak during eight concurrent 20 MB
  uploads (`nexachat.uploads.max-concurrent: 2`, so most attempts get `429`) was
  **416–444 MiB** with the archive (**479 MiB** without it). 512 MB holds the
  app, but leaves little room for attachments buffered in memory
  (`AttachmentService.java:122` reads a 25 MB upload into a byte array). Compare
  pairs measured back to back: the host's load moves both numbers.
- The local filesystem is ephemeral. Keep uploads in Azure Blob Storage and
  use the local upload directory only for temporary files and health probes.
- 0.1 CPU is shared by HTTP, WebSocket, Flyway and scheduled jobs; keep
  retention jobs and the avatar sweep off until the plan is raised. With the
  supported keep-alive setup keeping Render awake 24/7, scheduled work runs
  without container sleep interruption; if Render is ever allowed to sleep,
  scheduled work only runs while the service is awake: a reminder that falls due
  during a sleep is delivered on the next wake-up, not at its exact time.
- One instance only. The scheduled jobs already use Postgres advisory locks, so
  scaling later does not double-run them.

### Slow-tail taxonomy

Three different waits get called "cold start" here. They have different causes,
different fixes, and only the first two are deliberate:

| Symptom | Cause | Deliberate? |
|---|---|---|
| First request after ≥ 15 idle minutes takes tens of seconds; the Render dashboard shows a container start | Render Free idle shutdown (`render.yaml:5-6`) | Yes — Render is backup-only and not kept warm; the primary Azure API stays warm |
| Container warm but the first request is still slow, and `/actuator/health/readiness` is slow while `/actuator/health/liveness` is instant | Hikari holds no idle connection (`minimum-idle: 0`, `application-render.yml:27-30`), so the first request opens a new connection to the shared PostgreSQL server; legacy standalone Neon deployments additionally pay a compute-resume wait after 5 idle minutes | Yes — the price of a lean Render Free pool (and legacy Neon suspend) |
| Container and database warm, requests still slower than a laptop | 0.1 CPU, Tomcat `threads.max: 20`, Hikari pool 5, SerialGC and C1-only JIT | No — a configuration ceiling, quantified by the measurements below |

The distinction matters when reading a report: a "cold instance" figure that
came from a warm backup deployment is the second row, not the first, and it is an
order of magnitude smaller than a real spin-up. Never average the two.

### What the render profile pins

`SPRING_PROFILES_ACTIVE: prod,render,json-logs` (`render.yaml:50-51`) is the
only thing that loads `application-render.yml`; Compose and test runs never see
it. Every knob below is deliberate and documented at its source:

| Knob | Value | Why | Source |
|---|---|---|---|
| Tomcat request threads | max 20, min-spare 2 | "0.1 CPU cannot use Tomcat's default 200 request threads; a small pool keeps the 512 MB box from spending memory on idle stacks" | `application-render.yml:11-16` |
| Tomcat accept queue / connections | `accept-count: 50`, `max-connections: 200` | queue instead of refusing while all 20 threads are busy | `application-render.yml:17-18` |
| Hikari pool size | max 5 | one 0.1 CPU instance needs far fewer connections than the shared Azure Database for PostgreSQL Flexible Server allows (legacy Neon 0.25 CU allowed 105) | `application-render.yml:22-27` |
| Hikari idle policy | `minimum-idle: 0`, `idle-timeout: 60000` | idle connections are released after 1 minute on the small Render box (also lets legacy standalone Neon Free compute suspend) | `application-render.yml:31-32` |
| Hikari timeouts | connect 20 s, validate 3 s, max lifetime 20 min, leak warn 60 s | bounds a slow database connection/wake instead of blocking a request thread forever | `application-render.yml:33-36` |
| Heap | `-XX:MaxRAMPercentage=50.0` of 512 MB | leaves room for metaspace, code cache, thread stacks and direct buffers inside the cgroup (`render.yaml:58-68`) | `render.yaml:60` |
| GC and JIT | `-XX:+UseSerialGC`, `-XX:TieredStopAtLevel=1` (C1 only) | "avoid competing GC/JIT threads on 0.1 CPU" (`render.yaml:53-57`) | `render.yaml:61,65` |
| Thread stacks | `-Xss512k` | 20 Tomcat threads plus the STOMP executor have to fit in the same 512 MB | `render.yaml:62` |
| Processors the JVM sees | `-XX:ActiveProcessorCount=1` | sizes every JVM default pool (ForkJoin, GC, schedulers) to one CPU, matching the real quota | `render.yaml:64` |
| Metaspace | `-XX:MaxMetaspaceSize=192m` | caps the non-heap half of the fit; the former 128m cap was hit with `OutOfMemoryError: Metaspace`; overflow still exits via `-XX:+ExitOnOutOfMemoryError` | `render.yaml:63,66` |
| Boot archive | `-XX:SharedArchiveFile=/app/application.jsa` (AppCDS, built into the image) | cuts boot time (§7 above); `-Xshare` stays on `auto`, so a missing archive only warns | `render.yaml:56-57,67` |
| Background jobs | 30-minute cadence (`reminders.max-idle-ms`, `rag.index.backfill-interval-ms`, `refresh-replay.cleanup-interval-ms`, `disappearing.purge-interval-ms` = 1800000) | keeps scheduled work infrequent on the small Render box (and legacy standalone Neon idle-friendly) | `application-render.yml:53-84` |
| Upload concurrency | `nexachat.uploads.max-concurrent: 2` | each in-flight upload buffers up to 25 MB on a ~256 MB max heap | `application-render.yml:97-98` |

**Metaspace OOM note (2026-12-15).** Render application logs recorded
`Terminating due to java.lang.OutOfMemoryError: Metaspace` and
`server_failed` events with `nonZeroExit: 3` at 03:35, 05:44, 07:32 and 07:58
UTC; each restart took roughly two minutes before readiness. Render's memory
metric showed the process at about 412–488 MB of the 512 MB limit when the JVM
exited, so the 128 MB metaspace cap (76,737 classes sit on the fat-jar
classpath) was the binding limit, not cgroup eviction. The heap/metaspace split
is now 50 % / 192 MB. Watch the Render memory metric; if resident memory still
approaches 512 MB, reduce feature concurrency or move to a compute plan with
more RAM.

The STOMP inbound executor defaults in code to core 4 / max 8 / queue 500
because frames block on Postgres round-trips
(`WebSocketConfig.java:62-64,113-115`); the `render` profile overrides both
channels to inbound 2 / 4 / 256 and outbound 2 / 4 / 256
(`application-render.yml:100-109`). Any concurrency figure for this box has to
account for 20 Tomcat threads, 2-4 STOMP inbound threads, 2-4 outbound threads,
the Hikari 5, and one `stomp-heartbeat-` scheduler thread.

### Measurement schema

There is no runtime dataset for this profile yet. The three scenarios below are
the standard, and each result table is filled only from a run that recorded its
command, its app SHA and its evidence directory. Rules for all three: one
variable per run, UTC timestamps, record `{scenario, run_at_utc, samples,
min/p50/p95/max ms, app_sha, region, keep-warm state, db-cold-start y/n (legacy standalone Neon-suspended y/n)}`,
and keep raw output outside the repository. Server-side percentiles can be
cross-checked with the PromQL in
[docs/operations/free-tier-observability.md](free-tier-observability.md).

**A — full spin-down cold start.** The service is asleep; measure container
provisioning plus Spring boot end to end.

1. Ensure no traffic reaches the Render backup service for the window (the
   `prod-keep-warm` workflow probes the Azure primary readiness endpoint and
   does not warm Render).
2. Leave the Render service with no traffic for at least 15 minutes.
3. Time the first successful liveness response, then the first authenticated
   request:

   ```sh
   BASE=https://<your-render-service>.onrender.com
   start=$(date +%s%3N)
   while :; do
     code=$(curl -s -o /dev/null -w '%{http_code}' --max-time 20 "$BASE/actuator/health/liveness")
     [ "$code" = "200" ] && break
     sleep 2
   done
   echo "liveness 200 after $(( $(date +%s%3N) - start )) ms"
   curl -s -o /dev/null -w 'login %{http_code} in %{time_total}s\n' \
     -H 'Content-Type: application/json' \
     -d '{"phone":"+84900000000","password":"<probe-password>"}' \
     "$BASE/api/v1/auth/login"
   ```

4. Correlate with the Render deploy log line `Started NexaChatApplication in …
   s`, which separates JVM/Spring time from container provisioning.

| Run (UTC) | liveness 200 (s) | first login (s) | Spring `Started` (s) | Notes / evidence dir |
|---|---|---|---|---|
| — | — | — | — | — |

*Not measured yet — fill in when runtime numbers exist.*

**B — Database-pool cold wake (legacy standalone Neon compute resume).** This
is the state users meet when the container is warm but the first request opens
a new database connection (`minimum-idle: 0`); on legacy standalone Neon Free
deployments the compute may also need to resume after 5 idle minutes. It is the
scenario the Android client notices as "slow first message after a quiet period".

1. Prime the Render instance with one request if measuring that backup service;
   it is not kept warm automatically. The Azure primary API is always warm.
2. Let idle connections close (1 minute idle timeout). Legacy standalone Neon
   Free deployments must also stop all database traffic for at least 5 minutes;
   do not poll `/actuator/health/readiness` during that window because its `db`
   indicator (`application.yml:75-76`) would wake Neon.
3. Time the first database-touching request, then a real send:

   ```sh
   curl -s -o /dev/null -w 'readiness %{http_code} in %{time_total}s\n' "$BASE/actuator/health/readiness"
   curl -s -o /dev/null -w 'login %{http_code} in %{time_total}s\n' \
     -H 'Content-Type: application/json' \
     -d '{"phone":"+84900000000","password":"<probe-password>"}' \
     "$BASE/api/v1/auth/login"
   ```

4. Repeat until the wake path is stable, and record whether the second request
   in the same burst is already fast — that separates connection/compute wake
   from "first query plan".

| Run (UTC) | first readiness (s) | first login (s) | second login (s) | Notes / evidence dir |
|---|---|---|---|---|
| — | — | — | — | — |

*Not measured yet — fill in when runtime numbers exist.*

**C — warm baseline.** The floor for any comparison: hot container, hot
database, no sleep in between.

1. Wake both (one login, then 30 s idle so pools settle).
2. Run 100 sequential logins and 100 sends on one connection; take p50/p95 per
   operation, not per run.
3. Only numbers from this scenario may be quoted as "normal latency".

| Run (UTC) | Operation | Samples | p50 (ms) | p95 (ms) | max (ms) | App SHA |
|---|---|---|---|---|---|---|
| — | login | — | — | — | — | — |
| — | send | — | — | — | — | — |

*Not measured yet — fill in when runtime numbers exist.*

### Numbers on record

Only two classes of number exist today: measurements already written into §7
above (label **measured**) and reports copied from GH#319 (label
**issue-reported**, not reproduced in CI).

| Number | Value | Source | Label |
|---|---|---|---|
| Container start → healthy check, first live Singapore deploy | 123 s (Spring `Started` 106.6 s) | §7 above | measured |
| Local cgroup-capped readiness | 168 s / 130 s with AppCDS; 330 s / 216 s on a busier host | §7 above | measured |
| RSS after boot | 348–358 MiB with AppCDS, 397–400 MiB without | §7 above | measured |
| First message register on a warm backup instance | 12–18 s | GH#319 report, 2026-11-23, 3-client realtime test | issue-reported |
| SEND on a warm backup instance | up to 22 s | same | issue-reported |
| Warm SEND | median ≈1.3 s, ≈1.2 s fan-out delivery | same | issue-reported |
| Scenario A / B / C | — | tables above | not measured yet |

The issue-reported "cold instance" rows are scenario B, not A: the container
was being kept warm and only the legacy Neon database compute had suspended
(historical standalone topology; current production uses Azure Database for
PostgreSQL Flexible Server). They must not be compared with the 123 s spin-up
figure, and any of them may change once a scenario B run is recorded.

On this box, p95 follows the number of database round-trips a request makes more
than it follows CPU: a request that finds a cold/closed pool pays the wake or
connection open, and the same request against a warm pool returns in
milliseconds. That is why `minimum-idle: 0` and the 30-minute job cadence are
documented as intentional rather than tuned away, and why thread-pool sizing —
including the virtual-thread evaluation in
[docs/operations/virtual-threads-evaluation.md](virtual-threads-evaluation.md)
— is a separate decision from the free-tier budget.

## 8. Client IP behind Render's proxy

Public traffic reaches a Render web service through Cloudflare and Render's load
balancer, which terminates TLS and forwards plain HTTP to the container, so the
socket peer is a proxy, not the user
([Render: Web Services](https://render.com/docs/web-services),
[Render: DDoS protection](https://render.com/articles/how-render-handles-ddos-attacks)).
Render publishes no proxy CIDR and no Render-specific client-address header.

- **`X-Forwarded-For` is append-only.** Cloudflare appends to a caller-supplied
  `X-Forwarded-For`, so its left-most entry is attacker-controlled
  ([Render: PocketBase on Render, "Making PocketBase see the real client IP"](https://render.com/articles/host-pocketbase-on-render#making-pocketbase-see-the-real-client-ip)).
- **`CF-Connecting-IP` is authoritative.** Cloudflare writes it on every request
  to a Render web service and overwrites whatever the caller sent
  ([Render: PocketBase on Render](https://render.com/articles/host-pocketbase-on-render#making-pocketbase-see-the-real-client-ip);
  [Cloudflare HTTP headers](https://developers.cloudflare.com/fundamentals/reference/http-request-headers/)).

For this Render service, set both values in the active environment to match
`render.yaml` and deploy the service so the application picks up the change.

```text
NEXACHAT_TRUSTED_PROXY_CIDRS=10.0.0.0/8,::1/128
NEXACHAT_CLIENT_IP_HEADER=CF-Connecting-IP
```

The existing `10.0.0.0/8` entry covers the [private network](https://render.com/docs/private-network)
peer seen on [Render](https://rohitpaulk.com/articles/render-rails-remote-ip).
Direct requests to this service also reached the container through IPv6
loopback. The additional `::1/128` entry trusts only that one address. **This
pair is a Render-platform-specific exception, not a template for other hosts.**
Keep this exception specific to this service and verify that only trusted
processes can reach the local listener. Other deployments must establish their
own proxy boundaries: on the Azure VM set only the exact local Caddy hop
(loopback `127.0.0.1/32`/`::1/128` or the specific Docker bridge subnet), never
a broad RFC1918 range. Recheck the peer after platform changes.

`ClientIpResolver` reads the configured header only when the socket peer is in
the trusted range. With `X-Forwarded-For` it walks the chain right-to-left and
returns the first address outside the trusted ranges; a malformed chain falls
back to the proxy peer. A caller-supplied left-most entry can never choose a
bucket. A single-value header with more than one value also falls back to the
peer. Spring's own `getRemoteAddr()` still carries the left-most forwarded
entry, so do not key a new security control on it; use `ClientIpResolver`.

### Post-deploy probe

Use the service's direct `onrender.com` URL for the Render probe. A custom
domain can route to a different backend. Run from two networks (for example an office connection and a
phone hotspot). Never run it from CI or against a production system you do not
own.

1. On network A, send 11 bad logins with a different fake `X-Forwarded-For`
   each time. The response must become `429` by the 11th request (login budget
   is 10 per 5 minutes; run the whole probe inside that window):

   ```sh
   BASE='https://<your-render-service>.onrender.com'
   for i in $(seq 1 11); do
     curl -s -o /dev/null -w "%{http_code}\n" \
       -H 'Content-Type: application/json' \
       -H "X-Forwarded-For: 198.51.100.$i" \
       -d '{"phone":"+84900000000","password":"wrong"}' \
       "$BASE/api/v1/auth/login"
   done
   ```

2. On network A, send one more bad login with a different fake
   `CF-Connecting-IP` and `X-Forwarded-For`. It must stay `429`; any other
   status means the fake header chose a fresh bucket.

3. On network B, send one bad login: it must not be `429` (fresh bucket;
   expected `401`), then ten more must reach `429`. A `429` on the first
   network-B request means the peer did not match
   `NEXACHAT_TRUSTED_PROXY_CIDRS` and every client still shares the proxy
   bucket.

Match the status codes and timestamps to Render's HTTP request log. Verify
[message monitoring](../architecture/admin-console.md#account-message-monitoring)
separately with authorized test accounts. Check a timeline read and a reveal
of a test message against the administrator's known public egress IP. A missing
address or a shared proxy address needs investigation before attribution.

### Vercel same-origin proxy

Browser Social calls use `https://nexachat.io.vn/api/social/v1/...`, which
`site/vercel.json` rewrites to `api.nexachat.io.vn`. In that path Cloudflare
sees Vercel's egress as `CF-Connecting-IP`, so direct-origin header rules alone
would collapse every Social web user into the same per-IP bucket. To recover
the browser address:

1. Generate one random value of at least 32 bytes (for example
   `openssl rand -hex 32`).
2. Set the same value as `NEXACHAT_VERCEL_ORIGIN_SECRET` in the Vercel project
   (Production) and on the Render service. For a rotation, comma-separate the
   new and previous values in `NEXACHAT_VERCEL_ORIGIN_SECRET` on Render; the
   Vercel project uses the new value only.
3. `site/vercel.json`'s `routes` transform deletes any visitor-supplied
   `X-NexaChat-Origin-Secret`, `X-Real-IP` and `X-Forwarded-For`, then sets the
   configured origin secret on `/api/*` rewrites. `ClientIpResolver` accepts only
   the single-value `X-Vercel-Forwarded-For` header that Vercel writes on the
   proxied request, and only when that secret matches; `X-Real-IP` and
   `X-Forwarded-For` are never trusted on this path. If the header is missing,
   duplicated, comma-separated, malformed or inside the trusted proxy ranges,
   the request keeps the direct-origin `CF-Connecting-IP` behavior (the shared
   Vercel-egress bucket).

The secret is a rate-limit attribution key, not an authentication credential:
a leak degrades to today's shared-egress bucket, while a missing or mismatched
secret never blocks requests. The existing direct-origin probe above still
applies to `https://api.nexachat.io.vn`; for the browser path, verify two
different networks receive independent login/refresh buckets via
`https://nexachat.io.vn/api/social/v1/session/*` and that spoofing
`X-Real-IP`/`X-Forwarded-For` does not change the bucket (Vercel overwrites
those headers and the platform-only `X-Vercel-Forwarded-For` header is what the
server reads; a missing visitor header must collapse to the shared egress
bucket rather than the spoofed address).

## 9. Repairing applied-migration drift

Applied migrations must never change, but three of them did before this was
enforced: V36's column widening (28d8a492, c99ef64c), V28's nonce-binding
additions (0aea55645, ac29e4f1e) and the `V27__google_signin.sql` → `V28`
rename (a974b1884). A database that applied an older version holds stale
checksums in `flyway_schema_history`, and Flyway runs on every boot with
validation (`application-prod.yml:46-47`) — so the boot aborts before
`V45__repair_applied_migration_drift.sql` (which repairs the two
edit-in-place classes) can run.

**Symptom.** The Render deploy stays on the old build; the new one never
passes its health check. The boot log ends with:

```text
org.flywaydb.core.api.exception.FlywayValidateException: Validate failed: Migrations have failed validation
Migration checksum mismatch for migration version 36
```

(10, 28 or 36 — whichever edited file that database applied). Redeploying
the same commit loops on the same failure; the fix is one `flyway repair`.

**One-time fix.** Run repair against the direct PostgreSQL URL from the
service's `DATABASE_URL` (Render Dashboard → Environment, or the env-var diff
in §3; current production is Azure Database for PostgreSQL Flexible Server;
legacy standalone Neon uses its direct non-pooler host), then redeploy the
exact SHA:

```sh
mvn -q -f server/pom.xml org.flywaydb:flyway-maven-plugin:11.13.3:repair \
  -Dflyway.url="jdbc:postgresql://<postgres-host>/nexachat?sslmode=require" \
  -Dflyway.user="$DATABASE_USER" \
  -Dflyway.password="$DATABASE_PASSWORD" \
  -Dflyway.locations=filesystem:server/src/main/resources/db/migration
```

The plugin is pinned to the app's Flyway version (pom `flyway.version`), the
full coordinates avoid prefix resolution against the disabled
`flyway-community-db-support` repository, and the `filesystem:` location
reads the migration sources without a prior build. Repair touches no schema
objects: it realigns recorded checksums with the files in the repository
(logs `Repairing Schema History table for version 36 ... Checksum: ...`) and
is a no-op on a database that never applied an old version.

**Legacy Google link nonces.** A database that ran the pre-V28 link issuance
can hold `purpose='link'` nonces without the `user_id` and
`access_token_id_hash` bindings that V28's edited schema requires. V45 adds
`ck_google_nonce_binding`, so those rows would abort the boot even after
repair. The Flyway `beforeMigrate` callback
(`server/src/main/resources/db/callback/beforeMigrate.sql`) now clears those
unusable transient rows before V45 validates the constraint; it is guarded by
`to_regclass` and the column check, so it is a no-op on fresh databases and on
databases that never created the table. No manual SQL step is needed.

**Special case: a database that applied the old `V27__google_signin.sql`.**
The rename left that database with version 27 applied under the old name and
no row for 28. After repair, the version-27 row is realigned to the current
`V27__account_recovery_email_otp.sql`, so that migration is recorded as
applied even though its `users.email` columns and `email_otps` table were
never created — apply `V27__account_recovery_email_otp.sql` by hand once.
Then reconcile the collision: on that database the current `V28` has not
run yet and fails on `CREATE TABLE google_signin_nonces` /
`CREATE TABLE user_identities`. Either:

1. Back up, then drop the V27-created `google_signin_nonces` and
   `user_identities` objects. The current V28 re-creates both in the current
   shape on the next deploy. Nonce rows are transient single-use values; the
   `user_identities` rows are live Google links, so affected users must link
   again.
2. Insert a `flyway_schema_history` row for version 28 manually (description
   `'google signin'`, script `'V28__google_signin.sql'`, `success TRUE`),
   then run the repair command again to realign its checksum. V28 is then
   skipped and V45 repairs the old nonce shape — but the pre-rename nonce
   table also lacks the rename's own `purpose` column,
   `ck_google_nonce_purpose` and the purpose-aware expiry index, and V45
   fails on `ck_google_nonce_binding` (`column "purpose" does not exist`)
   until those are applied by hand too. Choose this only when dropping
   `user_identities` is unacceptable.

**Policy.** Never edit, rename or delete an applied migration — ship a new
forward migration instead. The repo-hygiene CI gate
(`tools/checks/check-migrations-immutable.py`) enforces this on every PR,
renames included.
