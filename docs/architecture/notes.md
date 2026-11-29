# 24-hour Notes

Android Inbox, Android Social and signed-in Web Social display the same notes.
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
- Publishing sends `{text, audience}`. An edit also passes the current
  `noteId` and `expectedRevision`. An outdated draft returns `NOTE_CONFLICT`
  and leaves the newer text and audience intact.
- The close-friends endpoint returns eligible users with `userId`,
  `displayName`, and the author's existing `selected` flag.
- A reply sends `{clientMessageId, text}`. It returns `conversationId`
  and `messageId`. The server derives the recipient from the note, checks
  mutual contact, permission and expiry again, and writes to the normal direct chat. Retries
  of an unchanged draft use the same client message ID. A conversation that
  requires E2EE rejects this plaintext reply with `E2EE_REQUIRED`.

The backend checks permissions for reads and replies on both aliases in the
[REST API catalog](api-contract.md). The Web Social alias also honors the
existing [Social feature flag](social-api.md).

## Rollout and rollback

Flyway V52 adds the note and directional close-friend tables. V53 accepts
Everyone without modifying existing audiences. The server
filters expired notes at read and send time and purges them in batches.
Deploy the backend and confirm V53 and readiness before promoting the site.
Set `NEXACHAT_NOTES_ENABLED=false` to disable Notes on both API aliases.
After applying V53, keep both migrations on the classpath of any recovery build
so Flyway can validate the existing schema. Use the
[Render runbook](../operations/deploy-render.md) for deployment recovery.
