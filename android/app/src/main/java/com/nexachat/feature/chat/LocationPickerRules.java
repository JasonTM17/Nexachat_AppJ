package com.nexachat.feature.chat;

/**
 * Pure decision logic for the location picker, kept off the Android UI and the
 * osmdroid runtime so it is unit-testable on the JVM. Handles the reverse-geocode
 * eligibility gate, coordinate rounding to wire precision, and the label derived
 * from a search/place result.
 */
public final class LocationPickerRules {

    /** Debounce before firing a place search as the user types. */
    public static final long SEARCH_DEBOUNCE_MS = 300L;
    private static final double COORD_SCALE = 1_000_000.0d;

    private LocationPickerRules() {
    }

    /**
     * Reverse geocoding only makes sense when a map/geocoder is available and the
     * coordinates are not protected by E2EE — sending them to a geocoder would leak
     * a location the conversation intends to keep private.
     */
    public static boolean shouldOfferReverseAddress(boolean endToEndEncrypted, boolean mapsEnabled) {
        return !endToEndEncrypted && mapsEnabled;
    }

    /** Round to the 6 fractional digits the wire format carries. */
    public static double roundCoordinate(double value) {
        return Math.round(value * COORD_SCALE) / COORD_SCALE;
    }

    /**
     * Label for a picked place: prefer the short name, fall back to the address,
     * then sanitize/ clamp through the shared-content authority so it fits the
     * location wire format (never an unbounded string).
     */
    public static String labelForPlace(String name, String address) {
        String shortName = name == null ? "" : name.trim();
        String fallback = address == null ? "" : address.trim();
        String pick = !shortName.isEmpty() ? shortName : fallback;
        return SharedContent.sanitizeText(pick);
    }
}
