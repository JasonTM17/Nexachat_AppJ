# Public feed

Posts default to everyone signed in to NexaChat. No follow or friendship
is required. Authors can limit a new post to mutual contacts or themselves.
The feed is plaintext. Block rules in either direction, moderation, suspended
or deleted accounts, and paused video rules still apply.
It supports text posts with optional images, comments, and per-user emoji
reactions. `docs/architecture/api-contract.md` lists the routes; the staff
moderation page lives at `admin-web/` `/feed`. The same-domain browser Social
v1 seam and canonical `/api/social/v1` mapping are documented in
[docs/architecture/social-api.md](social-api.md).

## Post audience (V80)

Both API prefixes accept legacy POST /posts as EVERYONE. Existing rows keep
this audience. For FRIENDS (mutual contacts at read time) or ONLY_ME, use
POST /posts/restricted with an explicit audience and a separate clientPostId
for each audience. Never retry that request against the legacy route. Editing
text preserves the audience. The server checks the parent post for comments,
media, reactions, searches and counts. Restricted media uses private no-store.
A permission change cannot retract copies already delivered to a device.

Apply V80 and replace all API readers first. Restricted creation defaults
off. Verify every instance serving either API and the files route enforces
V80 before setting NEXACHAT_FEED_RESTRICTED_WRITES_ENABLED=true. Enable
writers before releasing client controls. To pause creation, turn the flag
off. Once restricted rows exist, roll back only to audience-aware readers.

## Data model (V43, V80)

```mermaid
erDiagram
    users ||--o{ public_posts : authors
    users ||--o{ public_comments : authors
    users ||--o{ public_images : uploads
    public_posts ||--o{ public_comments : has
    public_posts ||--o{ public_post_reactions : has
    public_posts }o--o| public_images : references
    users ||--o{ public_post_reactions : reacts
    users ||--o{ user_blocks : blocks

    public_posts {
        uuid id PK
        uuid author_id FK
        uuid image_id FK
        varchar audience
        text body
        timestamptz created_at
        timestamptz deleted_at
        timestamptz hidden_at
    }

    public_comments {
        uuid id PK
        uuid post_id FK
        uuid author_id FK
        text body
        timestamptz created_at
        timestamptz deleted_at
        timestamptz hidden_at
    }

    public_post_reactions {
        uuid post_id FK
        uuid user_id FK
        text emoji
    }

    public_images {
        uuid id PK
        uuid owner_id FK
        text storage_key
        timestamptz bound_at
    }

    user_blocks {
        uuid blocker_id FK
        uuid blocked_id FK
        timestamptz created_at
    }
```

`reports.target_type` gained `POST` and `COMMENT` so feed content flows
through the existing abuse-report path (`POST /api/v1/reports`).

## Visibility predicate

Every read/list applies the same predicate, evaluated per viewer:

- the post belongs to the viewer, is visible to everyone, or is friends-only
  with contacts in both directions between viewer and post author.
- the row itself is live — `deleted_at IS NULL AND hidden_at IS NULL`;
- its author is not soft-deleted — `users.deleted_at IS NULL` on the joined
  author row;
- no block edge exists in either direction between the viewer and the author —
  `NOT EXISTS (SELECT 1 FROM user_blocks b WHERE (b.blocker_id = :viewer AND
  b.blocked_id = author_id) OR (b.blocker_id = author_id AND b.blocked_id =
  :viewer))`. `user_blocks` is a directed pair, so both directions are checked:
  a row disappears from the viewer whether the viewer blocked the author or the
  author blocked the viewer.

Posts and comments each carry that predicate (`POST_VISIBLE` and
`COMMENT_VISIBLE` in `FeedStore`). Comments add one more condition: the parent
post must itself be visible to the viewer, so a comment on a deleted, hidden or
blocked post is not listed and cannot be reported even when the comment row is
clean. Failing the predicate answers `POST_NOT_FOUND` /
`COMMENT_NOT_FOUND` rather than `403`, so a moderated, deleted or blocked row is
indistinguishable from a missing one. Creating comments/reactions and reading
still require the predicate, but owners can edit or delete their own live
comment and remove their own post/comment reaction after the post leaves their
audience; a removal on a target that is no longer visible returns an empty
reaction aggregate and never exposes its remaining counts.

