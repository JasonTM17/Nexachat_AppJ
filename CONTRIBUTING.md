# Contributing to NexaChat

The NexaChat monorepo contains a Spring Boot 4 server
(`server/`) and a Java 21 LTS Android app (`android/`). This document covers
environment setup, running and testing the project, and contribution standards.
For supported versions and private vulnerability reporting, see
[SECURITY.md](SECURITY.md).

## Prerequisites

| Tool | Version | Notes |
|---|---|---|
| JDK | 21 LTS (target) | `server/pom.xml` → `java.version=21`; Gradle `compileOptions` Java 21 (`VERSION_21`); CI uses Temurin 21. Use JDK 21 for the supported build configuration. |
| Maven | 3.9+ | Verified: Apache Maven 3.9.12. There is **no** `server/mvnw` wrapper — use the system `mvn`. |
| Android SDK | compileSdk 37, targetSdk 36, minSdk 26 | `ANDROID_HOME` / `ANDROID_SDK_ROOT` set; `android/local.properties` carries `sdk.dir` (gitignored). |
| Gradle | 9.9.4 wrapper | `android/gradlew` (wrapper jar committed). AGP 9.5.3, Java 21 LTS, Hilt 2.61 (`annotationProcessor`), Room 2.8.5 (`room-rxjava3`), RxJava 3.1.12 (see `android/gradle/libs.versions.toml`). |
| Android Studio | current stable | Must support AGP 9.5.3 (older releases are too old). |
| Docker Desktop | recent | Verified: Docker Compose v5.6.0. PostgreSQL 16 runs on host port 5433. |
| Python | 3.x | Used by `tools/checks/check-markdown-links.py` and E2E test utilities. |
| `adb` | Android SDK platform-tools | For installing the app on a device/emulator. |

## Clone and run

```bash
git clone <repository-url> nexachat
cd nexachat

# Configure local database credentials and JWT secret from the placeholder template.
cp .env.example .env
# Edit .env and replace the local-only password and JWT secret placeholders.

# 1. Backend + database (first run builds the image, a few minutes)
docker compose up -d db app
curl http://localhost:8080/actuator/health      # {"status":"UP"}

# 2. Seed demo accounts (optional; re-runnable)
docker exec -i $(docker compose ps -q db) psql -U nexachat -d nexachat < demo/seed.sql

# 3. Android app
cd android
./gradlew assembleDebug
adb install app/build/outputs/apk/debug/app-debug.apk
```

`demo/lan-up.sh` (Git Bash on Windows, or Bash on macOS/Linux) performs steps
1–2, detects the LAN IP, and prints the URLs and demo accounts. See
[docs/operations/operations.md](docs/operations/operations.md) for deployment and runtime configuration details.

To point a physical device at the backend, add one line to
`android/local.properties` and rebuild (debug builds allow cleartext):

```properties
API_BASE_URL=http://<LAN-IP>:8080
```

## Running the tests

```bash
# Server: unit + PostgreSQL integration tests (*IT via failsafe)
cd server && mvn -B verify

# Android: JVM unit tests + lint for both distribution flavors
cd android && ./gradlew :app:testDirectDebugUnitTest :app:testPlayDebugUnitTest :app:lintDirectDebug :app:lintPlayDebug
```

Integration tests (`*IT`) need a real PostgreSQL. Locally they default to the
compose database on `localhost:5433`; CI sets `IT_DB_URL` / `IT_DB_USER` /
`IT_DB_PASSWORD` for its service container (see `.github/workflows/ci.yml`).

Instrumented migration test (requires an emulator/device, not run in CI):

```bash
cd android
./gradlew :app:connectedDirectDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.nexachat.core.database.RoomMigrationTest
```

## Project layout

