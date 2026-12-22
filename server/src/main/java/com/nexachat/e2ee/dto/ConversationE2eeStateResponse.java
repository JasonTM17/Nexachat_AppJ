package com.nexachat.e2ee.dto;

import java.util.List;

/** E2EE state of a DIRECT conversation plus the active devices of its members. */
public record ConversationE2eeStateResponse(boolean enabled, List<E2eeDeviceView> devices,
        boolean experimentalV1ActivationAllowed, int version, boolean v2ActivationAllowed) {
    public ConversationE2eeStateResponse(boolean enabled, List<E2eeDeviceView> devices,
            boolean experimentalV1ActivationAllowed, int version) {
        this(enabled, devices, experimentalV1ActivationAllowed, version, false);
    }
    /** Compatibility constructor for callers/tests predating the version field. */
    public ConversationE2eeStateResponse(boolean enabled, List<E2eeDeviceView> devices,
            boolean experimentalV1ActivationAllowed) {
        this(enabled, devices, experimentalV1ActivationAllowed, 1);
    }
}
