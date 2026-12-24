package com.nexachat.notification.policy;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import android.os.Build;
import org.junit.Test;
public final class NotificationReliabilityTest {

    @Test
    public void fullScreenPromptAppliesOnlyWhenAndroid14AccessIsMissing() {
        assertTrue(NotificationReliability.shouldPromptFullScreenAfterGrant(
                Build.VERSION_CODES.UPSIDE_DOWN_CAKE, false, true));
        assertFalse(NotificationReliability.shouldPromptFullScreenAfterGrant(
                Build.VERSION_CODES.UPSIDE_DOWN_CAKE, true, true));
        assertFalse(NotificationReliability.shouldPromptFullScreenAfterGrant(
                Build.VERSION_CODES.UPSIDE_DOWN_CAKE, false, false));
        assertFalse(NotificationReliability.shouldPromptFullScreenAfterGrant(
                Build.VERSION_CODES.TIRAMISU, false, true));
    }
}
