package com.nexachat.feature.encryption;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.nexachat.BuildConfig;
import com.nexachat.core.network.dto.E2eeDeviceDtos.SetE2eeRequest;
import com.squareup.moshi.Moshi;
import org.junit.Test;

/**
 * Release-policy guard: the compiled flag is false in the release variant even
 * when the build is invoked with {@code -Pe2eeV1ActivationEnabled=true}. The
 * property is only honored by debug and localSmoke.
 */
public final class EncryptionReleasePolicyTest {

    @Test
    public void releaseRequestsSignedActivation() {
        var adapter = new Moshi.Builder().build().adapter(SetE2eeRequest.class);
        assertTrue(adapter.toJson(new SetE2eeRequest(true)).contains("\"requireV2\":true"));
        assertFalse(adapter.toJson(new SetE2eeRequest(false)).contains("\"requireV2\":true"));
    }

    @Test
    public void releaseBuildNeverAllowsV1Activation() {
        assertFalse("release must never compile experimental E2EE v1 activation on",
                BuildConfig.E2EE_V1_ACTIVATION_ALLOWED);
        assertTrue("release exposes signed encryption settings",
                BuildConfig.E2EE_SETTINGS_UI_ENABLED);
    }
}
