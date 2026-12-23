# Paired backup and local restore

NexaChat stores conversation history in PostgreSQL and media in a filesystem,
an S3-compatible bucket, or Azure Blob Storage. The tools under `tools/backup/`
capture **both** together for the `local`, `s3` and `azure` storage providers so
a fixture can be rebuilt on an empty local stack with hash verification.
Production's Azure Blob Storage (new uploads) plus legacy Supabase S3
(historical files) split can be captured against one database snapshot with
the optional legacy S3 fallback described below.

This is **not** a production backup scheduler. There is no `--production` flag.
Operators must name a protected destination and maintenance window before any hosted
run (see release checklist §demo backup scope and the owner-action checklist
below). No unattended schedule or offsite upload exists in the repository.

## Storage kinds

The server supports three storage providers
(`server/src/main/java/com/nexachat/config/StorageProviderConfiguration.java`);
the paired backup tool supports all three:

| Kind | Server config | Tool env | Paired backup support |
| --- | --- | --- | --- |
| `local` | `NEXACHAT_STORAGE_PROVIDER=local`, `STORAGE_ROOT` / `nexachat.storage.root` | `NEXACHAT_STORAGE_ROOT` | Supported |
| `s3` | `NEXACHAT_STORAGE_PROVIDER=s3` plus endpoint, bucket, keys | Same names as `.env.example` | Supported (optional `boto3` required only when capturing from S3) |
| `azure` | `NEXACHAT_STORAGE_PROVIDER=azure` plus `NEXACHAT_STORAGE_AZURE_ACCOUNT_NAME`, `NEXACHAT_STORAGE_AZURE_ACCOUNT_KEY`, `NEXACHAT_STORAGE_AZURE_CONTAINER` (optional `NEXACHAT_STORAGE_AZURE_ENDPOINT`) | Same names; `NEXACHAT_STORAGE_AZURE_ACCOUNT_KEY_FILE` also accepted | Supported with the Python standard library only (SharedKey REST GET, API `2023-11-03`); optional legacy S3 fallback below (`boto3` required when enabled) |

## Current production storage split

- Production new uploads go to the shared private **Azure Blob Storage**
  container (`NEXACHAT_STORAGE_PROVIDER=azure` in `render.yaml`; see
  [deploy-azure.md](deploy-azure.md) and [deploy-render.md](deploy-render.md)).
- The former **Supabase Storage** S3-compatible bucket retains historical
  files only; Azure receives new uploads.
- `tools/backup/backup.py` supports `azure` directly. To capture both stores
  against the same consistent database snapshot, set
  `BACKUP_LEGACY_S3_FALLBACK=1` together with the legacy S3 settings
  (`NEXACHAT_STORAGE_S3_ENDPOINT`, `NEXACHAT_STORAGE_S3_BUCKET`,
  `NEXACHAT_STORAGE_S3_ACCESS_KEY_ID`, `NEXACHAT_STORAGE_S3_SECRET_ACCESS_KEY`;
  optional `NEXACHAT_STORAGE_S3_REGION`, `NEXACHAT_STORAGE_S3_PATH_STYLE_ACCESS`,
  same semantics as the `s3` provider). The flag is disabled by default; when
  enabled, the S3 credentials and `boto3` are required up front so the capture
  fails closed before taking a snapshot.
- With the flag enabled, each referenced key is fetched from Azure Blob Storage
  first. Only an Azure HTTP 404 triggers a legacy S3 GET; any other Azure error
  (403, 5xx, network/read failure) aborts the capture instead of reading another
  store. If a key is missing from both stores it is reported as a missing
  reference and nothing is published. Each captured object records
  `"source": "azure"` or `"source": "s3"` in `manifest.json` (an additive field
  under format version 1; restore ignores it).
- Without `BACKUP_LEGACY_S3_FALLBACK=1`, Azure-only capture works whenever no
  referenced historical keys remain; missing keys fail the capture as usual.
- Restore remains the local fixture restore described below; it does not write
  back to Azure or S3. Live hosted capture is operator-run and requires the
  Azure (and, when enabled, legacy S3) credentials and network access. The unit
  tests use a local HTTP stub server and synthetic keys, not live credentials.

