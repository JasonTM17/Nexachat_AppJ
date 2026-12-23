# core.database — `package com.nexachat.core.database`

Contents:

- `AppDatabase` — Room database, the app's local source of truth (offline-first:
  UI renders Room streams; restart loses nothing); `DatabaseModule` provides it through Hilt
- `DatabaseEncryption` and `DatabasePassphraseStore` open Room through SQLCipher.
  AndroidKeyStore protects the random 32-byte key. New databases use the raw key.
  Some development builds used the same sealed bytes as a SQLCipher passphrase.
  A read-only check selects the compatible format before Room opens an existing
  encrypted file. If neither format works, opening stops and the file is preserved.
  Legacy plaintext databases are exported to an encrypted copy. The app checks row
  counts before replacing the plaintext file. These paths keep Room schema v24.
- Entities — `ConversationEntity`, `MessageEntity`, `MessageReactionEntity`,
  `PinnedMessageEntity`, `UserEntity`, `CallLogEntity`, `OutboxEntity`,
  `OfflineOutboxEntity`, `SyncCursorEntity`
- DAOs — `ConversationDao`, `MessageDao`, `ReactionDao`, `PinDao`, `UserDao`, `CallLogDao`,
  `OutboxDao` (optimistic-send queue, `OutboxState` SENDING/FAILED), `OfflineOutboxDao`
  (leased offline queue), `SyncCursorDao` (delta-sync checkpoints)
