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
run (see release checklist §demo backup scope).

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
  [deploy-render.md](deploy-render.md)).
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
  `postgres:16-alpine@sha256:ac838714b7d794185a866e5a6b479b954e7d8a070568aa0acac6fe07c3070bf5`),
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

Negative coverage includes interrupted capture, corrupt/missing objects, non-empty targets,
traversal keys, active writers, manifest version mismatch, log redaction of secrets,
guards that database passwords never appear on subprocess argv, Azure config/SharedKey
signatures against a local HTTP stub, Azure 404 versus non-404 handling, chunked streaming
and response closing, and dual-source Azure + legacy S3 fallback behavior (enabled only on
Azure 404, disabled by default, both-missing fail-closed).
