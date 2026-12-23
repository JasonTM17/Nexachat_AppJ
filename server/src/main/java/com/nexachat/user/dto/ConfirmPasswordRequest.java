package com.nexachat.user.dto;

import jakarta.validation.constraints.Size;

/**
 * Optional password confirmation body for credential/contact unlinking endpoints
 * ({@code DELETE /users/me/phone}, {@code DELETE /users/me/email}).
 * Passwordless accounts omit the field or pass {@code null}; accounts with a
 * password hash must supply their current password.
 */
public record ConfirmPasswordRequest(
        @Size(max = 128) String password) {
}
