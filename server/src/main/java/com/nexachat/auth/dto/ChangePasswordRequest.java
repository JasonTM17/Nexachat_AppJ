package com.nexachat.auth.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * PATCH /auth/password body.
 *
 * @param refreshToken optional: when supplied, that refresh token is kept alive and
 *                     every OTHER session of the user is revoked (spec: "revoke all
 *                     other refresh tokens" — lets the current device stay signed in
 *                     while forcing other devices to re-login, FR-A6). When absent,
 *                     ALL refresh tokens are revoked.
 * @param e2eeDeviceId optional: this installation's registered E2EE device id.
 *                     When supplied, that device key is kept and every other
 *                     active E2EE device of the account is revoked. When absent
 *                     (older clients / Web), all E2EE device keys are revoked.
 */
public record ChangePasswordRequest(
        @NotBlank String oldPassword,
        @NotBlank @Size(min = 8, max = 72) String newPassword,
        String refreshToken,
        String e2eeDeviceId
) {
    /** Backwards-compatible constructor for callers without an E2EE device id. */
    public ChangePasswordRequest(String oldPassword, String newPassword, String refreshToken) {
        this(oldPassword, newPassword, refreshToken, null);
    }
}
