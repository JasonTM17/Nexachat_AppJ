package com.nexachat.core.network.dto;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.List;

/** DTOs for the E2EE device-registry and conversation-toggle endpoints. */
public final class E2eeDeviceDtos {

    private E2eeDeviceDtos() {
    }

    /** {@code PUT /e2ee/devices/{deviceId}} body. */
    public static final class RegisterDeviceRequest {
        @NonNull private final String publicKey;
        @Nullable private final String signingPublicKey;

        public RegisterDeviceRequest(@NonNull String publicKey) {
            this(publicKey, null);
        }

        public RegisterDeviceRequest(@NonNull String publicKey,
                @Nullable String signingPublicKey) {
            this.publicKey = publicKey;
            this.signingPublicKey = signingPublicKey;
        }

        @NonNull public String getPublicKey() {
            return publicKey;
        }

        @Nullable public String getSigningPublicKey() {
            return signingPublicKey;
        }
    }

    /** Registered device row. */
    public static final class DeviceDto {
        @Nullable private final String deviceId;
        @Nullable private final String publicKey;
        @Nullable private final String createdAt;
        @Nullable private final String signingPublicKey;

        public DeviceDto() {
            this(null, null, null, null);
        }

        public DeviceDto(@Nullable String deviceId, @Nullable String publicKey,
                @Nullable String createdAt) {
            this(deviceId, publicKey, createdAt, null);
        }

        public DeviceDto(@Nullable String deviceId, @Nullable String publicKey,
                @Nullable String createdAt, @Nullable String signingPublicKey) {
            this.deviceId = deviceId;
            this.publicKey = publicKey;
            this.createdAt = createdAt;
            this.signingPublicKey = signingPublicKey;
        }

        @Nullable public String getDeviceId() {
            return deviceId;
        }

        @Nullable public String getPublicKey() {
            return publicKey;
        }

        @Nullable public String getCreatedAt() {
            return createdAt;
        }

        @Nullable public String getSigningPublicKey() {
            return signingPublicKey;
        }
    }

    /** {@code PUT /conversations/{id}/e2ee} body. */
    public static final class SetE2eeRequest {
        private final boolean enabled;

        private final boolean requireV2;

        public SetE2eeRequest(boolean enabled) {
            this.requireV2 = enabled && !com.nexachat.BuildConfig.E2EE_V1_ACTIVATION_ALLOWED;
            this.enabled = enabled;
        }

        public boolean isEnabled() {
            return enabled;
        }
    }

    /** {@code GET|PUT /conversations/{id}/e2ee} response. */
    public static final class ConversationE2eeDto {
        private final boolean enabled;
        @Nullable private final List<MemberDeviceDto> devices;
        @Nullable private final Boolean experimentalV1ActivationAllowed;
        private final int version;
        @Nullable private Boolean v2ActivationAllowed;

        public boolean isV2ActivationAllowed() {
            return Boolean.TRUE.equals(v2ActivationAllowed);
        }

        public ConversationE2eeDto() {
            this(false, List.of(), null, 1);
        }

        /**
         * Compatibility constructor for callers and servers that predate the
         * capability field; an absent capability means activation is not allowed.
         */
        public ConversationE2eeDto(boolean enabled, @Nullable List<MemberDeviceDto> devices) {
            this(enabled, devices, null, 1);
        }

        public ConversationE2eeDto(boolean enabled, @Nullable List<MemberDeviceDto> devices,
                @Nullable Boolean experimentalV1ActivationAllowed) {
            this(enabled, devices, experimentalV1ActivationAllowed, 1);
        }

        public ConversationE2eeDto(boolean enabled, @Nullable List<MemberDeviceDto> devices,
                @Nullable Boolean experimentalV1ActivationAllowed, int version) {
            this.enabled = enabled;
            this.devices = devices;
            this.experimentalV1ActivationAllowed = experimentalV1ActivationAllowed;
            this.version = version;
        }

        public boolean isEnabled() {
            return enabled;
        }

        /**
         * Server rollout permission to newly enable experimental v1 in this
         * conversation. Absent or {@code null} means not allowed.
         */
        public boolean isExperimentalV1ActivationAllowed() {
            return Boolean.TRUE.equals(experimentalV1ActivationAllowed);
        }

        @NonNull public List<MemberDeviceDto> getDevices() {
            return devices == null ? List.of() : devices;
        }

        /** Wire protocol for new sends: 2 when every device has a signing key, else 1. */
        public int getVersion() {
            return version == 2 ? 2 : 1;
        }
    }

    /** One active device inside {@link ConversationE2eeDto}. */
    public static final class MemberDeviceDto {
        @Nullable private final String userId;
        @Nullable private final String deviceId;
        @Nullable private final String publicKey;
        @Nullable private final String signingPublicKey;

        public MemberDeviceDto() {
            this(null, null, null, null);
        }

        public MemberDeviceDto(@Nullable String userId, @Nullable String deviceId,
                @Nullable String publicKey) {
            this(userId, deviceId, publicKey, null);
        }

        public MemberDeviceDto(@Nullable String userId, @Nullable String deviceId,
                @Nullable String publicKey, @Nullable String signingPublicKey) {
            this.userId = userId;
            this.deviceId = deviceId;
            this.publicKey = publicKey;
            this.signingPublicKey = signingPublicKey;
        }

        @Nullable public String getUserId() {
            return userId;
        }

        @Nullable public String getDeviceId() {
            return deviceId;
        }

        @Nullable public String getPublicKey() {
            return publicKey;
        }

        @Nullable public String getSigningPublicKey() {
            return signingPublicKey;
        }
    }
}
