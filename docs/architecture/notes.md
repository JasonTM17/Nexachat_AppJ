# 24-hour Notes

Android Inbox, Android Social and signed-in Web Social display the same text
notes, photo backgrounds (`imageUrl`), Close friends audience and reply flow.
Web Social can write text Notes for Everyone, Friends or Close friends, but
cannot upload/remove note photos or manage the Close friends selection yet (see
[`docs/quality/known-limitations.md`](../quality/known-limitations.md)).
An account can write one note with at most 80 grapheme clusters on one line.
Its 24-hour lifetime starts when the server publishes it. Editing preserves
the expiry. Removing or replacing an expired note invalidates its ID.

Friends are users who have added each other to Contacts and are the default audience.
Everyone covers signed-in NexaChat users. Blocks in either direction and inactive
accounts are excluded from both. Existing Close friends notes retain their
directional selections until expiry or an explicit edit with a new audience.
Removing either contact edge clears both legacy selections. Notes use
authenticated reads with `Cache-Control: no-store`. Clients keep the
current rail and reply draft in memory and clear them on session exit.

## API behavior

- A list response includes `serverNow`, the author's own active note as
  `own`, and recent visible `notes`. Only `own` includes the audience and revision.
  A visible note reports `canReply` to tell mutual contacts when they can reply.
  It provides an opaque `reportVersion` to identify the version seen by the reader.
  A hidden note remains in `own` with `moderationHidden: true` so the author
  can remove it. It is absent from peers' rails and cannot receive replies.
- Publishing sends `{text, audience}`. An edit also passes the current
  `noteId` and `expectedRevision`. An outdated draft returns `NOTE_CONFLICT`
  and leaves the newer text and audience intact.
- The close-friends endpoint returns eligible users with `userId`,
  `displayName`, and the author's existing `selected` flag.
- A note may carry one photo background: `POST /notes/me/image` attaches or
  replaces it on the caller's active note, `DELETE /notes/me/image` removes it,
  and `GET /notes/{noteId}/image` streams it to authorized viewers; `Note`
  exposes `imageUrl` when present. The image route accepts an optional
  allowlisted `w=320|640|960` variant: supported JPEG/PNG sources wider than `w`
  return a bounded resized JPEG with a strong `ETag`/`304` while keeping
  `Cache-Control: no-store`; invalid widths return `400 VALIDATION_FAILED`, and
  unsupported, narrow, or unencodable sources fall back to the full-size stream.
- A reply sends `{clientMessageId, text}`. It returns `conversationId`
  and `messageId`. The server derives the recipient from the note, checks
  mutual contact, permission and expiry again, and writes to the normal direct chat. Retries
  of an unchanged draft use the same client message ID. A conversation that
  requires E2EE rejects this plaintext reply with `E2EE_REQUIRED`.
- A reader can report a live note through the existing report endpoint with
  `targetType: NOTE` and `expectedNoteVersion`, even when their relationship
  does not allow a private reply. The server checks current visibility and
  rejects outdated versions. It captures the exact text and revision for staff
  only. A reader's open reports are deduplicated per revision. Staff can hide
  or restore that revision with an audit reason.
  An expired, deleted or newly edited version is not changed by an older report.

The backend checks permissions for reads and replies on both aliases in the
[REST API catalog](api-contract.md). The Web Social alias also honors the
existing [Social feature flag](social-api.md).

## Rollout and rollback

Flyway V52 adds the note and directional close-friend tables. V53 accepts
Everyone without modifying existing audiences. V55 adds moderation state.
The server
filters expired notes at read and send time and purges them in batches.
Deploy the backend and confirm V53 and readiness before promoting the site.
Set `NEXACHAT_NOTES_ENABLED=false` to disable Notes on both API aliases.
After applying V53, keep both migrations on the classpath of any recovery build
so Flyway can validate the existing schema. Use the
[Render runbook](../operations/deploy-render.md) for deployment recovery.
