package com.nexachat.feature.chat.map;

import static org.junit.Assert.assertTrue;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;
/**
 * Rotation of the map picker keeps the chosen place, resolved address, map
 * center and geocoder availability, and does not auto-center or reset the
 * address hint again.
 */
public final class LocationPickerRotationContractTest {

    @Test
    public void pickerSavesItsSelectionAndSkipsAutoCenterOnRestore() throws Exception {
        String source = read("com/nexachat/feature/chat/map/ui/LocationPickerDialog.java");
        for (String key : new String[]{
                "STATE_CHOSEN_PLACE", "STATE_RESOLVED_ADDRESS", "STATE_ADDRESS_FALLBACK",
                "STATE_GEOCODER_AVAILABLE", "STATE_CENTERED_ON_USER",
                "STATE_HAS_MAP_CENTER", "STATE_MAP_LAT", "STATE_MAP_LON", "STATE_MAP_ZOOM"}) {
            assertTrue("picker state key must exist: " + key, source.contains(key));
        }

        String onSave = methodBody(source, "public void onSaveInstanceState(");
        assertTrue(onSave.contains("outState.putString(STATE_CHOSEN_PLACE, chosenPlaceLabel)"));
        assertTrue(onSave.contains("outState.putString(STATE_RESOLVED_ADDRESS, resolvedAddress)"));
        assertTrue(onSave.contains("outState.putBoolean(STATE_GEOCODER_AVAILABLE, geocoderAvailable)"));
        assertTrue(onSave.contains("outState.putBoolean(STATE_CENTERED_ON_USER, centeredOnUser)"));
        assertTrue(onSave.contains("outState.putDouble(STATE_MAP_LAT"));
        assertTrue(onSave.contains("outState.putDouble(STATE_MAP_LON"));
        assertTrue(onSave.contains("outState.putDouble(STATE_MAP_ZOOM"));

        String onViewCreated = methodBody(source, "public void onViewCreated(");
        assertTrue(onViewCreated.contains("savedInstanceState.getString(STATE_CHOSEN_PLACE)"));
        assertTrue(onViewCreated.contains("savedInstanceState.getString(STATE_RESOLVED_ADDRESS)"));
        assertTrue(onViewCreated.contains("savedInstanceState.getBoolean(STATE_GEOCODER_AVAILABLE"));
        assertTrue(onViewCreated.contains("savedInstanceState.getDouble(STATE_MAP_LAT)"));
        assertTrue(onViewCreated.contains("savedInstanceState.getDouble(STATE_MAP_LON)"));
        assertTrue(onViewCreated.contains("renderRestoredAddress("));

        int autoCenter = onViewCreated.indexOf("shouldAutoCenterOnOpen(endToEndEncrypted, restored)");
        int centerCall = onViewCreated.indexOf("centerOnUser(false)");
        assertTrue("auto-center must be gated by the restored-state rule",
                autoCenter >= 0 && centerCall > autoCenter);
        assertTrue("no unconditional hint reset may run before restore handling",
                onViewCreated.indexOf("R.string.picker_center_hint") > onViewCreated.indexOf("renderRestoredAddress("));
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
                Path.of("src/main/java", relative),
                Path.of("app/src/main/java", relative),
                Path.of("android/app/src/main/java", relative)}) {
            if (Files.isRegularFile(candidate)) {
                return new String(Files.readAllBytes(candidate), StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("Missing " + relative);
    }
}
