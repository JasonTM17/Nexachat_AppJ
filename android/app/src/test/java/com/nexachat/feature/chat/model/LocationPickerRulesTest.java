package com.nexachat.feature.chat.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import org.junit.Test;
/** JVM tests for the pure location-picker decision logic (no osmdroid runtime). */
public final class LocationPickerRulesTest {

    @Test
    public void reverseOfferedOnlyWhenNonE2eeAndMapsEnabled() {
        assertTrue(LocationPickerRules.shouldOfferReverseAddress(false, true));
        assertFalse(LocationPickerRules.shouldOfferReverseAddress(true, true));
        assertFalse(LocationPickerRules.shouldOfferReverseAddress(false, false));
        assertFalse(LocationPickerRules.shouldOfferReverseAddress(true, false));
    }

    @Test
    public void roundCoordinateKeepsSixFractionDigits() {
        assertEquals(21.0278, LocationPickerRules.roundCoordinate(21.0278), 0.0);
        assertEquals(21.123457, LocationPickerRules.roundCoordinate(21.12345678), 1e-9);
        assertEquals(0.0, LocationPickerRules.roundCoordinate(0.0), 0.0);
    }

    @Test
    public void labelPrefersNameThenAddress() {
        assertEquals("Hoan Kiem", LocationPickerRules.labelForPlace("Hoan Kiem", "Hang Bai, Hanoi"));
        assertEquals("Hang Bai, Hanoi", LocationPickerRules.labelForPlace("", "Hang Bai, Hanoi"));
        assertEquals("", LocationPickerRules.labelForPlace(null, null));
    }

    @Test
    public void labelSanitizedAndClampedLikeSharedContent() {
        assertEquals("evillabel",
                LocationPickerRules.labelForPlace("evil‪label", null));
        String longName = "a".repeat(120);
        assertEquals(80, LocationPickerRules.labelForPlace(longName, null).length());
    }

    @Test
    public void searchWaitsForAQueryTheGeocoderCanAnswer() {
        assertFalse(LocationPickerRules.shouldSearch(null));
        assertFalse(LocationPickerRules.shouldSearch(""));
        assertFalse(LocationPickerRules.shouldSearch("  "));
        assertFalse(LocationPickerRules.shouldSearch("da"));
        assertTrue(LocationPickerRules.shouldSearch(" dal"));
        assertTrue(LocationPickerRules.shouldSearch("Da Lat"));
    }

    @Test
    public void onlyWorldBoundsCanBeCenteredOn() {
        assertTrue(LocationPickerRules.isPlaceable(11.9404, 108.458));
        assertTrue(LocationPickerRules.isPlaceable(90.0, 180.0));
        assertTrue(LocationPickerRules.isPlaceable(-90.0, -180.0));
        assertFalse(LocationPickerRules.isPlaceable(90.1, 108.458));
        assertFalse(LocationPickerRules.isPlaceable(11.9404, 180.1));
        assertFalse(LocationPickerRules.isPlaceable(Double.NaN, 108.458));
        assertFalse(LocationPickerRules.isPlaceable(11.9404, Double.POSITIVE_INFINITY));
    }
}
