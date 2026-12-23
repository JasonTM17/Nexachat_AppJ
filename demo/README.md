# NexaChat Local Demo Assets

This directory contains lightweight scripts and sample data for bringing up a local
Docker Compose demo stack and testing REST endpoints offline. It is intentionally
tracked in Git and validated by repository tooling; generated database dumps belong
under `demo/backups/`, which is ignored by `.gitignore`.

## Files

- [`lan-up.sh`](lan-up.sh): Detects the host LAN IP, starts `docker compose up -d db app`
  (or `db` if the app image is not built yet), waits for healthchecks, applies
  `seed.sql`, and prints the LAN HTTP/WebSocket URLs for mobile clients.
- [`seed.sql`](seed.sql): Idempotent SQL seed (`ON CONFLICT DO NOTHING`) creating
  demo accounts (`+84900000001`..`+84900000004`, excluded from IT user cleanup) for
  local manual testing only. Never use demo credentials outside local Compose.
- [`backup.sh`](backup.sh): Writes a timestamped `pg_dump` snapshot of the running
  Compose database into `demo/backups/nexachat-<timestamp>.sql`.
- [`nexachat.http`](nexachat.http): JetBrains HTTP Client / VS Code REST Client
  collection exercising auth, conversations, and messaging against
  `http://localhost:8080/api/v1`.
