package com.nexachat.user.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Password accounts require their current password. Google-only owners present
 * a fresh credential tied to this address and access-token instance. */
public record RecoveryEmailRequest(
        @NotBlank @Size(max = 254) String email,
        @Size(max = 128) String password,
        @Size(max = 8192) String googleIdToken,
        @Size(max = 512) String googleNonce) {
}
