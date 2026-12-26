# Deploy the NexaChat primary API on the Azure VM

The primary production API runs on an always-on Azure Linux VM behind Caddy at
`https://api.nexachat.io.vn`. Render Free is the manual backup/failover target
([deploy-render.md](deploy-render.md)), and the static site stays on Vercel.
This page documents the primary rollout, post-deploy checks and rollback from
repository evidence and the discovered production topology. It contains no
secret values.

| Piece | Primary | Backup / failover |
|---|---|---|
| API | Azure VM `nexachat-vm` in resource group `NEXACHAT-PROD-RG`, public IP `104.208.81.127`, SSH user `azureuser`, app directory `/opt/nexachat`, Compose service `nexachat-app` | Render Free service `srv-dbq87hon74is73cdqhkg` at `https://nexachat-api-rl1v.onrender.com` |
| TLS / edge | Caddy on the VM (`Via: 1.1 Caddy`, Let's Encrypt for `api.nexachat.io.vn`) | Render edge + Cloudflare |
| Database | Shared Azure Database for PostgreSQL Flexible Server 18.7 (direct PostgreSQL connection with TLS; host/plan recorded outside the repository) | Same database |
| Object storage | Shared private Azure Blob Storage container (`NEXACHAT_STORAGE_PROVIDER=azure`); legacy Supabase S3 bucket is historical only | Same account/container |
| Site / admin bundle | Vercel project `prj_eanbAYRy8PomolDiKMnfT1NLOpPh` at `https://nexachat.io.vn` | n/a |

The VM's `/opt/nexachat/.env`, `docker-compose.yml` and operator
`docker-compose.override.yml` are **not** tracked in this repository. The
repository `docker-compose.yml` tags the app image `nexachat-app:1.0.0`; the VM
override selects `nexachat-app:azure-prod`, which the rollout below retags. Do
not overwrite the VM compose override with the repository file. Record the
primary environment variable names in the operator change record (values stay
in the VM env file or secret store).

## 1. Prerequisites

- **SSH access**: an operator key for `azureuser@104.208.81.127` that works
  non-interactively (`ssh -o BatchMode=yes -o StrictHostKeyChecking=yes`).
  Keep host-key checking enabled; never disable it or print the key.
- **VM tooling**: Docker Engine with Compose v2, `docker inspect`, `sha256sum`
  and `base64` available to `azureuser`; the existing `nexachat-app` container
  is running and healthy before starting a rollout.
- **GHCR pull access**: Docker on the VM can pull
  `ghcr.io/jasontm17/nexachat_appj/nexachat-server:sha-<7-char>`. Restore or
  refresh the VM's GHCR login if a pull is denied; never put the token on a
  command line that is echoed into logs.
- **Verified source SHA**: a 40-character commit SHA on `main` whose GitHub
  Actions `CI` run is green and whose `publish-container` job succeeded
  (`.github/workflows/ci.yml`). That job pushes `:latest` and `:sha-<7-char>`
  with label `org.opencontainers.image.revision=<full-sha>`. Deploy the
  immutable `sha-<7-char>` tag, never `:latest`.
- **Config snapshot**: confirm `/opt/nexachat/.env`,
  `docker-compose.yml` and `docker-compose.override.yml` exist and are readable
  by the deploy user. Hash them before and after rollout; a changed hash means
  the rollout modified configuration and must be treated as a failure.

## 2. Rollout flow

These steps mirror the proven operator helper described in §5. Run them over
SSH or from a helper that sends the same script; `TARGET` is the full verified
SHA and `SHORT` is its first seven characters.

```bash
set -euo pipefail
cd /opt/nexachat

TARGET="<40-char-verified-sha>"
SHORT="${TARGET:0:7}"
IMAGE_REPO="ghcr.io/jasontm17/nexachat_appj/nexachat-server"
TAG="${IMAGE_REPO}:sha-${SHORT}"

PREVIOUS_IMAGE="$(docker inspect nexachat-app --format '{{.Image}}')"
PREVIOUS_REV="$(docker inspect nexachat-app \
  --format '{{ index .Config.Labels "org.opencontainers.image.revision" }}')"
CONFIG_BEFORE="$(sha256sum .env docker-compose.yml docker-compose.override.yml 2>/dev/null | sha256sum | awk '{print $1}')"

echo "previous_rev=${PREVIOUS_REV}"
echo "config_before_hash=${CONFIG_BEFORE}"
if [ "$PREVIOUS_REV" = "$TARGET" ]; then
  echo "ALREADY_AT_TARGET"
  exit 0
fi
```

1. **Pull and verify the exact image** before touching the running container:

   ```bash
   docker pull "$TAG"
   NEW_REV="$(docker image inspect "$TAG" \
     --format '{{ index .Config.Labels "org.opencontainers.image.revision" }}')"
   if [ "$NEW_REV" != "$TARGET" ]; then
     echo "REVISION_MISMATCH: expected $TARGET got $NEW_REV"
     exit 1
   fi
   ```

2. **Tag the rollback and target images**:

   ```bash
   docker tag "$PREVIOUS_IMAGE" "nexachat-app:pre-${SHORT}"
   docker tag "$TAG" nexachat-app:azure-prod
   ```

3. **Recreate only the app service**, without build, pull or dependency
   changes:

   ```bash
   docker compose up -d --pull never --no-build --no-deps nexachat-app
   ```

4. **Wait for a healthy, zero-restart container at the target revision**.
   Poll up to about 270 seconds (90 × 3 s); require
   `revision == TARGET`, `Status == running`, `Health == healthy` and
   `RestartCount == 0`:

   ```bash
   ok=0
   for i in $(seq 1 90); do
     state="$(docker inspect nexachat-app --format \
       '{{ index .Config.Labels "org.opencontainers.image.revision" }}|{{.State.Status}}|{{.State.Health.Status}}|{{.RestartCount}}')"
     if [ "$state" = "${TARGET}|running|healthy|0" ]; then
       ok=1
       break
     fi
     sleep 3
   done
   ```

5. **Confirm the environment and compose config did not change**:

   ```bash
   CONFIG_AFTER="$(sha256sum .env docker-compose.yml docker-compose.override.yml 2>/dev/null | sha256sum | awk '{print $1}')"
   if [ "$ok" = "1" ] && [ "$CONFIG_BEFORE" = "$CONFIG_AFTER" ]; then
     echo "AZURE_HEALTHY rev=${TARGET} config_unchanged=1"
   else
     echo "ROLLOUT_FAILED ok=${ok} config_unchanged=$([ "$CONFIG_BEFORE" = "$CONFIG_AFTER" ] && echo 1 || echo 0)"
   fi
   ```

If the check fails, run the rollback in §4 immediately.

6. **Post-deploy checks** (§3). The rollout is not complete until the public
   health endpoints and smoke test pass.

### Rollback during a rollout

Restore the saved previous image by ID (not by pulling a tag):

```bash
docker tag "$PREVIOUS_IMAGE" nexachat-app:azure-prod
docker compose up -d --pull never --no-build --no-deps nexachat-app
```

Wait for `revision == PREVIOUS_REV`, `running`, `healthy`, `RestartCount == 0`
using the same inspect loop, then run §3. If rollback does not become healthy,
report the outage with the container logs and escalate; do not loop restarts.
If the failed release applied a Flyway migration, follow the forward-only rule
in §4.

## 3. Post-deploy verification

Run from an operator machine (read-only):

```bash
curl -fsS https://api.nexachat.io.vn/actuator/health
curl -fsS https://api.nexachat.io.vn/actuator/health/readiness
curl -fsS https://api.nexachat.io.vn/actuator/health/liveness

bash tools/ops/prod-smoke.sh https://api.nexachat.io.vn
bash tools/ops/prod-smoke.sh --site-url https://nexachat.io.vn https://api.nexachat.io.vn
```

`/actuator/health/readiness` covers `db`, `flyway`, `diskSpace` and
`refreshReplay`; a DOWN component is a failed deploy. Run the read-only smoke
first. `--write` creates and deletes disposable `+84908` test accounts and
exercises storage; run it only when a write verification is authorized. The
`--site-url` run also checks the Vercel site, `/social/`, `/admin/`, `/join/`
and `/.well-known/assetlinks.json` (admin console bundle freshness requires the
regenerated `site/admin/` bundle in the release commit).

On the VM, confirm the running container revision and inspect recent logs
(redaction requires the `json-logs` profile; never paste raw logs into public
issues):

```bash
docker inspect nexachat-app --format \
  '{{ index .Config.Labels "org.opencontainers.image.revision" }} {{.State.Status}} {{.State.Health.Status}} {{.RestartCount}}'
docker logs --tail 200 nexachat-app
docker inspect nexachat-app --format '{{json .HostConfig.LogConfig}}'
```

The last command must show `"Type":"json-file"` with bounded `max-size` and
`max-file` options. The repository `docker-compose.yml` sets
`max-size: "10m"` / `max-file: "5"` on both services, but the VM's
`docker-compose.override.yml` is untracked: if the inspect output has no log
limits, add the same `logging` block to that override and recreate only the
app container. Unbounded json-file logs can fill the VM disk and trip the 1 GB
`diskSpace` readiness threshold.

Record the deployed SHA, previous SHA, health results, smoke result and config
hash equality in the operator change record.

## 4. Rollback and forward-only migrations

- **Application rollback**: reuse the `nexachat-app:pre-<short>` tag or saved
  previous image ID, retag `nexachat-app:azure-prod`, recreate `nexachat-app`
  and verify revision/health as above.
- **Forward-only Flyway**: migrations run on boot with validation enabled
  (`validate-on-migrate: true`). If a release applied a new migration, an older
  image can fail startup because its Flyway history knows fewer migrations.
  Roll application logic back only when it is schema-compatible; otherwise
  deploy a forward fix commit that keeps schema compatibility or adds a
  compensating migration. Never edit `flyway_schema_history` manually without
  schema reconciliation.
- **Database restore**: restore only from a verified pre-upgrade backup and
  follow [backup-recovery.md](backup-recovery.md). Restoring the database
  without the paired Azure Blob/legacy S3 object recovery leaves dangling
  media references.

## 5. Shared database, Blob storage and backup notes

- **Database**: the primary VM and Render backup share one Azure Database for
  PostgreSQL Flexible Server 18.7 database. Use a direct PostgreSQL connection
  with TLS (`sslmode=require`); do not route Flyway or the application through a
  transaction-mode pooler because Flyway and `ScheduledAdvisoryLock` rely on
  session-level advisory locks. Flyway applies migrations on whichever instance
  boots first; deploy the primary first and keep the shared schema
  backward-compatible for the backup, or roll both together. Plan tier, host
  name and backup retention are Azure portal settings not recorded in the
  repository; review them with the manual checks in
  [production-runbook.md](production-runbook.md) §8 and
  [free-tier-observability.md](free-tier-observability.md). The historical
  Neon Serverless setup is optional/standalone only and is not the production
  database; see [deploy-render.md](deploy-render.md#optional-legacy-standalone-neon-setup).
- **Object storage**: both APIs write new uploads to the same private Azure
  Blob container; the legacy Supabase S3 bucket holds historical files only.
  Rotate the Azure account key on the VM and Render in a coordinated window
  and verify an upload with `prod-smoke.sh --write`.
- **Backups**: take a paired backup before schema-changing releases where
  practical. `tools/backup/backup.py` requires `--quiesced` with zero active
  writers and writes a local bundle, so a 24/7 primary needs a drained window
  or provider-native snapshot/PITR; see [backup-recovery.md](backup-recovery.md).

## 6. Environment and proxy trust on the VM

The VM env is not versioned in the repository. Before enabling traffic, verify
these keys (names only; values stay in `/opt/nexachat/.env` or the secret
store):

| Key | Purpose |
|---|---|
| `SPRING_PROFILES_ACTIVE` | Must include `prod,json-logs` so logs use `RedactingJsonLayout`. |
| `NEXACHAT_TRUSTED_PROXY_CIDRS` | Peer addresses of the local Caddy hop to the JVM (exact loopback address such as `127.0.0.1/32`/`::1/128` or the specific Docker bridge subnet Caddy uses), not broad RFC1918 ranges. |
| `NEXACHAT_CLIENT_IP_HEADER` | `X-Forwarded-For` when Caddy appends to it; use a single-value edge header only if that edge overwrites the caller value. |
| `NEXACHAT_VERCEL_ORIGIN_SECRET` | Same value as the Vercel production project; lets the server read `X-Vercel-Forwarded-For` for browser Social traffic proxied through `nexachat.io.vn`. |
| `NEXACHAT_CORS_ALLOWED_ORIGINS` / `NEXACHAT_ADMIN_ALLOWED_ORIGINS` | Exact browser origins for the public site and admin console. |
| `NEXACHAT_UPLOADS_MAX_CONCURRENT` | Lower it if the VM heap cannot hold several 25 MB buffers; the default is 16 outside Render. |
| `NEXACHAT_RETENTION_*` | Global switch, dry-run off and explicit per-job switches control deletion; all are off/dry-run by default. |
| `MANAGEMENT_EXPOSURE` | Keep `health` unless a loopback scraper needs `metrics`/`prometheus`. |

**Proxy trust verification**: with an empty `NEXACHAT_TRUSTED_PROXY_CIDRS`,
every client shares Caddy's socket peer as the rate-limit bucket (10 failed
logins per 5 minutes can lock out all users). After any Caddy, compose network
or env change, run the two-network login-budget probe described in
[deploy-render.md §8](deploy-render.md#8-client-ip-behind-renders-proxy) against
`https://api.nexachat.io.vn`: 11 bad logins from network A must reach `429` by
the eleventh request while a bad login from network B must not start at `429`.
For the Vercel-proxied browser path, verify independent buckets through two
networks on `https://nexachat.io.vn/api/social/v1/session/*` and confirm
spoofed `X-Forwarded-For`/`X-Real-IP` do not change the bucket. A shared
bucket or reversed result means the CIDR/header/secret configuration is wrong.

## 7. `deploy_all.py` helper pattern

Operators keep a local helper (for example under an untracked plans workspace,
not in the application source) that automates release orchestration. Its
observed pattern is:

- read credentials from a local env file in memory only and never print them;
- accept a full 40-character SHA and reject anything else;
- steps `ci,render,azure,vercel,health` (or `all`): wait for the `main` CI run
  and `publish-container` success, deploy the exact SHA on Render, run the SSH
  rollout above on the VM, promote the matching Vercel production deployment
  (`prj_eanbAYRy8PomolDiKMnfT1NLOpPh`), then poll
  `https://api.nexachat.io.vn/actuator/health`,
  `https://nexachat-api-rl1v.onrender.com/actuator/health` and
  `https://nexachat.io.vn/api/social/v1/config`.

Treat that helper as a convenience wrapper around this runbook, not as proof
of correctness: after it finishes, still confirm the CI conclusion, the image
revision label, config-hash equality, the read-only smoke test and the Render
backup URL health. Never embed credentials or copy its env file into the
repository.

## 8. Safe image retention cleanup

Repeated rollouts accumulate historical `nexachat-app:pre-*` and
`ghcr.io/...:sha-*` images (~867 MB each). Periodically run
`tools/ops/prune-azure-images.sh` on the VM (or pipe it over SSH) to reclaim
unused disk space while preserving all running container images,
`nexachat-app:azure-prod`, and the most recent rollback tag (`KEEP_PRE=1` by
default). The script never touches Docker volumes, running containers, or
`/opt/nexachat/.env`.
