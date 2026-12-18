package com.nexachat.res;

import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/** A-6: clickable text/avatar tap targets must expose pressed (ripple) feedback. */
public final class InteractionFeedbackContractTest {
    private static final String ANDROID = "http://schemas.android.com/apk/res/android";

    @Test
    public void activeNowViewAllHasRippleBackground() throws Exception {
        Element viewAll = byId("layout/fragment_inbox.xml", "@+id/activeNowViewAll");
        assertTrue("activeNowViewAll needs a selectable ripple background",
                viewAll.getAttributeNS(ANDROID, "background")
                        .contains("selectableItemBackground"));
    }

    @Test
    public void chatHeaderAvatarHitHasRippleInBothOrientations() throws Exception {
        for (String layout : new String[] {"layout/fragment_chat.xml", "layout-land/fragment_chat.xml"}) {
            Element hit = byId(layout, "@+id/chatHeaderAvatarHit");
            String ripple = hit.getAttributeNS(ANDROID, "foreground");
            assertTrue(layout + " chatHeaderAvatarHit needs a foreground ripple",
                    ripple.contains("selectableItemBackground"));
        }
    }

    @Test
    public void clickableAvatarsGetAForegroundRippleWithoutTouchingBackground() throws Exception {
        String source = read("src/main/java/com/nexachat/core/ui/components/AvatarView.java");
        assertTrue("AvatarView must react when clickable state changes",
                source.contains("public void setClickable(boolean clickable)"));
        assertTrue("clickable avatars use the theme borderless ripple as foreground",
                source.contains("selectableItemBackgroundBorderless")
                        && source.contains("setForeground(ContextCompat.getDrawable"));
        assertTrue("non-clickable avatars must not install a ripple",
                source.contains("syncClickRipple(isClickable())")
                        && source.contains("setForeground(null)"));
        assertTrue("normal avatar rendering keeps its oval background",
                source.contains("setBackground(avatarCircleDrawable)"));
    }

    private static Element byId(String layoutRelative, String id) throws Exception {
        File root = new File("src/main/res");
        if (!root.isDirectory()) root = new File("app/src/main/res");
        var factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        Document doc = factory.newDocumentBuilder()
                .parse(new File(root, layoutRelative));
        NodeList nodes = doc.getElementsByTagName("*");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element e = (Element) nodes.item(i);
            if (id.equals(e.getAttributeNS(ANDROID, "id"))) {
                return e;
            }
        }
        throw new AssertionError("Missing " + id + " in " + layoutRelative);
    }

    private static String read(String relative) throws Exception {
        for (String prefix : new String[] {"", "android/app/", "app/"}) {
            File candidate = new File(prefix + relative);
            if (candidate.isFile()) {
                return new String(Files.readAllBytes(candidate.toPath()), StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("Could not locate " + relative);
    }
}
