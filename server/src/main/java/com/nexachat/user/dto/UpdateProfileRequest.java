package com.nexachat.user.dto;

import jakarta.validation.constraints.Size;

/**
 * PATCH /users/me body. {@code displayName} and {@code bio} are optional:
 * absent/null means "no change"; a present-but-blank {@code displayName} is
 * rejected in the service layer, while a present-but-blank {@code bio} clears
 * the text (Zalo-style: an empty bio is simply unset).
 */
public record UpdateProfileRequest(
        @Size(max = 60) String displayName,
        @Size(max = 280) String bio
) {
}