Example production-split capture (secrets stay in env or `*_FILE` paths, never
argv):

```bash
export NEXACHAT_STORAGE_PROVIDER=azure
export NEXACHAT_STORAGE_AZURE_ACCOUNT_NAME=<storage-account>
export NEXACHAT_STORAGE_AZURE_ACCOUNT_KEY_FILE=/path/to/azure-account-key.txt
export NEXACHAT_STORAGE_AZURE_CONTAINER=<private-container>
# optional: export NEXACHAT_STORAGE_AZURE_ENDPOINT=https://<account>.blob.core.windows.net
export BACKUP_LEGACY_S3_FALLBACK=1
export NEXACHAT_STORAGE_S3_ENDPOINT=<legacy-s3-endpoint>
export NEXACHAT_STORAGE_S3_BUCKET=<legacy-bucket>
export NEXACHAT_STORAGE_S3_ACCESS_KEY_ID=<legacy-key-id>
export NEXACHAT_STORAGE_S3_SECRET_ACCESS_KEY=<legacy-secret>
export NEXACHAT_STORAGE_S3_REGION=ap-southeast-1   # optional; defaults to AWS_REGION/auto
python tools/backup/backup.py --target prod-snapshot --output /protected/empty/dir --quiesced
```

## Production backup schedule and restore drill (owner action required)

### Current status

The repository ships `tools/backup/backup.py` and `tools/backup/restore.py` with
unit tests, but **no unattended backup scheduler exists**: there is no GitHub
Actions backup workflow, no cron/systemd unit, and no upload or replication
step. A run writes a complete bundle only to a local `--output` directory. The
tool requires `--quiesced` and fails when any non-idle database session exists
(`pg_stat_activity` check); it copies referenced objects before running
`pg_dump`, so live writes between the object copy and the dump are outside a
single consistent snapshot; and `manifest.json` is unsigned. Restore targets
only an empty local fixture database matching `nexachat_restore_*` and an empty
local storage directory. No production restore has been verified or is
supported by the tool.

