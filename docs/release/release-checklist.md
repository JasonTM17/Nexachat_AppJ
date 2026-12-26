# Release Checklist

Concrete steps to cut a NexaChat release from this repository. Commands assume
the repository root; replace `<...>` placeholders with the deployment's real
values. Items marked **owner** or **credential** cannot be completed from the
repository alone.

## 0. Preconditions

- [ ] JDK 21+ (`JAVA_HOME`), Android SDK (`ANDROID_HOME`), Docker, and a
  disposable PostgreSQL 16 database are available.
- [ ] Working tree is clean (`git status --short`).
- [ ] **credential** Release signing inputs exist outside git for local signing or
  GitHub Actions secrets for automated release (`tools/release/README.md` §1).
- [ ] **credential** Production environment values are prepared:
  `DATABASE_URL`, `DATABASE_USER`, `DATABASE_PASSWORD`, `JWT_SECRET`
  (32+ bytes, not the repository development value), `STORAGE_ROOT`; optional
  FCM, summary LLM and RAG keys as decided by the owner (`.env.example`,
  `docs/operations/operations.md` §Configuration).
- [ ] **owner** Decide the semver tag (`v<MAJOR>.<MINOR>.<PATCH>`), update
  `CHANGELOG.md` and release notes (`docs/release-notes/v<MAJOR>.<MINOR>.<PATCH>.md`),
  and decide whether this release goes to Google Play. Set
  `WEB_RELEASE_VERSION` in `site/social/social-update.js` and the version in
  `server/RELEASE_VERSION` to the same version;
  `tools/site-tests/social-update.test.mjs` and
  `tools/checks/test_dockerfile_build_metadata.py` keep them aligned with the
  newest released `CHANGELOG.md` heading.

## 1. Pre-push repository gates

For approved collaborator contributions, preserve the original Git author through
GitHub **Rebase and merge** under the normal protected-branch checks. The owner
may submit reviewed collaborator commits without changing their author. The PR
check verifies each commit's GitHub account against the approved Git identity,
and rejects unapproved authors and attribution trailers. Maintenance commits
created by the owner continue to use the owner identity.

Verify release tooling:
```bash
bash tools/release/test-release-version.sh
bash tools/release/test-sign-release-url-guard.sh
```

Server gates (private disposable database; do not point at demo or production):
```bash
export IT_DB_URL='jdbc:postgresql://localhost:5433/nexachat_release'
export IT_DB_USER='nexachat'
export IT_DB_PASSWORD='<local-test-password>'
env -u FCM_ENABLED -u FCM_PROJECT_ID -u FCM_SERVICE_ACCOUNT_JSON \
  mvn -B -f server/pom.xml verify
```

Android and repository hygiene checks:
```bash
cd android && ./gradlew :app:testDirectDebugUnitTest :app:testPlayDebugUnitTest :app:lintDirectDebug :app:lintPlayDebug --no-daemon && cd ..
python tools/checks/check-markdown-links.py
python tools/checks/check-migration-history.py
python tools/checks/check-doc-source-paths.py
python site/check.py
python tools/checks/check-android-strings.py --self-test
python tools/checks/check-android-strings.py
find demo tools -name '*.sh' -type f -print0 | xargs -0 -n1 bash -n
```

Live release QA (disposable Docker stack; proves API journeys, not a device pass):
```bash
python tools/e2e/release_qa/run_release_qa.py
```

A green JVM unit test or an HTML screenshot is not a device pass. Capture
inbox, chat, settings, group detail, summary, and calls in English and
Vietnamese, light and dark, at 100% and 200% font before calling the visual
refresh verified on a phone. The launcher mark is the Note monogram. On a
phone, confirm the round and squircle masks, the API 33 themed icon, the splash
mark, and the notification icon.

## 2. Build, check and sign the Android artifact

Run this local build before tagging the release in §4. The tag triggers the
GitHub workflow that signs the APK and AAB for distribution.

