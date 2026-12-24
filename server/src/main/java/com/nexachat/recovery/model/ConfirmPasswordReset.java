package com.nexachat.recovery.model;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
/**
 * {@code POST /auth/password-reset/confirm} body. {@code newPassword} carries the
 * same bounds as registration and password change; {@code PasswordPolicy} also
 * enforces the UTF-8 byte ceiling and the NUL ban that bean validation cannot
 * express.
 */
public record ConfirmPasswordReset(
        String phone,
        String email,
        String code,
        @NotBlank @Size(min = 8, max = 72) String newPassword) {

    public ConfirmPasswordReset(String phone, String code, String newPassword) {
        this(phone, null, code, newPassword);
    }
}
