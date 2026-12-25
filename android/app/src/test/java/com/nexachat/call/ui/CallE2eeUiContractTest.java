package com.nexachat.call.ui;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import javax.xml.parsers.DocumentBuilderFactory;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
/** Source/layout contract for the call E2EE badge and its render path. */
public final class CallE2eeUiContractTest {
    @Test
    public void callLayoutsContainHiddenCenterBadgeAndHeaderBadgeInBothOrientations() throws Exception {
        for (String dir : new String[] {"layout", "layout-land"}) {
            Element center = byId(Path.of("src/main/res", dir, "activity_call.xml"),
                    "call_e2ee_badge_center");
            assertNotNull(dir + " must declare the center E2EE badge", center);
            assertEquals(dir + " center badge uses the shared style",
                    "@style/Widget.NexaChat.CallE2eeBadge", center.getAttribute("style"));
            assertEquals(dir + " center badge stays hidden until E2EE is active",
                    "gone", visibilityOf(center, "Widget.NexaChat.CallE2eeBadge"));
            assertEquals(dir + " center badge is centered",
                    "center_horizontal", center.getAttribute("android:layout_gravity"));
        }

        Element header = byId(Path.of("src/main/res/layout/view_call_video_header.xml"),
                "call_e2ee_badge_header");
        assertNotNull("video header must declare its own E2EE badge", header);
        assertEquals("@style/Widget.NexaChat.CallE2eeBadge", header.getAttribute("style"));
        assertEquals("gone", visibilityOf(header, "Widget.NexaChat.CallE2eeBadge"));

        Element style = style(Path.of("src/main/res/values/styles_call.xml"),
                "Widget.NexaChat.CallE2eeBadge");
        assertNotNull(style);
        assertEquals("@drawable/ic_call_e2ee_lock", item(style, "android:drawableStart"));
        assertEquals("@dimen/space_xs", item(style, "android:drawablePadding"));
        assertEquals("@style/TextAppearance.NexaChat.BodySmall", item(style, "android:textAppearance"));
        assertEquals("gone", item(style, "android:visibility"));
        // Badge text must wrap instead of truncating the SAS on large fonts.
        assertEquals("", item(style, "android:maxLines"));
        assertEquals("", item(style, "android:ellipsize"));

        assertTrue(Files.exists(Path.of("src/main/res/drawable/ic_call_e2ee_lock.xml")));
    }

    @Test
    public void badgeStringsExistInBothLocalesWithVerificationCodePlaceholder() throws Exception {
        String en = readString("values/strings_call.xml", "call_e2ee_badge");
        String vi = readString("values-vi/strings_call.xml", "call_e2ee_badge");
        assertEquals("End-to-end encrypted · %1$s", en);
        assertEquals("Mã hóa đầu cuối · %1$s", vi);
        assertEquals("End-to-end encrypted",
                readString("values/strings_call.xml", "call_e2ee_badge_generic"));
        assertEquals("Mã hóa đầu cuối",
                readString("values-vi/strings_call.xml", "call_e2ee_badge_generic"));
        assertTrue(readString("values/strings_call.xml", "call_failure_e2ee_reason").length() > 0);
        assertTrue(readString("values-vi/strings_call.xml", "call_failure_e2ee_reason").length() > 0);
    }

    @Test
    public void callActivityRendersBadgeFromPolicyAndHidesItForIdleCalls() throws Exception {
        String source = Files.readString(
                Path.of("src/main/java/com/nexachat/call/ui/CallActivity.java"),
                StandardCharsets.UTF_8);
        assertTrue(source.contains("e2eeBadgeCenter = findViewById(R.id.call_e2ee_badge_center);"));
        assertTrue(source.contains("e2eeBadgeHeader = findViewById(R.id.call_e2ee_badge_header);"));
        assertTrue(source.contains("CallE2eeBadgePolicy.placement(session, showVideoHeader)"));
        assertTrue(source.contains("renderE2eeBadge(null, false);"));
        assertTrue(source.contains("R.string.call_e2ee_badge, code.trim()"));
        assertTrue(source.contains("R.string.call_e2ee_badge_generic"));
    }

    private static Element byId(Path layout, String id) throws Exception {
        NodeList views = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(layout.toFile()).getElementsByTagName("*");
        for (int index = 0; index < views.getLength(); index++) {
            Element element = (Element) views.item(index);
            if (("@+id/" + id).equals(element.getAttribute("android:id"))) return element;
        }
        return null;
    }

    private static Element style(Path stylesPath, String name) throws Exception {
        NodeList styles = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(stylesPath.toFile()).getElementsByTagName("style");
        for (int index = 0; index < styles.getLength(); index++) {
            Element element = (Element) styles.item(index);
            if (name.equals(element.getAttribute("name"))) return element;
        }
        return null;
    }

    private static String item(Element style, String name) {
        NodeList items = style.getElementsByTagName("item");
        for (int index = 0; index < items.getLength(); index++) {
            Element element = (Element) items.item(index);
            if (name.equals(element.getAttribute("name"))) return element.getTextContent().trim();
        }
        return "";
    }

    private static String visibilityOf(Element view, String styleName) throws Exception {
        String inline = view.getAttribute("android:visibility");
        if (!inline.isEmpty()) return inline;
        Element style = style(Path.of("src/main/res/values/styles_call.xml"), styleName);
        return style == null ? "" : item(style, "android:visibility");
    }

    private static String readString(String file, String name) throws Exception {
        NodeList strings = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(Path.of("src/main/res", file).toFile()).getElementsByTagName("string");
        for (int index = 0; index < strings.getLength(); index++) {
            Element element = (Element) strings.item(index);
            if (name.equals(element.getAttribute("name"))) return element.getTextContent();
        }
        throw new AssertionError("Missing string " + name + " in " + file);
    }
}