```bash
# Optional: confirm the Firebase client file is present for this build
cd android
JAVA_HOME='<jdk>' ANDROID_HOME='<sdk>' ./gradlew :app:checkFirebaseConfig
cd ..

# Build a release APK, align, sign and verify it
tools/release/sign-release.sh v<MAJOR.MINOR.PATCH> -PapiBaseUrl='<https-api-base-url>'

# Prove R8 retained the reflective wire models
python tools/checks/check-release-r8-mapping.py
```

- The signer rejects a non-HTTPS `API_BASE_URL`; `--allow-http-smoke` is only
  for a local smoke build and must not be used for a distributed APK
  (`tools/release/release-url-guard.sh`).
- The signer writes `release/nexachat-vX.Y.Z.apk` and runs
  `apksigner verify --print-certs`; both outputs are gitignored.
- `tools/checks/check-release-r8-mapping.py` reads
  `android/app/build/outputs/mapping/release/mapping.txt` and `usage.txt` and
  fails on renamed/removed reflective DTOs, Room migrations or required keep
  rules.
- `versionCode = MAJOR * 1,000,000 + MINOR * 1,000 + PATCH`, capped at
  `2,100,000,000` (`tools/release/release-version.sh`). Confirm it is greater than the
  version code of the last published release.
- The tag-triggered release workflow builds a signed Play upload bundle next
  to the APK (`nexachat-vX.Y.Z.aab` + `.sha256`), verifies its signer against
  `site/.well-known/assetlinks.json` and uploads both in the signed workflow artifact.
  The local `tools/release/sign-release.sh` still produces only the APK.

## 3. Roll out the database migration and server

