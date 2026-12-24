package com.nexachat.feature.encryption.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.nexachat.core.network.dto.E2eeDeviceDtos.MemberDeviceDto;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
/** Owner rules and public fingerprint formatting for the encryption screen's device rows. */
public final class EncryptionDeviceLabels {

    private static final char[] HEX = "0123456789ABCDEF".toCharArray();

    private EncryptionDeviceLabels() {
    }

    /**
     * True when the device belongs to the signed-in caller — either this
     * physical device or another device registered under the same account.
     * Rows that fail this check are labelled with the peer's display name.
     */
    public static boolean isOwnDevice(@Nullable MemberDeviceDto device,
            @Nullable String myUserId, @Nullable String currentDeviceId) {
        if (device == null) {
            return false;
        }
        if (currentDeviceId != null && currentDeviceId.equals(device.getDeviceId())) {
            return true;
        }
        return myUserId != null && myUserId.equals(device.getUserId());
    }

    /** Short uppercase SHA-256 fingerprint ({@code XXXX:XXXX:XXXX}) for a public key. */
    @NonNull
    public static String shortFingerprint(@Nullable String base64PublicKey) {
        if (base64PublicKey == null || base64PublicKey.isBlank()) {
            return "";
        }
        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(base64PublicKey.trim());
        } catch (IllegalArgumentException ignored) {
            return "";
        }
        if (decoded.length == 0) {
            return "";
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(decoded);
            StringBuilder out = new StringBuilder(14);
            for (int i = 0; i < 6; i++) {
                int v = digest[i] & 0xFF;
                out.append(HEX[v >>> 4]).append(HEX[v & 0x0F]);
                if (i == 1 || i == 3) {
                    out.append(':');
                }
            }
            return out.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }
}
