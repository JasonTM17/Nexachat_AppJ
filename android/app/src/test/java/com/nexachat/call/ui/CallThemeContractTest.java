package com.nexachat.call.ui;

import org.junit.Test;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import javax.xml.parsers.DocumentBuilderFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
/** CallActivity uses Material buttons; the call theme must descend from Material Components. */
public final class CallThemeContractTest {

    @Test
    public void callThemeParentsMaterial3() throws Exception {
        String day = new String(
                Files.readAllBytes(Path.of("src/main/res/values/styles_call.xml")),
                StandardCharsets.UTF_8);
        String night = new String(
                Files.readAllBytes(Path.of("src/main/res/values-night/styles_call.xml")),
                StandardCharsets.UTF_8);
        assertTrue(day.contains("parent=\"Theme.Material3.DayNight.NoActionBar\""));
        assertTrue(night.contains("parent=\"Theme.Material3.DayNight.NoActionBar\""));
    }

    @Test
    public void callThemeUsesTheAppFont() throws Exception {
        String day = new String(
                Files.readAllBytes(Path.of("src/main/res/values/styles_call.xml")),
                StandardCharsets.UTF_8);
        String night = new String(
                Files.readAllBytes(Path.of("src/main/res/values-night/styles_call.xml")),
                StandardCharsets.UTF_8);
        assertTrue("call theme must render text in Inter",
                day.contains("android:fontFamily\">@font/inter"));
        assertTrue("call night theme must render text in Inter",
                night.contains("android:fontFamily\">@font/inter"));
    }

    /**
     * The call scene is always dark, so night mode must keep the same high-contrast
     * role mappings as day instead of reverting to the old avatar/end-button fills.
     */
    @Test
    public void callThemeRolesAndDialogOverlayMatchBetweenDayAndNight() throws Exception {
        Map<String, String> dayTheme = styleItems("values/styles_call.xml", "Theme.NexaChat.Call");
        Map<String, String> nightTheme = styleItems("values-night/styles_call.xml", "Theme.NexaChat.Call");
        assertEquals("night Theme.NexaChat.Call must mirror every day role",
                dayTheme, nightTheme);
        for (Map<String, String> theme : List.of(dayTheme, nightTheme)) {
            assertEquals("@color/call_dialog_action", theme.get("colorPrimary"));
            assertEquals("@color/nexa_call_surface", theme.get("colorOnPrimary"));
            assertEquals("@color/call_action_decline_text", theme.get("colorError"));
            assertEquals("@color/nexa_call_surface", theme.get("colorOnError"));
        }
        assertEquals(styleItems("values/styles_call.xml", "ThemeOverlay.NexaChat.Call.MaterialAlertDialog"),
                styleItems("values-night/styles_call.xml", "ThemeOverlay.NexaChat.Call.MaterialAlertDialog"));
    }

    private static Map<String, String> styleItems(String relative, String styleName) throws Exception {
        NodeList styles = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(Path.of("src/main/res", relative).toFile())
                .getElementsByTagName("style");
        Map<String, String> items = new HashMap<>();
        boolean found = false;
        for (int i = 0; i < styles.getLength(); i++) {
            Element style = (Element) styles.item(i);
            if (!styleName.equals(style.getAttribute("name"))) continue;
            found = true;
            NodeList children = style.getElementsByTagName("item");
            for (int j = 0; j < children.getLength(); j++) {
                Element item = (Element) children.item(j);
                items.put(item.getAttribute("name"), item.getTextContent().trim());
            }
        }
        assertTrue(relative + " missing style " + styleName, found);
        return items;
    }
}