```text
server/src/main/java/com/nexachat/
  auth/ user/ contact/ conversation/ message/ attachment/ presence/ call/ summary/ notification/ observability/ ops/ rag/ reminder/ poll/ label/ invite/ archive/ e2ee/ firebase/ google/ mail/ recovery/ retention/ ws/ common/ config/
android/app/src/main/java/com/nexachat/
  call/                        Java call core/media/service/UI
  core/{auth,common,crypto,database,media,network,realtime,storage,ui}/
  data/                       repositories (Room write-through, outbox, resync)
  di/                         Hilt modules (`annotationProcessor`)
  feature/{auth,chat,contacts,group,inbox,archive,ask,invite,label,poll,reminder,groupboard,media,profile,splash,summary,encryption,ui}/
  summary/                    Java summary ViewModel + repository layer
server/src/main/resources/db/migration/   Flyway V1–V103 (V21/V23 reserved)
android/gradle/libs.versions.toml         dependency version catalog
docs/                                     architecture · operations · release · quality · archive (see docs/README.md)
demo/                                     seed.sql + LAN bootstrap scripts
tools/                                    release signing, link checks, E2E and summary evaluation scripts
```

## Branching and commits

- Branch from `main` as `<type>/<slug>` — type is `feat`/`feature`, `fix`,
  `perf`, `refactor`, `docs`, `test`, `chore` or `release`, and the slug is a
  kebab-case description of the work (for example `fix/android-reconnect-delta-sync`
  or `feat/paired-backup-restore`). The default branch is `main` (`origin/HEAD`);
  CI also accepts pushes to `develop` when that branch exists.
- Use [Conventional Commits](https://www.conventionalcommits.org): `feat`,
  `fix`, `docs`, `chore`, `ci`, optionally with a scope — e.g.
  `feat(server/auth): …`, `fix(app/chat): …`.
- One concern per commit; keep the diff reviewable.
- Applied Flyway migrations are immutable: never edit a `V*.sql` file that has
  been merged. Ship schema changes as a new forward migration — `repo-hygiene`
  enforces this in CI (`tools/checks/check-migrations-immutable.py`).
- Maintainer commits use the repository owner identity. A reviewed commit
  from an approved collaborator keeps its original author and is merged using
  GitHub **Rebase and merge**. CI checks GitHub's account association for
  each commit in the PR. Do **not** add `Co-authored-by`, `Generated with`,
  or any AI-tool attribution trailers.

## Pull requests

- Target `main`; require at least one cross-review and green required checks:
  `server-test`, `repo-hygiene`, `site-js-test`, `firebase-rules`, `secret-scan`,
  `android-test`, `admin-web` (see `.github/workflows/ci.yml`). CI also runs
  `desktop-test` and `dependency-audit`; add both to the branch-protection
  required status checks in repository settings so they gate merges.
- Fill in `.github/pull_request_template.md`.
- Checklist:
  - [ ] Tests run and green (`mvn -B verify`, `./gradlew :app:testDirectDebugUnitTest :app:testPlayDebugUnitTest :app:lintDirectDebug :app:lintPlayDebug`).
  - [ ] New user-facing strings have matching EN/VI resource names in paired files under `values/` and `values-vi/` (`strings.xml`, `strings_call.xml`, `strings_summary.xml`).
  - [ ] No secrets, keystores, `.env*`, `local.properties`, `release/` or `server/data` in the diff.
  - [ ] Documentation updated when behaviour or contracts change (`docs/`).

## Code style

- Java: 4-space indent; keep lines within 140 characters (current max 135).
- XML/YAML/JSON/TOML: 2-space indent. Shell: 2-space; PowerShell/Python: 4-space.
- Repository stores LF for text (`.gitattributes`); do not commit CRLF text files.
- No formatter plugin (spotless/Checkstyle) is configured; match
  the surrounding code style instead of reformatting whole files.

## Never commit

`release/` (keystore, signing properties, built APKs), `.env*`, `*.keystore`,
`*.jks`, `keystore.properties`, `signing.properties`, `local.properties`,
`google-services.json`, `server/data/`, `server/uploads/`, `demo/backups/`,
build outputs (`build/`, `target/`, `.gradle/`), `docs/evidence/`,
and the `.agentkit/`, `.agents/`, `.claude/`, `.codex/`, `.devin/`, `plans/`
workspace directories. `.gitignore` and the CI secret scan enforce most of this.
