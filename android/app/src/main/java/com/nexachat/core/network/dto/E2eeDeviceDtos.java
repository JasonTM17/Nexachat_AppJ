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

        public SetE2eeRequest(boolean enabled) {
            this.enabled = enabled;
        }

        public boolean isEnabled() {
            return enabled;
        }
    }

    /** {@code GET /api/v1/e2ee/policy} response for runtime client UI gating. */
    public static final class PolicyDto {
        private final boolean activationEnabled;
        private final boolean requireV2;
        private final boolean settingsUiEnabled;
        private final int maxActiveDevices;
        private final boolean serverManagedActivation;

        public PolicyDto() {
            this(false, false, false, 10, false);
        }

        public PolicyDto(boolean activationEnabled, boolean requireV2,
                boolean settingsUiEnabled, int maxActiveDevices,
                boolean serverManagedActivation) {
            this.activationEnabled = activationEnabled;
            this.requireV2 = requireV2;
            this.settingsUiEnabled = settingsUiEnabled;
            this.maxActiveDevices = maxActiveDevices;
            this.serverManagedActivation = serverManagedActivation;
        }

        public boolean isActivationEnabled() {
            return activationEnabled;
        }

        public boolean isRequireV2() {
            return requireV2;
        }

        public boolean isSettingsUiEnabled() {
            return settingsUiEnabled;
        }

        public int getMaxActiveDevices() {
            return maxActiveDevices > 0 ? maxActiveDevices : 10;
        }

        public boolean isServerManagedActivation() {
            return serverManagedActivation;
        }
    }

    /** {@code GET|PUT /conversations/{id}/e2ee} response. */
    public static final class ConversationE2eeDto {
        private final boolean enabled;
        @Nullable private final List<MemberDeviceDto> devices;
        @Nullable private final Boolean experimentalV1ActivationAllowed;
        private final int version;
        @Nullable private final Boolean requireV2;
        @Nullable private final Boolean settingsUiEnabled;
        @Nullable private final Boolean serverManagedActivation;

        public ConversationE2eeDto() {
            this(false, List.of(), null, 1, null, null, null);
        }

        /**
         * Compatibility constructor for callers and servers that predate the
         * capability field; an absent capability means activation is not allowed.
         */
        public ConversationE2eeDto(boolean enabled, @Nullable List<MemberDeviceDto> devices) {
            this(enabled, devices, null, 1, null, null, null);
        }

        public ConversationE2eeDto(boolean enabled, @Nullable List<MemberDeviceDto> devices,
                @Nullable Boolean experimentalV1ActivationAllowed) {
            this(enabled, devices, experimentalV1ActivationAllowed, 1, null, null, null);
        }

        public ConversationE2eeDto(boolean enabled, @Nullable List<MemberDeviceDto> devices,
                @Nullable Boolean experimentalV1ActivationAllowed, int version) {
            this(enabled, devices, experimentalV1ActivationAllowed, version, null, null, null);
        }

        public ConversationE2eeDto(boolean enabled, @Nullable List<MemberDeviceDto> devices,
                @Nullable Boolean experimentalV1ActivationAllowed, int version,
                @Nullable Boolean requireV2, @Nullable Boolean settingsUiEnabled,
                @Nullable Boolean serverManagedActivation) {
            this.enabled = enabled;
            this.devices = devices;
            this.experimentalV1ActivationAllowed = experimentalV1ActivationAllowed;
            this.version = version;
            this.requireV2 = requireV2;
            this.settingsUiEnabled = settingsUiEnabled;
            this.serverManagedActivation = serverManagedActivation;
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

        public boolean isRequireV2() {
            return Boolean.TRUE.equals(requireV2);
        }

        public boolean isSettingsUiEnabled() {
            return Boolean.TRUE.equals(settingsUiEnabled);
        }

        public boolean isServerManagedActivation() {
            return Boolean.TRUE.equals(serverManagedActivation);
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
