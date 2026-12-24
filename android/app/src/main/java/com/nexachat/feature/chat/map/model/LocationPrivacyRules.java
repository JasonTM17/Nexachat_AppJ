package com.nexachat.feature.chat.map.model;

/**
 * Privacy boundary for map surfaces backed by a third-party tile server.
 * Coordinates protected by E2EE must never leave the device to OpenStreetMap,
 * neither as a bubble thumbnail, an auto-centered picker, nor an opened viewer.
 */
public final class LocationPrivacyRules {

    private LocationPrivacyRules() {
    }

    /** E2EE coordinates must not trigger third-party map tile requests. */
    public static boolean shouldLoadNetworkTiles(boolean endToEndEncrypted) {
        return !endToEndEncrypted;
    }

    /**
     * Coordinates are protected when either the conversation is E2EE now or the
     * message was sent encrypted before encryption was turned off.
     */
    public static boolean shouldLoadNetworkTiles(
            boolean conversationEndToEndEncrypted, boolean messageEncrypted) {
        return shouldLoadNetworkTiles(conversationEndToEndEncrypted || messageEncrypted);
    }

    /**
     * Opening the E2EE picker must not auto-center on the device's real position;
     * that would fetch street-zoom tiles for the user's GPS fix from OpenStreetMap
     * before they chose anything. A recreated picker keeps its saved map center.
     */
    public static boolean shouldAutoCenterOnOpen(boolean endToEndEncrypted) {
        return shouldAutoCenterOnOpen(endToEndEncrypted, false);
    }

    public static boolean shouldAutoCenterOnOpen(
            boolean endToEndEncrypted, boolean restoredState) {
        return !endToEndEncrypted && !restoredState;
    }
}