Android and Social use the same author filter for **My posts** and keyword
search. Edit and confirmed delete shortcuts are restricted to owned posts.
In Social, tap **Like** on a post or short video to send a thumbs-up.
Tap again to undo. Choosing a different reaction replaces the previous one.
Hold the button, hover, or press Down Arrow for the full picker.
Slide and release over an emoji, or tap an option.
Tap a reaction count to read its people without changing your own reaction.
Both posts and comments accept any normalized emoji (trimmed, NFC, 1-16 code
points; V81 removed the six-emoji comment whitelist), with at most one current
reaction per user per post and per user per comment; choosing a different emoji
replaces the previous one.

`GET /api/v1/feed/posts/{postId}/reactions/{emoji}` requires a visible post and
returns a page of public author profiles in user ID order. Supply the last
page’s `nextCursor` as `cursor` to continue. Counts and profiles exclude
suspended and deleted users and blocks in either direction. Deploy the server
read route before clients that open the list.

## Lifecycle

```mermaid
flowchart TB
    U[POST /feed/images] -->|unbound image| I{bound within<br/>unbound-hours?}
    I -->|yes: imageId on POST /feed/posts| P[live post]
    I -->|no| X[retention sweep]
    P --> C[comments / reactions]
    P -->|author DELETE| D[soft-deleted]
    P -->|staff hide| H[hidden]
    H -->|staff unhide| P
    C -->|author DELETE| D
    C -->|staff hide| H
    D -->|after retention-days| X
    H -->|after retention-days| X
    P -->|crash between post delete<br/>and image delete| O[bound image,<br/>no post references it]
    O -->|after unbound-hours| X
    X -->|row + cleanup queue commit,<br/>then object removed| GONE[row + object gone]
    P & C -->|POST /reports| R[OPEN report → admin queue]
    R -->|resolve REVIEWED/DISMISSED| RD[closed]
```

- **Upload-first images** mirror message attachments: `POST /feed/images`
  stores an unbound image owned by the uploader; `POST /feed/posts` binds up to
  10 images via `imageIds` (single-image clients may send `imageId`, and
  `imageId` may accompany `imageIds` only when it equals their first element)
  and returns `images` for multi-photo carousels plus the
  primary `image` for older clients. Video posts use
  `POST /feed/videos` (or the presigned upload flow) and carry one `videoId`.
  An uploader may keep at most 20 unbound images; beyond that, uploads answer
  `RATE_LIMITED`.
  Images that no post references — never bound, or left bound by a crash
  between the post delete and the image delete — are swept after
  `nexachat.retention.jobs.public-feed.unbound-hours` (default `24`) once
  the retention sweep is enabled. The image row is deleted together with a
  durable `pending_storage_deletions` queue entry, and the stored object is
  deleted only after that transaction commits; a failed object delete stays
  queued for the next run. An already-missing object still lets the row go.
- **Soft delete** stamps `deleted_at`; **hide** stamps `hidden_at` (staff
  only, with a mandatory `reason` ≤500 chars, audit-logged).
- **Hard purge** is the opt-in `nexachat.retention.jobs.public-feed` retention
  job, **off by default** (`enabled=false`): rows soft-deleted or hidden
  longer than `retention-days` (default `30`) are removed. Enable it with
  `nexachat.retention.jobs.public-feed.enabled=true` (requires the global
  `nexachat.retention.enabled` as well); until then nothing is swept.
- **`commentCount`** on a post counts its visible comments (not deleted, not
  hidden): creating a comment raises it, the author's delete lowers it, and
  staff hide/unhide moves it — a comment that is both deleted and hidden is
  never counted twice.

## Image variants

