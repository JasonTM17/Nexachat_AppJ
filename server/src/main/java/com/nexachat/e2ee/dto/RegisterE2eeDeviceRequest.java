package com.nexachat.e2ee.dto;

import jakarta.validation.constraints.NotNull;

/**
 * Body of {@code PUT /api/v1/e2ee/devices/{deviceId}}: the device's X25519
 * public key, base64url-no-padding encoded, exactly 32 bytes; optional
 * {@code signingPublicKey} (Ed25519, 32 bytes) enables E2EE v2 sends.
 */
public record RegisterE2eeDeviceRequest(@NotNull String publicKey,
                                        String signingPublicKey) {
    /** Compatibility constructor for v1-only clients/tests. */
    public RegisterE2eeDeviceRequest(String publicKey) {
        this(publicKey, null);
    }
}
