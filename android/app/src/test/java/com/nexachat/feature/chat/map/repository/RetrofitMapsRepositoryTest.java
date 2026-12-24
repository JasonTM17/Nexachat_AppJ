package com.nexachat.feature.chat.map.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.Test;
import com.nexachat.feature.chat.map.dto.MapPlaceDto;
import com.nexachat.feature.chat.map.dto.MapSearchResponse;
/**
 * The picker can only act on a result it can center on, and the geocoder proxy
 * only accepts a narrow page size, so both are enforced before the call.
 */
public final class RetrofitMapsRepositoryTest {

    @Test
    public void limitStaysInsideTheServerWindow() {
        assertEquals(1, RetrofitMapsRepository.clampLimit(0));
        assertEquals(1, RetrofitMapsRepository.clampLimit(-5));
        assertEquals(3, RetrofitMapsRepository.clampLimit(3));
        assertEquals(RetrofitMapsRepository.MAX_RESULTS,
                RetrofitMapsRepository.clampLimit(RetrofitMapsRepository.MAX_RESULTS));
        assertEquals(RetrofitMapsRepository.MAX_RESULTS, RetrofitMapsRepository.clampLimit(99));
    }

    @Test
    public void missingOrNonFiniteCoordinatesAreDropped() {
        List<MapPlaceDto> places = Arrays.asList(
                place("Da Lat", null, null),
                place("Nowhere", Double.NaN, 107.0),
                place("No longitude", 11.9, null),
                place("Out of range", 91.0, 107.0),
                place("Usable", 11.9404, 108.458));

        List<MapPlaceDto> usable = RetrofitMapsRepository.usable(new MapSearchResponse(places));

        assertEquals(1, usable.size());
        assertEquals("Usable", usable.get(0).getName());
    }

    @Test
    public void emptyAndMissingResponsesAreNotFailures() {
        assertTrue(RetrofitMapsRepository.usable(null).isEmpty());
        assertTrue(RetrofitMapsRepository.usable(new MapSearchResponse()).isEmpty());
        assertTrue(RetrofitMapsRepository.usable(
                new MapSearchResponse(Collections.emptyList())).isEmpty());
    }

    @Test
    public void usableResultIsImmutableSoTheUiCannotCorruptIt() {
        List<MapPlaceDto> usable = RetrofitMapsRepository.usable(new MapSearchResponse(
                Arrays.asList(place("Usable", 11.9404, 108.458))));
        try {
            usable.add(place("Injected", 1.0, 1.0));
            throw new AssertionError("expected an unmodifiable list");
        } catch (UnsupportedOperationException expected) {
            assertEquals(1, usable.size());
        }
    }

    private static MapPlaceDto place(String name, Double lat, Double lon) {
        return new MapPlaceDto(name, name + ", Lam Dong", lat, lon, name + ", Vietnam");
    }
}