`GET /api/social/v1/images/{id}` accepts an optional `w` query parameter from
the allowlist `320`, `480`, `640`, `960` (invalid values return validation
error; absent/blank keeps the original full-size response). JPEG/PNG images
wider than the target are resized with preserved aspect ratio (PNG alpha is
flattened onto white) and encoded as JPEG, with a strong variant ETag
(`"<id>-w<width>-v1"`), `If-None-Match` → `304`, the same audience-based cache
policy as the full-size image (public images `max-age=604800, private, immutable`;
restricted audience `no-store, private`), and a bounded in-memory LRU +
single-flight cache per JVM with a fair global render bound (2 concurrent
renders by default; 1 on Render) and heap-aware cache budgets.
Access/visibility checks run before every cache
lookup. WebP/corrupt/narrow/legacy sources transparently fall back to the
original bytes and MIME type; no derived files are written to storage. Feed
cards and gallery tiles request `?w=640`; the lightbox upgrades to the
full-size original. Full-size Range behavior is unchanged.

## Rate limits and abuse

Per-user rate limits (`RATE_LIMITED` 429 with `Retry-After`): posts 3 per
minute and 30 per day, comments 10 per minute and 200 per day, image uploads
10 per minute and 100 per day (plus the 20-unbound cap above), reactions
60 per minute. A user may hold at most one reaction on a post: re-adding the
same emoji is a no-op, while selecting a different emoji replaces the previous
one (its count is decremented / the row removed). V67 collapses legacy
multi-reaction rows to the newest one per `(post_id, user_id)` and enforces a
unique constraint on that pair. Reporting feeds the shared abuse pipeline
(20/hour per user) with OPEN-report dedupe — a second report on the same target
returns `200` with the existing row.

## Content safety scanning (V81)

After a post or comment create/edit commits, `FeedService` publishes a
`ContentSafetyEvent`; an `AFTER_COMMIT` listener enqueues nonblank text on the
bounded best-effort `ContentSafetyScanQueue` (full queue drops and counts work;
respects `nexachat.admin.alerts.enabled` and `dry-run`). The scan runs the admin
`sensitive-message` rule scanner plus the local `SafetyRagService` warning
ranker and picks one category using the reference-only policy: a qualifying
non-generic HIGH/CRITICAL rule first, otherwise a high RAG warning category.
One row per `(source_type, source_id)` is upserted in `content_safety_signals`
with the author and category only, and only when the live `public_posts` /
`public_comments` row still matches the scanned body and is not deleted or
hidden. No post or comment text is stored in the signals table.

Only `ADMIN` sees `contentSignals` on `GET /api/v1/admin/alerts`: latest 50
signals from the past seven days whose source is still visible (a comment also
requires its parent post visible), joined to the author display name and a
whitespace-collapsed ≤140-character snippet. Author delete and staff hide
remove the source signal (a hidden/deleted post also removes its comments'
signals), and recent reads exclude deleted/hidden sources. Staff unhide that
actually restores a live nonblank post or comment publishes a
`ContentSafetyEvent` inside the transaction so the after-commit listener
re-enqueues that source for a best-effort rescan (the signal removed at hide
time can be recreated; a restored live post also re-enqueues up to its newest
200 live nonblank comments, skipping hidden, deleted, and blank comments; a
no-op or blank/image-only unhide enqueues nothing).
`ADMIN`/`MODERATOR` can also queue a manual rescan with `POST
/api/v1/admin/content-safety/rescan` for an eligible `POST`, `COMMENT` or
`MESSAGE` under a durable 30/min per-actor quota (audited
`CONTENT_SAFETY_RESCAN`), and `ADMIN` can page/filter the reference-only
message signals at `GET /api/v1/admin/safety-signals` (`reference`, `category`,
`createdAt`, `expiresAt` only). Image-only/blank posts never enqueue; images
and videos are not inspected; scans may drop under load and RAG may miss scams
or flag legitimate text. Signals are advisory only: nothing is hidden or
removed automatically.

## Privacy

Everything on the feed is server-readable plaintext reachable by every
account: author display name, body, and images are public surfaces. Public
post and comment bodies may be scanned asynchronously by the server's local
rule/RAG safety pipeline and surfaced to ADMIN as reference-only signals with a
bounded public snippet. Author deletion is a soft delete - content persists for
the retention window so staff can act on reports. Report handling stores the
target body (≤500 chars) as the evidence `messageSnapshot`; the admin queue
returns reporter/author names and the target body but no phone or email.
