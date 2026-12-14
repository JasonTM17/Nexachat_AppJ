package com.nexachat.feature.chat.map;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** JVM tests for the E2EE map-tile privacy boundary. */
public final class LocationPrivacyRulesTest {

    @Test
    public void encryptedConversationsNeverAutoCenterOrLoadNetworkTiles() {
        assertTrue(LocationPrivacyRules.shouldLoadNetworkTiles(false));
        assertFalse(LocationPrivacyRules.shouldLoadNetworkTiles(true));
        assertTrue(LocationPrivacyRules.shouldAutoCenterOnOpen(false));
        assertFalse(LocationPrivacyRules.shouldAutoCenterOnOpen(true));
    }
}
