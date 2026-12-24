package com.nexachat.auth.event;

import java.util.UUID;
/** Published in the transaction that advances a user's access-token cutoff. */
public record AccessTokensRevokedEvent(UUID userId) {
}
