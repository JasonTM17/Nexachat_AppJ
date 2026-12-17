package com.nexachat.user.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * {@code PUT /users/me/email} body.
 *
 * <p>{@code password} is the caller's current password. It is optional in the
 * wire schema so passwordless accounts reach a deterministic
 * {@code REAUTH_REQUIRED} refusal; an account with a password hash must send
 * its current password (missing or wrong is {@code WRONG_PASSWORD}).</p>
 */
public record RecoveryEmailRequest(
        @NotBlank @Size(max = 254) String email,
        @Size(max = 128) String password) {
}