**Owner action:** choose and operate a scheduled offsite backup path (external
scheduler/cloud job or provider-native protection) with failure alerting, and
record a restore drill. Until that exists, RPO/RTO are unproven. A read-only
verification helper (`tools/backup/verify_freshness.py`) and the Admin Ops
status endpoint can check manifest freshness and restore-drill evidence once
the owner configures a directory/file (see "Scheduled offsite backup automation
design" below); they do not take or upload backups themselves.

### Recommended targets (not yet guaranteed)

| Measure | Recommendation | Notes |
|---|---|---|
| RPO | ≤ 24 h for a full paired bundle; ≤ 5–15 min only if Azure Database for PostgreSQL Flexible Server point-in-time restore (or legacy standalone Neon PITR/branching) is configured with a matching retention window | The current repository tooling provides no PITR evidence; confirm the configured retention in the provider portal. |
| RTO | ≤ 4 h to a working staging/hosted replacement during a drill | Depends on database size, media size and operator availability; measure in the drill. |
| Retention | 7 daily, 4 weekly, 3 monthly offsite copies (or the owner's policy) | Keep at least one copy in a separate account/region with immutability/object lock where available. |
| Drill cadence | After every schema-changing release that affects backup/restore, and at least quarterly | Record date, bundle `created_at`, bytes, restore duration and gaps. |

### Scheduled offsite backup checklist

- [ ] **Name the owner and scheduler.** The scheduler runs outside this
      repository (operator host, cloud job or CI with protected secrets), runs
      at the chosen cadence, and alerts on non-zero exit or a missed run
      (dead-man switch). Do not add a workflow that silently stores secrets or
      dumps in the repository.
- [ ] **Enable provider-native protection as a backstop.**
      - Azure Database for PostgreSQL Flexible Server 18.7: configure automated
        backups / point-in-time restore retention and record the retention
        window from the Azure portal. (Legacy standalone Neon deployments:
        enable PITR/history retention or scheduled branches if the plan
        supports it.)
      - Azure Blob Storage: enable versioning, soft delete and (if available)
        immutability for the shared private container, or schedule a separate
        export/copy of the container.
      - Legacy Supabase Storage S3 bucket: enable object versioning or schedule
        an export; it is not covered by Azure-side protection.
- [ ] **Quiesce writers or use a snapshot.** Because `backup.py` fails on any
      non-idle DB session and copies objects before the dump, run it in a
      drained/maintenance window (stop or drain every writer: the primary
      `nexachat-app`, any awake Render backup, and scheduled jobs), or use a
      provider snapshot as the consistency point. Do not schedule it against
      live traffic and ignore failures.
- [ ] **Capture the paired bundle** to a new, empty, owner-only directory
      outside any repository or synced folder (secrets only via environment or
      `*_FILE`, never argv):

      ```bash
      export NEXACHAT_STORAGE_PROVIDER=azure
      export NEXACHAT_STORAGE_AZURE_ACCOUNT_NAME=<storage-account>
      export NEXACHAT_STORAGE_AZURE_ACCOUNT_KEY_FILE=<path-to-key-file>
      export NEXACHAT_STORAGE_AZURE_CONTAINER=<private-container>
      export BACKUP_LEGACY_S3_FALLBACK=1
      export NEXACHAT_STORAGE_S3_ENDPOINT=<legacy-s3-endpoint>
      export NEXACHAT_STORAGE_S3_BUCKET=<legacy-bucket>
      export NEXACHAT_STORAGE_S3_ACCESS_KEY_ID=<legacy-key-id>
      export NEXACHAT_STORAGE_S3_SECRET_ACCESS_KEY=<legacy-secret>
      export BACKUP_DB_URL=<azure-postgresql-jdbc-url-with-sslmode-require>
      export BACKUP_DB_USER=<role>
      export BACKUP_DB_PASSWORD_FILE=<path-to-db-password-file>
      umask 077
      python tools/backup/backup.py --target prod-<UTC-date> \
        --output <new-empty-bundle-dir> --quiesced
      ```

      A non-zero exit, missing `complete.marker`, non-empty
      `reconciliation.missing`, or a missing key fails the run; do not upload a
      partial bundle.
- [ ] **Verify bundle integrity before upload** (hashes match the manifest):

      ```bash
      python - "<bundle-dir>" <<'PY'
      import hashlib, json, pathlib, sys
      bundle = pathlib.Path(sys.argv[1])
      manifest = json.loads((bundle / "manifest.json").read_text(encoding="utf-8"))
      assert (bundle / "complete.marker").exists(), "missing complete.marker"
      def sha(path):
          h = hashlib.sha256()
          with path.open("rb") as f:
              for chunk in iter(lambda: f.read(1024 * 1024), b""):
                  h.update(chunk)
          return h.hexdigest()
      assert sha(bundle / manifest["database"]["dump_file"]) == manifest["database"]["sha256"]
      for entry in manifest["objects"].values():
          assert sha(bundle / "objects" / entry["backup_name"]) == entry["sha256"]
      assert not manifest["reconciliation"]["missing"]
      print("PASS", manifest["created_at"], manifest["reconciliation"])
      PY
      ```
- [ ] **Encrypt and store offsite.** A bundle contains the full database dump
      and private media. Encrypt it with an operator-controlled key (for example
      `age`/GPG/KMS) or upload only to encrypted object storage with a
      least-privilege write-only role, versioning and object lock; store the
      encryption key separately from the backups. Remember `manifest.json` is
      not signed or MACed: treat the destination as a trust boundary, sign/HMAC
      the manifest with an operator key, or keep the bucket immutable and
      access-controlled. Record the bundle checksum, timestamp and destination
      in an operations log outside the repository.
- [ ] **Prune and test access.** Prune copies older than the retention policy
      only after the new copy is verified offsite; confirm you can list and
      download a copy with the restore credentials (not just the backup
      credentials).
- [ ] **Never commit bundles or dumps.** Keep `database.sql`, `objects/`,
      `manifest.json`, temp directories and any real data out of git and out of
      the workspace; do not paste dumps or bundle contents into issues or PRs.

### Restore drill checklist

Run in a disposable, isolated environment (never against production, and do
not point `RESTORE_PG_CONTAINER` at a production host or remote Docker
context). Real production bundles contain private user data; limit access and
delete disposable copies after recording the result.

- [ ] **Prepare the bundle.** Copy the chosen offsite bundle to an isolated
      temp directory outside the repository, decrypt it, and re-run the
      hash-verification snippet above. Confirm authenticity (signature/HMAC or
      trusted destination).
- [ ] **Prepare an empty local target.** Start a disposable local Postgres
      container (for example the Compose `db` service), create an empty
      database named `nexachat_restore_drill`, and create an empty storage
      directory. `restore.py` refuses non-empty targets and target names
      outside `nexachat_restore_*`.
- [ ] **Restore with verification:**

      ```bash
      export RESTORE_DB_USER=<local-role>
      export RESTORE_PG_CONTAINER=<disposable-local-container>
      export RESTORE_STORAGE_ROOT=<empty-local-storage-dir>
      python tools/backup/restore.py \
        --manifest <bundle-dir>/manifest.json \
        --target nexachat_restore_drill \
        --verify
      ```

      Confirm exit 0 and that `--verify` checks every object hash.
- [ ] **Validate the restored application.** Boot the current server JAR
      against the restored database and storage on a private loopback port;
      confirm Flyway validates the schema, `/actuator/health` is `UP`, a known
      historical message/attachment can be read, and a sampled attachment's
      SHA-256 matches `manifest.json`. Do not expose the restored stack to the
      public internet.
- [ ] **Record results and clean up.** Log the drill date, bundle timestamp,
      total bytes, restore wall time, Flyway/health result and any mismatch in
      the operator record. Destroy the disposable database, storage directory,
      decrypted copies and downloaded bundle per the retention policy.
- [ ] **Hosted recovery (manual, not automated).** `restore.py` does not target
      Azure, S3 or any remote host. For real recovery, the owner must use an
      Azure Database for PostgreSQL Flexible Server point-in-time restore or
      import the dump into a new hosted database (legacy standalone Neon
      deployments: a Neon branch/PITR), restore objects into the Azure Blob
      container (and legacy S3 where applicable), point `DATABASE_URL` and
      storage settings at the recovered targets, and run health +
      `prod-smoke.sh`. Rehearse that path in a non-production project before
      relying on it.

## Scheduled offsite backup automation design (owner-operated)

No workflow, cron unit or upload job is added to the repository: any scheduler
with production credentials is owner-operated outside this repo. The design
below keeps that boundary while giving the Admin Ops dashboard and an external
scheduler a verifiable signal.

1. **Capture** on the owner scheduler (daily, in a drained/maintenance window
   or from a provider snapshot consistency point) with credentials only in the
   scheduler's secret store or `*_FILE` env vars:

   ```sh
   python tools/backup/backup.py --target "prod-$(date -u +%F)" \
     --output "$NEW_EMPTY_BUNDLE_DIR" --quiesced
   ```

   The destination must be a new empty directory outside any repository or
   synced folder; a non-zero exit, missing `complete.marker`, non-empty
   `reconciliation.missing` or missing key fails the run before upload.
2. **Verify and encrypt** the bundle (hash snippet above), then encrypt with an
   operator-held key (for example `age`/GPG/KMS) or upload only to encrypted
   object storage with a least-privilege write-only role, versioning and object
   lock. Store the key separately. Prune old copies only after the new copy is
   verified offsite.
3. **Publish a status-visible copy (optional).** Point
   `NEXACHAT_OPS_BACKUP_DIR` at a read-only directory containing either one
   completed bundle (`manifest.json` + `complete.marker`) or immediate bundle
   subdirectories. The dashboard and `verify_freshness.py` pick the newest
   completed bundle by `created_at`; incomplete bundles are ignored. Do not put
   credentials in that directory.
4. **Record restore-drill evidence** after the quarterly/after-migration drill:

   ```json
   {
     "drilledAt": "2026-12-20T09:00:00Z",
     "bundleCreatedAt": "2026-12-20T02:00:00Z",
     "result": "PASS"
   }
   ```

   Save it as `<backup-dir>/restore-drill.json` or point
   `NEXACHAT_OPS_RESTORE_DRILL_FILE` at it. Only the timestamp is evaluated;
   never store credentials or user data in this evidence file.
5. **Verify freshness (cron/systemd timer/monitoring):**

   ```sh
   python tools/backup/verify_freshness.py \
     --backup-dir /protected/backups \
     --restore-drill-file /protected/backups/restore-drill.json \
     --max-age-hours 24 \
     --restore-drill-max-age-days 90
   ```

   It prints JSON without absolute paths or secret values and exits `0` (fresh
   backup + OK drill), `2` (missing/stale backup or absent/stale/invalid drill),
   or `1` (unset/unreadable backup directory). Pass
   `--allow-missing-restore-drill` to fail only on backup freshness. Schedule
   it outside the repository and alert on non-zero exit or a missed run
   (dead-man switch).

   Example owner-host cron entry (values/keys stay in the owner environment):

   ```cron
   17 3 * * * /owner/bin/nexachat-backup.sh >> /var/log/nexachat-backup.log 2>&1
   47 4 * * * python /opt/nexachat/tools/backup/verify_freshness.py --backup-dir /protected/backups >> /var/log/nexachat-backup-check.log 2>&1
   ```

6. **Dashboard integration.** When the server runs with
   `NEXACHAT_OPS_BACKUP_DIR` (and optional `NEXACHAT_OPS_RESTORE_DRILL_FILE`),
   `GET /api/v1/admin/ops/status` reports the latest bundle age, stale flag
   (default `>24h`, `NEXACHAT_OPS_BACKUP_STALE_HOURS`) and restore-drill status
   (default stale `>90d`, `NEXACHAT_OPS_RESTORE_DRILL_MAX_AGE_DAYS`), and adds
   `backup_stale`, `restore_drill_missing` or `restore_drill_stale` to
   `driftFlags`. When the directory is unset or unreadable, the endpoint reports
   `configured=false`/`UNKNOWN` and never fails.

## Reference discovery

Object keys are taken from migrated schema columns, not guessed:

- `message_attachments.storage_key` (V1)
- `public_images.storage_key` (V43), for both public feed images and videos
- Public profile covers referenced by `users.cover_url` (requires schema V76 or later)
- Avatar files referenced by `users.avatar_url` and `conversations.avatar_url`
  when the URL contains `/api/v1/files/` (same rule as `AvatarUrlPolicy` on the server)

## Backup

Credentials are read from environment variables or `*_FILE` paths only — never from argv.

```bash
export BACKUP_DB_URL=jdbc:postgresql://localhost:5433/nexachat_v12_backup_src
export BACKUP_DB_USER=nexachat
export BACKUP_DB_PASSWORD_FILE=/path/to/local-password.txt
export NEXACHAT_STORAGE_PROVIDER=local
export NEXACHAT_STORAGE_ROOT=./data/uploads
export BACKUP_PG_CONTAINER=nexachat-db-1   # optional: exec psql inventory in compose db

python tools/backup/backup.py --target fixture --output /tmp/nexachat-backup --quiesced
```

Behavior:

- Requires `--quiesced` and zero active DB writers (fails closed on concurrent capture).
- `NEXACHAT_STORAGE_PROVIDER` accepts `local`, `s3` or `azure`; any other value exits
  with `NEXACHAT_STORAGE_PROVIDER must be local, s3 or azure.`
- Uses a lock file (`.capture.lock`) and writes `complete.marker` **after** manifest + objects.
- `pg_dump` always runs from the Postgres client image `BACKUP_PGDOCKER_IMAGE` (default
  `postgres:18-alpine@sha256:5a7b763f3942d5a6fb42d1d966db8b86de69dfb6ebe7a95670231bc110622a9d`),
  reaching the host database via `host.docker.internal` on Windows/macOS
  or the configured host. Client major must be ≥ server major; both are recorded in the manifest.
- Passwords are passed via subprocess/docker environment only (`-e PGPASSWORD` without a value
  on argv).
- `azure` capture uses only the Python standard library: each object is fetched with an
  HTTP(S) GET signed with SharedKey (`x-ms-date`, `x-ms-version: 2023-11-03`, and
  `Authorization: SharedKey <account>:<signature>` matching the server's
  `AzureBlobStorageService`). `NEXACHAT_STORAGE_AZURE_ENDPOINT` defaults to
  `https://<account>.blob.core.windows.net` and must be an absolute HTTP(S) URL without
  userinfo, query or fragment; a path prefix such as an emulator's `/devstoreaccount1` is
  included in the canonicalized resource like the server does. Key segments are
  percent-encoded in the request path and canonicalized resource. Responses stream to a
  staging temp file in 64 KiB chunks; HTTP 404 is a missing key, other non-2xx statuses
  fail with status and Azure error code only (never the account key, signature or error
  message body), read/incomplete-body failures, and read/network errors fail closed.
  The Azure account key is included in log redaction.
- Legacy S3 fallback for the production split: with `BACKUP_LEGACY_S3_FALLBACK=1` and the
  legacy S3 env vars present (see above), keys that return Azure 404 are fetched from the
  legacy S3 bucket; the S3 client is built once and closed at the end. A key missing from
  both stores remains a missing reference and fails closed. When the flag is unset/disabled,
  no S3 client is built for `azure` capture and missing Azure keys fail normally.
- Manifest records format version, dump SHA-256, per-object SHA-256, optional per-object
  `source` (`azure`/`s3` for `azure` captures), reference reconciliation, and PostgreSQL
  client/server majors.

## Restore

Restore is limited to an **empty** local fixture database whose name matches
`nexachat_restore_[A-Za-z0-9_]+`, running inside the local Docker container named by
`RESTORE_PG_CONTAINER`, plus an **empty** storage directory. The tool runs `psql` with
`ON_ERROR_STOP=1` and `--single-transaction`, so a failed import rolls back instead of
leaving a partially restored database. Emptiness is always enforced (`--require-empty` is
deprecated and ignored). Point `RESTORE_PG_CONTAINER` only at a disposable local Postgres
container, never at a production host or remote Docker context.

```bash
export RESTORE_DB_USER=nexachat
export RESTORE_PG_CONTAINER=nexachat-db-1
export RESTORE_STORAGE_ROOT=/tmp/nexachat-restore-uploads

python tools/backup/restore.py \
  --manifest /tmp/nexachat-backup/manifest.json \
  --target nexachat_restore_v12 \
  --verify
```

Omit `--verify` only after a successful verify pass. There is no flag to target production.

### Integrity is not authenticity

`manifest.json` and its SHA-256 values detect accidental corruption only; the
manifest is not signed or MACed. Anyone who can modify the backup directory
can replace the dump/objects and recompute the hashes, and restore pipes the
dump into PostgreSQL. Treat every bundle as a trusted artifact produced by an
operator you trust. If bundles cross trust domains (email, shared storage,
third-party retention), sign or HMAC `manifest.json` with an operator key and
verify it before restore, or use a least-privilege restore role. The restore
tool still rejects non-`nexachat_restore_*` target names and remote-style target strings,
requires an empty restore database and storage directory, rolls back a failed import, and
rejects path traversal/symlink escapes.

## Local rehearsal

Strict fixture (matches JAR Flyway HEAD):

1. Create empty `nexachat_v12_backup_src` on the compose Postgres container.
2. Boot the worktree server JAR once against that database so Flyway migrates to HEAD, then stop it.
3. Load `demo/seed.sql`.
4. Upload one attachment through `POST /api/v1/attachments` and send a `FILE` message referencing it.
5. Run backup with `--quiesced` while the app is stopped.
6. Create empty `nexachat_restore_v12` and an empty storage directory; run restore.
7. Boot the same JAR on a private port (e.g. 18081) with restored DB/storage; log in as a seed user,
   fetch conversation history, and download the attachment. Compare its SHA-256 with the manifest.

Record total backup bytes, wall duration, and the recovery point timestamp from `manifest.json`.

## Tests

```bash
python -m unittest discover -s tools/backup -p "test_*.py" -v
```

Freshness/restore-drill verification tests live in `tools/backup/test_freshness.py`.

Negative coverage includes interrupted capture, corrupt/missing objects, non-empty targets,
traversal keys, active writers, manifest version mismatch, log redaction of secrets,
guards that database passwords never appear on subprocess argv, Azure config/SharedKey
signatures against a local HTTP stub, Azure 404 versus non-404 handling, chunked streaming
and response closing, and dual-source Azure + legacy S3 fallback behavior (enabled only on
Azure 404, disabled by default, both-missing fail-closed).
