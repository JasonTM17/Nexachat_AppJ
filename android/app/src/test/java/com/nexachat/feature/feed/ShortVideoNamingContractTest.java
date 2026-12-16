package com.nexachat.feature.feed;

import static org.junit.Assert.assertEquals;

import java.io.File;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * Pins the visible short-video name across the bottom navigation and the
 * short-video screen toolbar: both locales must say "Short videos"/"Video ngắn",
 * matching the Web client and {@code strings_short_video.xml}.
 */
public final class ShortVideoNamingContractTest {

    @Test
    public void bottomNavUsesTheShortVideosLabelInBothLocales() throws Exception {
        Element navItem = shortVideoNavItem();
        assertEquals("@string/nav_tab_reels", navItem.getAttribute("android:title"));

        assertEquals("Short videos", stringValue("src/main/res/values/strings.xml", "nav_tab_reels"));
        assertEquals("Video ngắn", stringValue("src/main/res/values-vi/strings.xml", "nav_tab_reels"));
        // The tab title and the short-video screen title must never drift apart.
        assertEquals(stringValue("src/main/res/values/strings_short_video.xml", "short_video_title"),
                stringValue("src/main/res/values/strings.xml", "nav_tab_reels"));
        assertEquals(stringValue("src/main/res/values-vi/strings_short_video.xml", "short_video_title"),
                stringValue("src/main/res/values-vi/strings.xml", "nav_tab_reels"));
    }

    private static Element shortVideoNavItem() throws Exception {
        Document menu = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(locate("src/main/res/menu/menu_bottom_nav.xml"));
        NodeList items = menu.getElementsByTagName("item");
        for (int index = 0; index < items.getLength(); index++) {
            Element item = (Element) items.item(index);
            if (item.getAttribute("android:id").endsWith("/shortVideoFragment")) {
                return item;
            }
        }
        throw new AssertionError("menu_bottom_nav.xml is missing the short-video tab");
    }

    private static String stringValue(String relative, String name) throws Exception {
        Document strings = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(locate(relative));
        NodeList nodes = strings.getElementsByTagName("string");
        for (int index = 0; index < nodes.getLength(); index++) {
            Element node = (Element) nodes.item(index);
            if (name.equals(node.getAttribute("name"))) {
                return node.getTextContent().trim();
            }
        }
        throw new AssertionError("Missing string " + name + " in " + relative);
    }

    private static File locate(String relative) {
        File[] candidates = {
                new File(relative),
                new File("app/" + relative),
                new File("android/app/" + relative),
                new File("../app/" + relative)
        };
        for (File candidate : candidates) {
            if (candidate.isFile()) {
                return candidate;
            }
        }
        throw new AssertionError("Could not locate " + relative);
    }
}
