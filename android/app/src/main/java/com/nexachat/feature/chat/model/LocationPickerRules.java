package com.nexachat.feature.chat.model;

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
    /** One or two characters return noise from a geocoder, not places. */
    private static final int MIN_SEARCH_LENGTH = 3;

    private LocationPickerRules() {
    }

    /** True once a typed query is long enough to be worth sending upstream. */
    public static boolean shouldSearch(String query) {
        return query != null && query.trim().length() >= MIN_SEARCH_LENGTH;
    }

    /** A point outside the world bounds cannot be centered on or sent. */
    public static boolean isPlaceable(double lat, double lon) {
        return Double.isFinite(lat) && Double.isFinite(lon)
                && Math.abs(lat) <= 90.0 && Math.abs(lon) <= 180.0;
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
