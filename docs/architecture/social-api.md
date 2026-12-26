# Social web API v1

NexaChat Social v1 is a same-domain browser client for the existing public
feed. It is **not** a separate identity system, federation protocol, browser
chat product, or end-to-end-encrypted surface. The user signs in with the same
NexaChat password account (phone number or verified email) and the resulting
posts are visible to NexaChat accounts as server-readable plaintext.

The browser UI and proxy contract are configured in the repository, but the
production same-domain route is **not proven live until an authorized backend
and Vercel deployment rolls it out**. Do not treat examples here as evidence
that production is currently serving them.

## Signed-in privacy controls

Settings → Privacy and notifications reads `GET /api/social/v1/account/settings`.
Only changed boolean fields from `showPresence`, `showSeen`, `socialNotifications`
and `streakReminders` are sent to `PATCH` on that route. `socialNotifications`
opts the account into pointer-only `SOCIAL_ACTIVITY` FCM pushes for reactions,
comments, note replies, follows and contact-added notices; `FRIEND_REQUEST`
and `FRIEND_ACCEPTED` pushes are always dispatched (subject to a registered
device token and OS notification permission) so a pending friend request or
acceptance is never silent. Mobile push preferences do not grant OS
notification permission. Signed-in clients subscribed to STOMP
`/user/queue/activity` also receive `ACTIVITY_CREATED` envelopes for the
recipient's own activity with payload
`{id, kind, actorId, actorName, actorAvatarUrl?, targetId, createdAt}`
(`conversationId` is null; see
[`docs/architecture/websocket-protocol.md`](websocket-protocol.md#4-destinations)).
The external AI control in Ask updates `aiSummaryConsent` separately.

In an eligible chat, Ask → My messages in this chat reads
`/api/social/v1/chat/conversations/{id}/ai-opt-out` with `GET`. Explicit
exclusion uses `PUT` and clearing the exclusion uses `DELETE`. Each response
must confirm the same conversation and the caller's `aiOptOut` state.
This choice never submits a question or changes account consent.

Run `python tools/site-tests/privacy_browser.py` with Playwright and Chrome
for intercepted browser checks, including retry and draft preservation.

## Canonical and legacy path map

The Spring `FeedController` exposes the same controller, service, security,
validation, rate-limit, moderation and block behavior under two class-level
prefixes:

| Canonical social path | Legacy feed path | Notes |
| --- | --- | --- |
| `/api/social/v1/posts` | `/api/v1/feed/posts` | GET newest-first keyset page (`?limit=&cursor=&authorId=&q=&media=&following=true`); POST create |
| `/api/social/v1/posts/restricted` | `/api/v1/feed/posts/restricted` | POST with explicit FRIENDS or ONLY_ME, subject to the [V80 rollout gate](public-feed.md#post-audience-v80) |
| `/api/social/v1/posts/{postId}` | `/api/v1/feed/posts/{postId}` | GET visible post; author PATCH edit; author DELETE |
| `/api/social/v1/authors/{authorId}` | `/api/v1/feed/authors/{authorId}` | GET block-aware author profile (`userId, displayName, avatarUrl, bio, postCount, followerCount, followingCount, following, followedBy, friendshipStatus`) |
| `/api/social/v1/authors/{authorId}/follow` | `/api/v1/feed/authors/{authorId}/follow` | PUT follow · DELETE unfollow (`FollowStatusResponse`) |
| `/api/social/v1/authors/{authorId}/followers` | `/api/v1/feed/authors/{authorId}/followers` | GET keyset-paged followers (`FollowListResponse`) |
| `/api/social/v1/authors/{authorId}/following` | `/api/v1/feed/authors/{authorId}/following` | GET keyset-paged followed users (`FollowListResponse`) |
| `/api/social/v1/posts/{postId}/comments` | `/api/v1/feed/posts/{postId}/comments` | GET oldest-first page; POST create |
| `/api/social/v1/comments/{commentId}` | `/api/v1/feed/comments/{commentId}` | author PATCH edit; author DELETE |
| `/api/social/v1/posts/{postId}/reactions/{emoji}` | `/api/v1/feed/posts/{postId}/reactions/{emoji}` | GET visible profiles for this emoji (limit, cursor) · PUT/DELETE idempotent reaction |
| `/api/social/v1/images` | `/api/v1/feed/images` | authenticated single-part multipart upload |
| `/api/social/v1/images/{imageId}` | `/api/v1/feed/images/{imageId}` | authorized image bytes |
| `/api/social/v1/videos` | `/api/v1/feed/videos` | authenticated single-part multipart upload |
| `/api/social/v1/videos/{videoId}` | `/api/v1/feed/videos/{videoId}` | authorized video bytes (`Accept-Ranges: bytes`, HTTP `Range` 206/416) |

The response contract is intentionally unchanged. In particular, a post's
legacy `image.url` value remains `/api/v1/feed/images/{imageId}` even when the
post was read through the canonical social prefix. The web client accepts only
that exact legacy UUID path or the equivalent canonical `/api/social/v1/images/{uuid}`
path, converts it to the same-origin canonical `/images/{uuid}` request, and
never treats user content as a URL.

The same-origin Vercel proxy additionally maps session, report, and file-streaming
shortcuts; these are proxy mappings, not extra Spring controller prefixes:

| Browser same-origin path | Backend path |
| --- | --- |
| `/api/social/v1/session/login` | `/api/social/v1/session/login` |
| `/api/social/v1/session/refresh` | `/api/social/v1/session/refresh` |
| `/api/social/v1/session/restore` | `/api/social/v1/session/restore` |
| `/api/social/v1/session/logout` | `/api/social/v1/session/logout` |
| `/api/social/v1/reports` | `/api/v1/reports` |
| `/api/social/v1/config` | `/api/social/v1/config` |
| `/api/social/v1/authors/:path*` | `/api/social/v1/authors/:path*` |
| `/api/social/v1/notes` | `/api/social/v1/notes` |
| `/api/social/v1/notes/:path*` | `/api/social/v1/notes/:path*` |
| `/api/social/v1/chat/conversations` | `/api/v1/conversations` |
| `/api/social/v1/chat/conversations/:path*` | `/api/v1/conversations/:path*` |
| `/api/social/v1/chat/messages/:path*` | `/api/v1/messages/:path*` |
| `/api/social/v1/chat/sync` | `/api/v1/sync` |
| `/api/social/v1/chat/attachments` | `/api/v1/attachments` |
| `/api/social/v1/chat/attachments/:path*` | `/api/v1/attachments/:path*` |
| `/api/social/v1/chat/users/search` | `/api/v1/users/search` |
| `/api/social/v1/chat/users/:id/block` | `/api/v1/users/:id/block` |
| `/api/social/v1/chat/friends/:path*` | `/api/v1/friends/:path*` including the authenticated active friends snapshot |
| `/api/social/v1/chat/contacts` | `/api/v1/contacts` |
| `/api/social/v1/chat/maps/:path*` | `/api/v1/maps/:path*` |
| `/api/social/v1/presence/active-conversation` | `/api/v1/presence/active-conversation` |
| `/api/social/v1/activity` | `/api/social/v1/activity` |
| `/api/social/v1/activity/:path*` | `/api/social/v1/activity/:path*` |
| `/api/v1/files/:path*` | `/api/v1/files/:path*` |

The signed-in home view reads `GET /api/social/v1/chat/friends/active` on entry, on
return to the foreground, after friend actions and on the 30-second activity tick.
The snapshot includes `incomingCount` and two disjoint arrays, `online` and
`offline`, based on connections to the current server. Both lists share the
same limit of 500 eligible mutual friends, ordered by display name then ID.
Friends hiding presence, blocked in either direction, suspended or deleted are
excluded from both. A single name search filters both groups. Each group has
its own “Show more” action, and selecting a friend opens a direct conversation.
Older servers that omit `offline` show an unavailable state for that group.
The browser never infers offline status from the full friends list.
A missing snapshot shows a retry state. Leaving the feed or switching accounts
discards the old list and invalidates pending responses. Desktop shortcuts open
the existing profile, posts, messages, friends, requests and suggestions views.
On narrow screens contacts scroll horizontally above the posts.


The browser Messenger view also connects over STOMP 1.2 WebSocket to `wss://api.nexachat.io.vn/ws` using the in-memory `Authorization: Bearer <accessToken>` STOMP `CONNECT` frame header (never a URL query parameter), backed by REST delta sync (`POST /api/social/v1/chat/sync`) and inbox reads. Conversations with end-to-end encryption (`e2eeEnabled: true`) display a clear lock notice directing the user to Android because device identity keys stay on-device.

The proxy deliberately does **not** expose a catch-all
`/api/social/v1/:path*` or `/api/v1/:path*` rewrite. It is limited to the public
config route, those auth/report/file/chat/maps/presence routes, and the posts,
comments, authors, images, videos, activity and [Notes](notes.md) subtrees. Browser requests use
`credentials: 'omit'`, `cache: 'no-store'`, `redirect: 'error'`, relative
same-origin URLs, and an explicit bearer only on authenticated calls. The
proxy adds `Cache-Control: private, no-store` plus CDN no-store headers to both
`/api/social/v1/(.*)` and `/api/v1/files/(.*)` (matching the backend's explicit
`Cache-Control: no-store, private` on `/api/v1/files/**`) so personalized
canonical responses — especially images, videos, avatars, and attachments that
may become invisible after a block or moderation action — are not stored by
browser or CDN caches. The direct Spring image endpoint still has its legacy
private cache behavior for existing clients; canonical browser traffic is
protected at the same-origin proxy boundary.

## Runtime feature controls and live announcements

V50 adds one singleton settings row with two independent runtime switches.
Both switches ship **disabled**: `webEnabled` controls the browser-facing
canonical surface, and `videoUploadsEnabled` controls only new video upload and
bind mutations. `GET /api/social/v1/config` is the anonymous bootstrap read;
it answers `{webEnabled, videoUploadsEnabled, shortVideosVisible, announcement,
googleWebClientId, mapsEnabled, appUpdate}` where `announcement` is `null` or
the published bilingual plain-text copy, `googleWebClientId` is `null` unless
web Social, Google sign-in and `NEXACHAT_GOOGLE_WEB_SIGNIN_ENABLED` are all on
with a configured client ID, `mapsEnabled` is true only when web Social and
maps are enabled, and `appUpdate` is `null` or the public update metadata
(`{latestVersionCode, latestVersionName, minSupportedVersionCode, releasedAt,
gracePeriodDays, apkUrl, sha256, releaseNotes}`). Android consumes it for the
self-update gate; Web Social and the Electron desktop wrapper read only
`latestVersionCode`/`latestVersionName` to show an advisory notice whose action
targets the fixed official download page, not the server-provided `apkUrl`. It
never carries credentials, draft copy, revisions, staff identity, or audit
detail, and is `no-store` end to end. When `webEnabled` is false the public
projection also reports `videoUploadsEnabled: false`, `shortVideosVisible:
false` and `googleWebClientId: null`. The browser treats a malformed or
unreachable config as unavailable — fail closed, with the sign-in form and
feed hidden — and rechecks when the page becomes visible again. Malformed or
absent update metadata is ignored without failing the rest of the bootstrap.

Enforcement is server-side on new requests:

- With the web switch off, every `/api/social/v1/**` route except `/config`
  returns `403 SOCIAL_FEATURE_DISABLED`. The legacy `/api/v1/feed/**` alias
  used by Android and other existing clients is deliberately unaffected, as
  are account, chat, logout and report handling outside this web surface.
- With the video switch off, `POST /videos` and post creation carrying
  `videoId` return `403 SOCIAL_FEATURE_DISABLED` on **both** the canonical and
  legacy aliases. Existing bound videos remain readable under the normal feed
  visibility rules; the switch is admission control for new videos, not a
  deletion or read gate.
- `shortVideosVisible` starts enabled in V55 and gates short clip reads on both
  aliases. While paused, new requests cannot list clips or open the clip post,
  comments, bound video bytes, or a byte range. Text posts, videos outside the
  short-clip definition and any stream already admitted can continue. The web
  viewer closes when it receives the paused config. Upload permission and
  audited staff preview of a reported video are independent of this setting.
- Staff moderation is unchanged in either state, including the hidden/unhidden
  queue states and the audited click-to-load preview of a reported video.
  Work already admitted before a flag flip may finish; new requests use the
  committed state.

The live announcement CMS is ADMIN-only. It keeps an editable draft separate
from the published snapshot: saving a draft never changes the live copy,
publishing copies the current draft into the snapshot, and taking the
announcement down clears only the published snapshot while leaving the draft
intact. Every mutation carries the `expectedRevision` the administrator
loaded. A stale revision returns `409 SOCIAL_SETTINGS_CONFLICT` with no state
change, no publish side effect, and no success audit row. Successful mutations
increment the revision and write their audit row in the same transaction:
`SOCIAL_FLAGS_UPDATE`, `SOCIAL_CMS_DRAFT_SAVE`, `SOCIAL_CMS_PUBLISH`, or
`SOCIAL_CMS_UNPUBLISH`; audit detail does not include draft copy or
credentials.

Rollout order matters because the additive migration is safe before either
surface is open: deploy backend and static artifacts with both flags off,
smoke the disabled/unavailable states and the admin console, enable web
Social only after the same-origin smoke passes, and enable video separately
after staff moderation and storage checks. Fast rollback is a flag change or
announcement takedown, not deletion of the settings row. Rolling the
application binary back to a build without V50 is not a clean downgrade once
the migration has run: Flyway validate-on-migrate refuses the unknown applied
version, so a binary rollback requires a forward-fix release instead.

## Methods and examples

All examples are relative to `https://nexachat.io.vn` once the authorized
deployment exists. JSON authenticated requests carry
`Authorization: Bearer <accessToken>`; credentials and tokens are never placed
in the URL.

### Sign in, refresh, sign out

```sh
curl -X POST https://nexachat.io.vn/api/social/v1/session/login \
  -H 'Content-Type: application/json' \
  -d '{"identifier":"user@example.com","password":"<password>"}'
```

`identifier` may be a phone number or verified email. The response is the
existing `AuthResponse`: user display identity, `accessToken`,
`accessTokenExpiresIn`, `refreshToken`, and client policy fields, paired with an
`HttpOnly; SameSite=Strict; Path=/api/social/v1/session` refresh cookie (`nexachat_social_rt`)
so full-page navigation or reload can silently restore the session via
`POST /api/social/v1/session/restore` (`X-NexaChat-Social-Client: web`, returning
`204 No Content` when absent). Access tokens live in module memory only, never in
web storage or `document.cookie`.

```sh
curl -X POST https://nexachat.io.vn/api/social/v1/session/refresh \
  -H 'Content-Type: application/json' \
  -H 'Idempotency-Key: <uuid>' \
  -d '{"refreshToken":"<refresh-token>"}'
```

The browser uses one in-flight refresh, a refresh idempotency key, and replays
a request once after a 401. Sign-in, restore, refresh and sign-out share a Web
Lock so cookie changes are applied in request order. Concurrent or delayed 401s
compare the captured access token before refreshing again. If refresh
transport/response outcome is uncertain, the client fails closed and requires
sign-in rather than retrying a potentially rotated refresh token under a new
idempotency key; a second 401 on
the replayed resource also expires the local session instead of looping.

```sh
curl -X POST https://nexachat.io.vn/api/social/v1/session/logout \
  -H "Authorization: Bearer <access-token>" \
  -H 'Content-Type: application/json' \
  -d '{"refreshToken":"<refresh-token>"}'
```

Browser logout clears local session state immediately and does not refresh the
access token first. The server confirms logout only after matching the presented
refresh lineage to the authenticated account. It clears the browser cookie if
that cookie supplied the revoked token. If the request presents a different
cookie alongside an owned token in the body, the server leaves that cookie intact.
For a legacy browser request with an expired bearer, the server may clear the
cookie while returning 401. When revocation is unconfirmed, the UI reports
local sign-out and the lack of server confirmation.

#### Protected browser sessions

`NEXACHAT_SOCIAL_PROTECTED_COOKIE_ISSUANCE` defaults to `true`. The HTTPS site requests protected sessions. When enabled,
fresh login, registration or Google sign-in can opt in over HTTPS with both
`X-NexaChat-Social-Client: web` and `X-NexaChat-Social-Session: protected`.
Successful protected authentication omits `refreshToken` from JSON and sets
`__Secure-nexachat_social_rt_v2` with `Secure`, `HttpOnly`, `SameSite=Strict`,
`Path=/api/social/v1/session` and no `Domain`. The response expires the legacy
cookie separately. A fresh legacy sign-in replaces any protected cookie.

Refresh, restore and logout select the protected session from its cookie and
continue to require HTTPS and the web client marker. The issuance header and
switch apply to fresh authentication only. An already issued protected cookie
keeps its mode when those requests omit the issuance header or new issuance is
disabled. The cookie binds the refresh credential to a per-sign-in proof.
Protected responses carry the proof in `X-NexaChat-Social-Logout-Proof` and omit
the refresh credential from JSON, including when returning a rotation again.
The browser holds the proof in memory and presents it on protected refresh and
logout. Refresh preserves the proof, and a fresh sign-in issues a different one.
A tab cannot continue a protected request when its stored proof no longer matches.

Restore establishes a new tab's session from the current cookie. If the cookie
is invalid, refresh or restore expires both cookie names without using a legacy
cookie. The protected routes reject duplicate cookies and body credentials.
Logout can revoke the matching refresh lineage after the access token expires.
The proof and live cookie are both required for that action, which never issues
a token or grants access. A failed proof leaves the cookie intact. A successful
logout expires both cookie names and advances the account's access-token cutoff
once. Other refresh lineages remain valid.

Legacy and Android clients keep their existing refresh contract. Before enabling
issuance, verify the compatible web client against the HTTPS proxy and verify that
both `Set-Cookie` fields reach the browser independently. Existing legacy sessions
remain legacy until a fresh authentication. Rollback disables issuance and keeps
support for issued protected cookies and their verification key until those
sessions expire or end. Before opt-in, verify the deployed HTTPS proxy's handling
of both `Set-Cookie` fields and the proof header.

### Posts

```sh
curl 'https://nexachat.io.vn/api/social/v1/posts?limit=20&cursor=<opaque-cursor>&authorId=<uuid>&q=hello' \
  -H "Authorization: Bearer <access-token>"
```

Returns `{ "items": [PostResponse], "nextCursor": string|null }`, newest first.
`nextCursor` is opaque and must be URL-encoded by clients. `authorId` filters to
a single author's live posts (returning an empty page if the author is missing,
deleted, or blocked); `q` (trimmed, up to 64 chars, no NUL) filters `body`
case- and accent-insensitively. Each `PostResponse` includes `editedAt`
(`Instant | null`).

```sh
curl -X POST https://nexachat.io.vn/api/social/v1/posts \
  -H "Authorization: Bearer <access-token>" \
  -H 'Content-Type: application/json' \
  -d '{"body":"hello","clientPostId":"<uuid>"}'

curl -X PATCH https://nexachat.io.vn/api/social/v1/posts/<post-id> \
  -H "Authorization: Bearer <access-token>" \
  -H 'Content-Type: application/json' \
  -d '{"body":"updated hello"}'

curl https://nexachat.io.vn/api/social/v1/authors/<author-id> \
  -H "Authorization: Bearer <access-token>"
```

`clientPostId` is the durable create key. The first successful create returns
`201`; replaying the same key returns `200` with the same stored row (or `404`
without consuming quota if that row was deleted or hidden). The browser
generates one UUID per post draft and keeps it when the user retries an
identical draft after an uncertain network failure; it does not auto-retry
server errors. `PATCH /posts/{postId}` updates the author's own visible post
body (non-blank, ≤1000 chars) and stamps `editedAt`. `GET /authors/{authorId}`
returns `{ userId, displayName, avatarUrl, bio, postCount, followerCount, followingCount, following, followedBy, friendshipStatus }` or `404 USER_NOT_FOUND`
when missing, deleted, or blocked in either direction. `PUT /authors/{authorId}/follow` and `DELETE /authors/{authorId}/follow` update the follow edge idempotently and return `{ following, followerCount, followingCount }`. `GET /posts?following=true` restricts results to authors followed by the caller. Blocking removes follows and follow notifications in both directions. Unblocking does not restore them.

### Comments

```sh
curl 'https://nexachat.io.vn/api/social/v1/posts/<post-id>/comments?limit=20&cursor=<opaque-cursor>' \
  -H "Authorization: Bearer <access-token>"

curl -X POST https://nexachat.io.vn/api/social/v1/posts/<post-id>/comments \
  -H "Authorization: Bearer <access-token>" \
  -H 'Content-Type: application/json' \
  -d '{"body":"first","clientCommentId":"<uuid>"}'

curl -X PATCH https://nexachat.io.vn/api/social/v1/comments/<comment-id> \
  -H "Authorization: Bearer <access-token>" \
  -H 'Content-Type: application/json' \
  -d '{"body":"edited comment"}'
```

Comment bodies are limited to 500 characters and `CommentResponse` includes
`editedAt` (`Instant | null`). `clientCommentId` has the same durable replay
semantics as `clientPostId`; the browser keeps a separate stable UUID per
comment draft. `PATCH /comments/{commentId}` updates the author's own visible
comment when both the comment and its parent post are visible to the caller.

### Reactions and deletes

```sh
curl -X PUT 'https://nexachat.io.vn/api/social/v1/posts/<post-id>/reactions/%E2%9D%A4%EF%B8%8F' \
  -H "Authorization: Bearer <access-token>"
curl -X DELETE 'https://nexachat.io.vn/api/social/v1/posts/<post-id>/reactions/%E2%9D%A4%EF%B8%8F' \
  -H "Authorization: Bearer <access-token>"
curl -X DELETE https://nexachat.io.vn/api/social/v1/posts/<post-id> \
  -H "Authorization: Bearer <access-token>"
curl -X DELETE https://nexachat.io.vn/api/social/v1/comments/<comment-id> \
  -H "Authorization: Bearer <access-token>"
```

Emoji path segments must be percent-encoded. PUT and DELETE are idempotent and
return the post's aggregate reactions. Only authors see delete affordances; the
server remains the authority.

### Reports

```sh
curl -X POST https://nexachat.io.vn/api/social/v1/reports \
  -H "Authorization: Bearer <access-token>" \
  -H 'Content-Type: application/json' \
  -d '{"targetType":"POST","targetId":"<uuid>","reason":"SPAM"}'
```

`targetType` is `POST` or `COMMENT` for this UI. Existing reason choices are
`SPAM`, `HARASSMENT`, `VIOLENCE`, `SEXUAL`, `SCAM`, and `OTHER`. A duplicate
open report by the same reporter returns `200` with the existing row instead of
creating another report.

### Images

The backend accepts JPEG, PNG and WebP feed images, up to 10 attachments per
post (`imageIds` on create; single-image clients may send `imageId`, and
`imageId` may accompany `imageIds` only when it equals their first element).
The Web Social composer currently uploads a single image per post; the Web feed renders
all `images` of multi-photo posts created elsewhere (with the primary `image`
retained for older payloads), while multi-photo composition remains Android-only
(see `docs/quality/known-limitations.md`).

```sh
curl -X POST https://nexachat.io.vn/api/social/v1/images \
  -H "Authorization: Bearer <access-token>" \
  -F "file=@photo.jpg;type=image/jpeg"
```

Posts that reference uploaded images are rendered by an authorized blob request:

```sh
curl https://nexachat.io.vn/api/social/v1/images/<image-id> \
  -H "Authorization: Bearer <access-token>"
```

The browser validates the image path shape before fetching, accepts only the
backend-supported image MIME types, creates a local object URL, and revokes it
when the post or feed is cleared. It does not reuse author avatars as image
sources and does not fetch third-party or storage-key URLs.

### Videos

One video per post, in the same storage slot and visibility/retention model as
images. Uploads are capped at 25 MiB — the same limit as the storage and
multipart ceilings — and the server validates the actual bytes structurally:
the ISO-BMFF box tree must
contain a complete `moov` box with at least one video track
(`MagicBytes.hasMp4VideoTrack`). This is structural identification, not a
codec scan — an audio-only MP4 or a bare `ftyp` brand is rejected, but a
passing file is not guaranteed to use H.264/AAC or to play on every device.
There is no transcoding, thumbnailing, or adaptive bitrate in this slice. The
client filename and declared MIME are never trusted. The 25 MiB cap is a byte
cap, not a duration limit — clip length depends on the encoding. Timed
subtitle/text tracks are not supported: the structural check only requires a
video track and the player renders no captions track. Image and video uploads
share the same admission, per-minute/per-day and unbound quotas, so selecting
another type is never a bypass.

```sh
curl -X POST https://nexachat.io.vn/api/social/v1/videos \
  -H "Authorization: Bearer <access-token>" \
  -F "file=@clip.mp4;type=video/mp4"

curl -X POST https://nexachat.io.vn/api/social/v1/posts \
  -H "Authorization: Bearer <access-token>" \
  -H 'Content-Type: application/json' \
  -d '{"body":"a caption","videoId":"<uuid>","clientPostId":"<uuid>"}'

curl https://nexachat.io.vn/api/social/v1/videos/<video-id> \
  -H "Authorization: Bearer <access-token>"
```

A video post **requires a non-blank caption** and cannot also carry an image,
so older Android builds without video support still show useful text (they see
the caption; the legacy `image` field stays `null` and the video appears only
in the additive `video` field, which is omitted on non-video posts).
`GET /videos/{id}` serves the bytes only under the same feed visibility rule
as images, always as `video/mp4` with
`Cache-Control: private, max-age=604800, immutable`, a strong `ETag`, `nosniff`,
`Accept-Ranges: bytes`, and an exact Content-Length (supporting
`Range: bytes=…` `206 Partial Content`, `416 Range Not Satisfiable` and
`304 Not Modified` for a matching `If-None-Match` on a non-range read).
Unbound uploads remain readable only by their owner; once bound to a post,
both images and videos follow the post's visibility (hidden or soft-deleted
posts deny even the owner). The image and video routes are mutually
exclusive: an image id on the video route (and vice versa) is a 404. Reads of
the raw storage key through `/api/v1/files/**` stay behind the same feed
guard.

The browser composer accepts JPEG/PNG/WebP up to 4 MiB and MP4 up to 25 MiB
(the image limit is a conservative client cap; the server accepts images up to
25 MiB). Upload and publication are separate honest phases ('Uploading…', then
'Posting…') with no
fake progress. A confirmed upload is reused when publishing fails and the user
retries, so bytes are not re-uploaded; an ambiguous upload failure may be
retried and the unbound duplicate is swept by retention. The web feed fetches authenticated
MP4 blobs within 360px of the viewport. One video at least half visible plays
muted and inline. Native controls remain available when autoplay is blocked.
Leaving the preload area cancels unneeded downloads and releases blob URLs.
Without IntersectionObserver, the manual load control remains available. Android uses the same media
admission rules and authenticated byte ranges for playback.

### Short videos

`GET /posts?media=SHORT_VIDEO` works on the native and Web Social feed
prefixes with the existing cursor. It filters to visible, published MP4
posts with a known server-read duration of at most 90 seconds before applying
the page limit. The additive `video.durationMs` value uses the longest
non-fragmented MP4 movie and video sample timeline. If timing or sample counts
cannot be verified structurally, the post stays in the ordinary feed.

The viewer rechecks the selected post and uses its existing media route.
**Original post** opens the same post and its interactions. A share into chat
stages a draft containing `https://nexachat.io.vn/social/clip/{postId}`.
Opening the link requires an active session and applies the same block and
moderation rules. The viewer starts muted and releases its player or object URL
when the selected clip changes or the viewer closes. Swipe vertically or scroll
over the player to move between clips. Drag the timeline or use its arrow keys
to seek. Long video descriptions have a three-line preview in the feed and
a two-line preview in the viewer. Use **Show more** to read the rest and
**Show less** to collapse it. On shorter landscape screens, the controls
sit beside the player. Compact layouts use a bottom sheet for comments.
Background tabs pause playback. Verify with
`python tools/site-tests/feed_video_playback.py` using local Chrome and intercepted APIs.

Before opening video to production, the rollout still needs exact-SHA CI,
the deployment/proxy smoke above, device validation, and capacity
observation. The runtime video switch ships off and stays off while those
checks run: enable web Social first after smoke, then enable new video uploads
and binds only after staff moderation and storage readiness are confirmed.
Larger future uploads belong behind resumable private ingest with isolated
validation/transcoding workers, never on chat request threads.

### Staff preview of reported videos

`POST /api/v1/admin/feed/reports/{reportId}/video` gives staff an on-demand
preview of the video attached to a *reported post* for triage. It is not a
public or general-purpose media route:

- Auth: the `/api/v1/admin/**` filter-chain staff gate (`ADMIN` or
  `MODERATOR`) plus a per-staff-member rate limit (20/min). Plain users get
  403, anonymous 401. Role changes propagate through the access-token
  validity cache rather than instantly, so a demoted staff member's existing
  bearer dies at latest with the cache TTL or token expiry — the same
  revocation model as every other admin route, not a preview-specific one.
- Eligibility: the report must target a `POST` whose single media slot holds
  a bound, undeleted MP4 within the 25 MiB cap, joined by the exact same
  `POST_VIDEO_JOIN` predicate the report queue uses for its `targetHasVideo`
  flag. Hidden and already-reviewed reports stay eligible (triage often needs
  the video exactly then); a post the author deleted, a comment report, and
  any unknown report id each answer `404 FILE_NOT_FOUND` with no audit row.
  There is no arbitrary key or UUID input: the storage key is resolved
  server-side from the report id alone.
- Audit: one `FEED_REPORT_VIDEO_VIEW` row is written in the same transaction
  before the key leaves the service — the audit row is the preview grant, so
  a failed audit yields no bytes. The row proves the bytes were released to a
  staff member, not that a human actually watched them.
- Response: exact stored bytes as `video/mp4` with `Cache-Control: no-store`
  private, `nosniff`, and exact Content-Length, read with a bounded prefix
  read (`MAX_VIDEO_BYTES`) after authorization. Storage keys never appear in
  the response. The admin console fetches it click-to-load only, exactly like
  the public player.

STRIDE notes for this boundary: spoofing is bounded by the staff role check
plus fresh-per-request role resolution; tampering with which video is served
is impossible because the key comes only from the eligibility join, not the
request; repudiation is covered by the same-transaction audit row (with the
residual that audit proves release, not viewing); information disclosure is
limited to staff who already moderate the report queue, with no-store
responses and no key leakage — the residual is that bytes legitimately sit in
staff browser memory like any moderation content; denial of service is capped
by the per-staff rate limit and the 25 MiB bounded read; elevation of privilege
is blocked at both the filter chain and `AdminGuard.requireStaff`, with no
path for a plain reporter to reach it.

The admin queue flag `targetHasVideo` is `true` only when that same
eligibility join matches, so staff never see a preview button that cannot
resolve.

## Compatibility and rollout

- Legacy Android and other existing clients continue using `/api/v1/feed`;
  their response shape and image URLs do not change, and the web kill switch
  does not gate that alias.
- The canonical feed mapping itself remains additive for older clients. The
  runtime controls and announcement CMS add the forward-only V50 settings row;
  deploy that migration with both switches off rather than using it as a
  reason to open the surface early.
- The static site can then ship the restricted proxy and `/social/` page. The
  dedicated `/api/social/v1/config` rewrite must be present before the page is
  promoted; without it the browser must show the localized unavailable state,
  never the sign-in form.
- Production activation requires the normal authorized backend deploy and
  Vercel deploy; this document does not claim either has happened.
- Prelaunch smoke after an authorized deploy must verify on the real Vercel route
  that exact base and child paths forward upstream, bearer/auth behavior is
  preserved, authenticated responses stay private, the public config is fresh
  and anonymous, and `Cache-Control`, `CDN-Cache-Control`, and
  `Vercel-CDN-Cache-Control` are no-store. The local fixture cannot prove those
  deployment properties.
- For V55, confirm Flyway and readiness before promoting the Admin and Social
  bundle. Restore the prior web bundle if necessary. A backend recovery build
  must retain the applied V55 migration for Flyway validation.
- If a client depends on direct Spring canonical image caching, note that only
  the same-origin proxy currently adds CDN/browser no-store headers. Direct
  backend image behavior remains the legacy private-cache contract.
- Social remains public feed behavior: visible to NexaChat accounts, not
  end-to-end encrypted, subject to blocks, moderation, retention, validation
  and per-user rate limits exactly as implemented by the shared controller.

## Browser UI provenance and boundaries

The Android download link and QR appear under Social Settings. The QR opens the
official NexaChat download page in the current language. After installing,
sign in on Android with the same NexaChat account. Web Social reads that profile
through `/api/social/v1/account/me`, which is routed to the Android endpoint
`/api/v1/users/me`.

The `/social/` visual language is hand-built from `docs/design/stitch/DESIGN.md`
and `docs/design/design-notes.md`, with colors overridden by the shipped Android
`colors_nexachat.xml` light/night tokens and call/feed layout constraints. A
late optional Stitch reference image only confirmed the compact composer-first
layout and quiet audience panel; its invented channels/DMs/voice rooms/QR and
generated HTML were not used. No external design provider, font CDN, script,
image or runtime service is used at runtime.
In-browser 1:1 and group messaging runs inside `#messenger-workspace`
(toggled via `#nav-tab-chat`), alongside direct Android APK download/QR links
under Account Settings.
