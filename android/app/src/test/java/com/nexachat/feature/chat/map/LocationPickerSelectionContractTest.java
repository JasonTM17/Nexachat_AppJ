package com.nexachat.feature.chat.map;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.Test;

/**
 * Picking a place from the picker's search results must keep the searched name
 * and address: programmatic recentering fires osmdroid map listeners just like
 * a hand pan, so it must not clear the selection or reverse-geocode the same
 * spot again. Newer searches and map moves must also cancel stale geocoder
 * replies, and a failed search must not read as "no places found".
 */
public final class LocationPickerSelectionContractTest {

    @Test
    public void choosingASearchResultKeepsItsLabelAndSkipsReverseGeocode() throws Exception {
        String source = read("src/main/java/com/nexachat/feature/chat/map/ui/LocationPickerDialog.java");

        String choosePlace = methodBody(source, "private void choosePlace(");
        assertTrue("picking a place cancels a stale search reply",
                choosePlace.contains("searchRequest.set(null);"));
        assertTrue("picking a place recenters without discarding the chosen place",
                choosePlace.contains("centerOn(place.getLat(), place.getLon(), STREET_ZOOM, true);"));
        assertFalse("picking a place must not take the hand-pan clearing path",
                choosePlace.contains("resolvedAddress = null"));

        String centerOn = methodBody(source,
                "private void centerOn(double latitude, double longitude, int zoom, boolean keepChosenPlace)");
        int guardSet = centerOn.indexOf("if (keepChosenPlace) {\n            restoringMapCenter = true;");
        int setZoom = centerOn.indexOf("setZoom(");
        int setCenter = centerOn.indexOf("setCenter(");
        assertTrue("chosen-place recenter arms the programmatic-move guard before moving the map",
                guardSet >= 0 && setZoom > guardSet && setCenter > guardSet);
        assertTrue("chosen-place recenter releases the guard after the move settles",
                centerOn.contains("binding.pickerMap.post(() -> restoringMapCenter = false);"));
        assertTrue("reverse geocoding is skipped when keeping the chosen place",
                centerOn.contains("if (!keepChosenPlace) {\n            queueAddress();\n        }"));
        assertTrue("only the hand-pan recenter queues a fresh reverse-geocode lookup",
                centerOn.indexOf("queueAddress();") > centerOn.indexOf("if (!keepChosenPlace)"));

        String threeArg = methodBody(source, "private void centerOn(double latitude, double longitude, int zoom)");
        assertTrue("the locate-me recenter keeps reverse-geocoding the new center",
                threeArg.contains("centerOn(latitude, longitude, zoom, false);"));

        String onMapMoved = methodBody(source, "private void onMapMoved()");
        assertTrue("programmatic centering is ignored by the hand-pan handler",
                onMapMoved.contains("if (restoringMapCenter) {\n            return;\n        }"));
        assertTrue("a hand pan drops any reverse-geocode reply still in flight",
                onMapMoved.contains("reverseRequest.set(null);"));
    }

    @Test
    public void newerSearchOrMapMoveSupersedesStaleGeocoderReplies() throws Exception {
        String source = read("src/main/java/com/nexachat/feature/chat/map/ui/LocationPickerDialog.java");
        assertTrue(source.contains("private final SerialDisposable searchRequest = new SerialDisposable();"));
        assertTrue(source.contains("private final SerialDisposable reverseRequest = new SerialDisposable();"));

        String submitSearch = methodBody(source, "private void submitSearch()");
        assertTrue("search replaces the previous in-flight request",
                submitSearch.contains("searchRequest.set(mapsRepository.search("));
        assertFalse("search must not leave older replies live in the composite",
                submitSearch.contains("disposables.add(mapsRepository.search("));

        String loadAddress = methodBody(source, "private void loadAddress()");
        assertTrue("reverse geocoding replaces the previous in-flight request",
                loadAddress.contains("reverseRequest.set(mapsRepository.reverse("));
        assertFalse("reverse geocoding must not leave older replies live in the composite",
                loadAddress.contains("disposables.add(mapsRepository.reverse("));

        String onDestroyView = methodBody(source, "public void onDestroyView()");
        int cancelSearch = onDestroyView.indexOf("searchRequest.set(null);");
        int cancelReverse = onDestroyView.indexOf("reverseRequest.set(null);");
        int detachMap = onDestroyView.indexOf("onDetach();");
        assertTrue("teardown cancels both in-flight geocoder requests before detaching the map",
                cancelSearch >= 0 && cancelReverse > cancelSearch && detachMap > cancelReverse);
        assertFalse("no composite subscription is left to leak past view teardown",
                source.contains("CompositeDisposable"));
    }

    @Test
    public void failedSearchIsNotReportedAsNoPlacesFound() throws Exception {
        String source = read("src/main/java/com/nexachat/feature/chat/map/ui/LocationPickerDialog.java");
        String renderResult = methodBody(source, "private void renderSearchResult(");
        assertTrue("failed search renders the retryable failure copy",
                renderResult.contains("renderSearchFailure();"));
        assertFalse("results rendering only calls renderNoResults for an empty success list",
                renderResult.contains("renderNoResults()"));
        String submitSearch = methodBody(source, "private void submitSearch()");
        assertTrue("transport errors surface as a search failure, not an empty result",
                submitSearch.contains("ignored -> renderSearchFailure()"));
        String renderResults = methodBody(source, "private void renderResults(");
        assertTrue("an empty success list still reads as no places found",
                renderResults.contains("renderNoResults();"));

        String en = stringResource("values/strings.xml", "picker_search_failed");
        String vi = stringResource("values-vi/strings.xml", "picker_search_failed");
        assertFalse("English failure copy is present", en.isEmpty());
        assertFalse("Vietnamese failure copy is present", vi.isEmpty());
        assertNotEquals("failure copy is localized, not copied from English", en, vi);
        assertFalse("the picker still has its empty-results copy",
                stringResource("values/strings.xml", "picker_search_empty").isEmpty());
    }

    private static String stringResource(String relative, String key) throws Exception {
        String xml = read("src/main/res/" + relative);
        Matcher match = Pattern.compile(
                "<string name=\"" + Pattern.quote(key) + "\">(.*?)</string>", Pattern.DOTALL)
                .matcher(xml);
        return match.find() ? match.group(1) : "";
    }

    private static String methodBody(String source, String signature) {
        int start = source.indexOf(signature);
        assertTrue("missing method " + signature, start >= 0);
        int brace = source.indexOf('{', start);
        assertTrue("missing method body for " + signature, brace >= 0);
        int depth = 0;
        for (int index = brace; index < source.length(); index++) {
            char c = source.charAt(index);
            if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return source.substring(start, index + 1);
                }
            }
        }
        throw new AssertionError("Unbalanced body for " + signature);
    }

    private static String read(String relative) throws Exception {
        for (Path candidate : new Path[]{
                Path.of(relative),
                Path.of("android/app", relative),
                Path.of("app", relative)}) {
            if (Files.isRegularFile(candidate)) {
                return new String(Files.readAllBytes(candidate), StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("Missing " + relative);
    }
}