Flyway applies forward-only migrations bundled with the target revision on
application startup. Check the [migration sources](../../server/src/main/resources/db/migration/)
and [migration history](../architecture/api-contract.md#migration-history)
against that revision. `V21` and `V23` are reserved.
For schema changes that rebuild primary keys or indexes (such as `V48` on
`message_embeddings` and `V56` `rag_shared_text_context` on the RAG index),
verify no concurrent backfill or embedding writer is mutating the table before
booting the upgrade. Note also that `V50` (`social_settings`) seeds Web Social
and new video uploads disabled (`false`) by default. `V51` adds nullable edit
timestamps for posts and comments and a trigram index for feed searches.
The manual Render deploy in §4 boots the API from `server/Dockerfile`; Flyway
applies pending migrations on that boot. There is no separate migration command.

1. **Backup first** (destructive restore is the only rollback):
   - **Local Compose demo only:** `bash demo/backup.sh`. This script inspects `docker compose ps -q db` and
     dumps only the local container database to `demo/backups/`. It does
     **not** connect to hosted Azure Database for PostgreSQL Flexible Server and does **not** back up production
     object storage.
   - **Hosted production (Azure Database for PostgreSQL Flexible Server 18.7 + Azure Blob Storage primary, legacy
     Supabase S3):** `demo/backup.sh` must **not** be used for production
     releases. New production uploads go to the shared private Azure Blob
     container (`NEXACHAT_STORAGE_PROVIDER=azure`); the former Supabase S3
     bucket retains historical files. Production requires an explicit target
     identity verification, a hosted database snapshot/dump (e.g. Azure
     Flexible Server point-in-time restore/automated backup or `pg_dump`
     targeting the Azure PostgreSQL endpoint with `sslmode=require`), and paired object storage
     backup. `tools/backup/backup.py` supports `azure` (standard-library
     SharedKey REST GET) and, with `BACKUP_LEGACY_S3_FALLBACK=1` plus the
     legacy Supabase S3 settings, captures Azure new uploads and historical
     Supabase `avatars/`/`attachments/` keys against the same database snapshot
     (fallback only on Azure 404; see
     [backup-recovery.md](../operations/backup-recovery.md)); live capture
     needs those credentials and restore remains local-fixture only.
     Azure/Supabase-native exports remain a valid backstop. Restoring a
     database snapshot without paired object storage recovery causes dangling
     references or unrecoverable attachment loss.
2. Record the commit SHA of the current live deploy so that SHA can be
   redeployed.
3. After §4 reports `live`, check the startup log for Flyway success and no
   `ProductionJwtSecretGuard` failure. Readiness covers the database, Flyway,
   disk space and refresh replay.
4. Do not deploy an older commit against a newer schema unless the migration
   was reviewed as backward-compatible. If a migration fails, restore the
   pre-upgrade backup (`docs/operations/operations.md` §Upgrade).

## 4. Production Release Sequence

The production topology now has two API targets: the primary Azure VM
(`deploy-azure.md`) and the manual Render backup/failover service `nexachat-api`
(`deploy-render.md`). Both share Azure Database for PostgreSQL Flexible Server 18.7 and the Azure Blob container.
Push to `main` does not deploy either target; every release is triggered
manually for the exact commit SHA. Back up the database (§3) before step 4;
Flyway applies pending migrations when the first deployed instance boots.

- For the **primary Azure VM**, follow [deploy-azure.md](../operations/deploy-azure.md):
  verify `publish-container` pushed `sha-<7>`, pull and verify the
  `org.opencontainers.image.revision` label, tag the previous image for
  rollback, recreate `nexachat-app`, wait healthy with zero restarts, confirm
  the config hash is unchanged, then run health/smoke and inspect VM logs.
- The Render steps below apply to the **backup/failover** service when it is
  being kept in sync; `nexachat-api` on Render was created through the Render
  API with auto-deploy disabled and is not managed by the `render.yaml`
  Blueprint.

Follow the verified sequence:

- [ ] **1. Push** — Push the release commit to `main`:
  ```bash
  git push origin main
  ```
- [ ] **2. CI 10/10** — Verify all 10 GitHub Actions CI jobs pass green on `main`
  (`.github/workflows/ci.yml`): `server-test`, `android-test`, `repo-hygiene`,
  `site-js-test`, `firebase-rules`, `admin-web`, `secret-scan`, `desktop-test`,
  `dependency-audit` and `publish-container`.
- [ ] **3. Env diff against `render.yaml`** — Compare the production service
  environment variables against `render.yaml`. Apply each added or changed value
  (for example `JAVA_OPTS`, `NEXACHAT_MULTIPART_TEMP_DIR`) with one call per key,
  or edit that key in the Dashboard, before deploying
  (see [docs/operations/deploy-render.md](../operations/deploy-render.md)):
  ```bash
  curl -fsS -X PUT -H "Authorization: Bearer <RENDER_API_KEY>" -H "Content-Type: application/json" \
    -d '{"value": "<VALUE>"}' https://api.render.com/v1/services/<service-id>/env-vars/<KEY>
  ```
  The bulk `PUT .../env-vars` replaces every variable, so never use it for a single change.
- [ ] **4. Manual deploy of exact SHA** — Trigger a manual deploy of the exact
  commit SHA via the Render API:
  ```bash
  curl -fsS -X POST \
    -H "Authorization: Bearer <RENDER_API_KEY>" \
    -H "Content-Type: application/json" \
    -d '{"commitId": "<commit-sha>"}' \
    https://api.render.com/v1/services/<service-id>/deploys
  ```
  (or via Render Dashboard → `nexachat-api` → **Manual Deploy** → **Deploy a specific commit**).
- [ ] **5. Wait for `live`** — Wait for the deployment to finish and status to report `live`.
- [ ] **6. Liveness and health 200** — Verify endpoints respond with HTTP 200:
  ```bash
  curl -fsS https://api.nexachat.io.vn/actuator/health/liveness
  curl -fsS https://api.nexachat.io.vn/actuator/health
  curl -fsS https://api.nexachat.io.vn/actuator/health/readiness
  ```
- [ ] **7. Smoke tests** — Run [tools/ops/prod-smoke.sh](../../tools/ops/prod-smoke.sh) read-only, then with write verification:
  ```bash
  bash tools/ops/prod-smoke.sh https://api.nexachat.io.vn
  bash tools/ops/prod-smoke.sh https://api.nexachat.io.vn --write
  ```
- [ ] **8. Scan logs** — Scan Render application logs for new `WARN` or `ERROR` entries.
- [ ] **9. Tag** — Tag the release commit and push the tag (the local APK and R8
  check are §2):
  ```bash
  git tag -a v<MAJOR>.<MINOR>.<PATCH> -m 'NexaChat v<MAJOR>.<MINOR>.<PATCH>'
  git push origin v<MAJOR>.<MINOR>.<PATCH>
  ```
- [ ] **10. Unified publisher creates the GitHub Release** — Confirm both
  tag-triggered workflows, `.github/workflows/android-release.yml` and
  `.github/workflows/desktop-release.yml`, succeed on the exact tagged commit.
  From `main`, dispatch the unified publisher
  (`.github/workflows/publish-release.yml`) with the tag and both successful run
  IDs:
  ```bash
  gh workflow run publish-release.yml --ref main \
    -f tag=v<MAJOR>.<MINOR>.<PATCH> \
    -f android_run_id=<android-run-id> \
    -f desktop_run_id=<desktop-run-id>
  ```
  A dispatch from any other ref is skipped, and the publisher fails closed if
  the tag commit is not an ancestor of `main`, if either run is not a successful
  run of that workflow at the tag commit, or if the existing release is
  published rather than a draft. The `publish` job uploads the verified Android
  APK/AAB, all desktop installers and `.sha256` checksums, and publishes the
  release with notes from `docs/release-notes/v<MAJOR>.<MINOR>.<PATCH>.md`. Its
  separate `notify` job then sends the backend app-update webhook (step 14). If
  only `notify` fails transiently, re-run the failed `notify` job from the
  workflow run page; do not re-run `publish`, which refuses to modify the
  now-published release.
- [ ] **11. Verify signed files** — From the Android workflow artifact directory
  (or after downloading the release assets), run
  `sha256sum -c nexachat-vX.Y.Z.apk.sha256 nexachat-vX.Y.Z.aab.sha256 nexachat-latest.apk.sha256`.
  Use `cmp nexachat-vX.Y.Z.apk nexachat-latest.apk` to match the stable alias.
  Verify the APK with `apksigner verify --print-certs nexachat-vX.Y.Z.apk`
  and the AAB with `jarsigner -verify nexachat-vX.Y.Z.aab`. Compare both signer
  fingerprints to App Links. Confirm the APK package `com.nexachat`,
  `versionCode` and `versionName` using `aapt dump badging nexachat-vX.Y.Z.apk`.
- [ ] **12. Device publication gate** — Verify direct install on a physical
  device (`adb install -r nexachat-vX.Y.Z.apk`) or proceed through the Google Play
  Console track release.
- [ ] **13. Verify the published GitHub Release** — The unified release from step
  10 already exists and is public; do not run `gh release create` after it.
  Confirm the release is published and latest, its body matches the tag's
  release notes, and the asset set contains the Android files
  (`nexachat-vX.Y.Z.apk`, `nexachat-vX.Y.Z.aab`, `nexachat-latest.apk` and their
  `.sha256` files), every desktop installer (`.dmg`, `.zip`, `.exe`, `.AppImage`)
  and each installer `.sha256`:
  ```bash
  gh release view vX.Y.Z --json isDraft,isLatest,tagName,targetCommitish,assets \
    --jq '{isDraft,isLatest,tagName,targetCommitish,assets:[.assets[].name]}'
  mkdir -p release-verify && gh release download vX.Y.Z -D release-verify
  (cd release-verify && sha256sum -c *.sha256)
  ```
  See [android-release.md](android-release.md) for the Android-specific checks.
- [ ] **14. Verify the backend update metadata webhook** — The `notify` job in
  `.github/workflows/publish-release.yml` sends an HMAC-SHA256 signed
  `POST /api/v1/internal/app-update/publish` so `GET /api/social/v1/config`
  serves the new `appUpdate.latestVersionCode` without restarting the server or
  editing environment variables. The automatic path requires:
  - GitHub Actions secrets `APP_UPDATE_WEBHOOK_URL` (for example
    `https://api.nexachat.io.vn/api/v1/internal/app-update/publish`) and
    `APP_UPDATE_WEBHOOK_SECRET` (a long random shared secret);
  - the same secret in the production API service's
    `NEXACHAT_APP_UPDATE_WEBHOOK_SECRET` environment variable (keep the Azure
    primary and Render backup in sync). The endpoint answers `503
    WEBHOOK_NOT_CONFIGURED` while it is blank, and `401` when the signature is
    wrong or `X-NexaChat-Timestamp` is outside
    `NEXACHAT_APP_UPDATE_WEBHOOK_MAX_CLOCK_SKEW_SECONDS` (default 300 s);
    `NEXACHAT_APP_UPDATE_WEBHOOK_ALLOWED_APK_PREFIX` defaults to
    `https://github.com/JasonTM17/Nexachat_AppJ/releases/download/`.
  Check the `notify` job log for `App-update webhook delivered HTTP 200` (or
  `HTTP 409` when the server is already on the same/newer version) and confirm
  `GET /api/social/v1/config` returns the new `appUpdate.latestVersionCode`;
  older Android builds use it for their update prompt, and Web/Desktop clients
  use it for the official-download-page notice.

  **Manual fallback only** — if the webhook secrets are not configured yet or
  the backend stays unavailable after re-running `notify`, run the same script
  from `main` with the shared secret only in the environment:
  ```bash
  APP_UPDATE_WEBHOOK_SECRET='<secret>' python tools/release/notify_app_update_webhook.py \
    --url 'https://api.nexachat.io.vn/api/v1/internal/app-update/publish' \
    --tag v<MAJOR>.<MINOR>.<PATCH> \
    --repo JasonTM17/Nexachat_AppJ \
    --sha256-file release-verify/nexachat-v<MAJOR>.<MINOR>.<PATCH>.apk.sha256 \
    --notes-file docs/release-notes/v<MAJOR>.<MINOR>.<PATCH>.md
  ```
  Only when the webhook cannot be used at all, fall back to editing the
  production service environment and redeploying: `NEXACHAT_APP_UPDATE_ENABLED=true`,
  `NEXACHAT_APP_UPDATE_LATEST_VERSION_CODE`/`_LATEST_VERSION_NAME`,
  `NEXACHAT_APP_UPDATE_RELEASED_AT` (UTC ISO-8601),
  `NEXACHAT_APP_UPDATE_APK_URL`/`_SHA256`, and
  `NEXACHAT_APP_UPDATE_RELEASE_NOTES`. Keep
  `NEXACHAT_APP_UPDATE_MIN_SUPPORTED_VERSION_CODE` and
  `NEXACHAT_APP_UPDATE_GRACE_PERIOD_DAYS` at their reviewed values.
  Webhook-persisted live metadata wins over these env values when its version
  code is equal or newer. See
  [operations.md §Android app-update metadata and release webhook](../operations/operations.md#android-app-update-metadata-and-release-webhook).

## 5. Server image

CI's `publish-container` job pushes the image
(`ghcr.io/<owner>/<repo>/nexachat-server:latest` and `:sha-<7>`) after the
other CI jobs pass on a push to `main` (`.github/workflows/ci.yml`). The
primary Azure VM pulls the immutable `sha-<7>` tag and verifies its revision
label ([deploy-azure.md](../operations/deploy-azure.md)); never deploy
`:latest`. Render builds from `server/Dockerfile` for the backup.

## 6. Rollback

- **Server**: On the primary Azure VM, retag the saved previous image and
  recreate `nexachat-app` ([deploy-azure.md](../operations/deploy-azure.md));
  on the Render backup, redeploy the previous deploy's commit SHA via the
  Render API or Dashboard. Restore previous environment variable values if any
  were changed, one env-var call per key. The bulk
  `PUT .../env-vars` replaces every variable, so never use it for a single change.
  Once an APK that signs in with `{identifier, password}` is published, do not
  roll the server back past the first release that accepts `identifier`: email
  sign-in from that APK would fail with `400`. Phone sign-in keeps working.
- **Database**: Migrations are strictly forward-only (`validate-on-migrate: true`).
  Do not attempt a reverse Flyway migration. If a rolled-back commit cannot run
  on the migrated schema, deploy a forward fix commit. Hosted Azure Database for PostgreSQL Flexible Server backups
  must be paired with object storage backups for both Azure Blob Storage (new
  uploads) and the legacy Supabase S3 bucket (historical files) to preserve
  attachment consistency; `tools/backup/backup.py` with
  `NEXACHAT_STORAGE_PROVIDER=azure` and `BACKUP_LEGACY_S3_FALLBACK=1` captures
  both stores against one database snapshot (see
  [backup-recovery.md](../operations/backup-recovery.md)).
- **Android**: Google Play cannot unpublish a version; release a higher
  `versionCode` with the fix. Direct-install users can reinstall the previous APK.
- **Site**: Redeploy the previous Vercel deployment if static web assets changed.

## 7. Close out

- [ ] Confirm the §4 release tag is pushed
  (`git tag -a vX.Y.Z -m 'NexaChat vX.Y.Z'`). CI does not create tags.
- [ ] Publish release notes from `CHANGELOG.md` (factual, no internal plan
  labels).
- [ ] **owner** Upload the APK/AAB to Play, complete the Data safety and
  content-rating forms, and append the Play App Signing SHA-256 to
  `site/.well-known/assetlinks.json` when it differs from the upload key.
- [ ] **credential** Deploy the updated site (Vercel) and confirm
  `/.well-known/assetlinks.json` returns `200 application/json`.
- [ ] **owner** Decide whether retention jobs, external summary LLM, RAG
  embeddings or FCM are enabled in this environment; they are off or local by
  default. Note: data retention cleanup requires three explicit settings:
  (1) global toggle `NEXACHAT_RETENTION_ENABLED=true`, (2) disabling dry-run
  `NEXACHAT_RETENTION_DRY_RUN=false` (defaults to `true`, which counts candidates
  without deleting), and (3) per-job toggles `NEXACHAT_RETENTION_<JOB>_ENABLED=true`
  (`nexachat.retention` in `server/src/main/resources/application.yml`; see
  [operations.md §Data retention and cleanup](../operations/operations.md#data-retention-and-cleanup)).
- [ ] Record the deployed commit SHA, APK/AAB checksum, migration version and
  smoke results in the release notes or deployment log.

## Steps that need credentials or owner decisions

| Step | Why |
|---|---|
| Android signing keystore and `signing.properties` | Secret; never committed (`tools/release/README.md`). |
| Production `DATABASE_*`, `JWT_SECRET`, `STORAGE_ROOT` | Secret/environment-specific. |
| FCM service account and `google-services.json` | External Firebase project; not in repository. |
| Summary LLM / RAG embedding API keys | Optional paid providers; disabled by default. |
| Play Console upload, App Signing fingerprint, data-safety form | Store account and legal/product decisions. |
| `APP_UPDATE_WEBHOOK_URL` / `APP_UPDATE_WEBHOOK_SECRET` Actions secrets and `NEXACHAT_APP_UPDATE_WEBHOOK_SECRET` service env | Shared release-webhook secret; optional (the `notify` job logs a notice and skips when unset, then use the step 14 fallback). |
| Vercel production deploy and DNS | Deployment account; see `docs/operations/domain-and-app-links.md`. |
| Semver tag, release notes, enable/disable feature flags | Product decision. |
