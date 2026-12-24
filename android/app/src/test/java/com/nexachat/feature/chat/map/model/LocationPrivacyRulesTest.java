package com.nexachat.feature.chat.map.model;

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

    @Test
    public void previouslyEncryptedMessagesKeepNetworkTilesOffAfterDowngrade() {
        assertTrue(LocationPrivacyRules.shouldLoadNetworkTiles(false, false));
        assertFalse(LocationPrivacyRules.shouldLoadNetworkTiles(false, true));
        assertFalse(LocationPrivacyRules.shouldLoadNetworkTiles(true, false));
        assertFalse(LocationPrivacyRules.shouldLoadNetworkTiles(true, true));
    }

    @Test
    public void restoredPickerNeverAutoCentersAgain() {
        assertFalse(LocationPrivacyRules.shouldAutoCenterOnOpen(false, true));
        assertFalse(LocationPrivacyRules.shouldAutoCenterOnOpen(true, true));
        assertTrue(LocationPrivacyRules.shouldAutoCenterOnOpen(false, false));
        assertFalse(LocationPrivacyRules.shouldAutoCenterOnOpen(true, false));
    }
}
