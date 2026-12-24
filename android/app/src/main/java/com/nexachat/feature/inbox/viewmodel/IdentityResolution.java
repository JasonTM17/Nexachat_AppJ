package com.nexachat.feature.inbox.viewmodel;

import androidx.annotation.Nullable;
/**
 * Read-side identity data for one token-resolution pass: the id decoded from
 * the access token plus the persisted inbox-owner claim it must be compared
 * against when the previous in-process id is unknown (cold start).
 */
public final class IdentityResolution {
    @Nullable final String resolvedUserId;
    @Nullable final String persistedInboxOwnerId;

    IdentityResolution(@Nullable String resolvedUserId,
                       @Nullable String persistedInboxOwnerId) {
        this.resolvedUserId = resolvedUserId;
        this.persistedInboxOwnerId = persistedInboxOwnerId;
    }
}
