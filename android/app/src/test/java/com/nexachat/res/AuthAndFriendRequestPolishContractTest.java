package com.nexachat.res;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Before;
import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
/**
 * UI-15 residual polish: auth screens stay tagline-free and friend-request
 * confirmations use a short title, actor sentence body, and a filled tonal
 * primary button over secondary text buttons.
 */
public final class AuthAndFriendRequestPolishContractTest {

    private static final String NS_ANDROID = "http://schemas.android.com/apk/res/android";

    private File resDir;

    @Before
    public void setUp() {
        File[] candidates = new File[] {
                new File("src/main/res"),
                new File("app/src/main/res"),
                new File("android/app/src/main/res"),
                new File("../app/src/main/res")
        };
        for (File candidate : candidates) {
            if (candidate.isDirectory()
                    && new File(candidate, "values/styles_nexachat.xml").isFile()) {
                resDir = candidate;
                return;
            }
        }
        throw new IllegalStateException("Could not locate res directory");
    }

    @Test
    public void authScreensDropTheMarketingTagline() throws Exception {
        for (String layout : List.of("layout/fragment_login.xml", "layout/fragment_register.xml")) {
            Document doc = parse(layout);
            assertNull(layout + " still shows authTagline", findById(doc, "authTagline"));
            String xml = new String(Files.readAllBytes(new File(resDir, layout).toPath()),
                    StandardCharsets.UTF_8);
            assertFalse(layout + " still references auth_tagline", xml.contains("auth_tagline"));
        }
        assertNull("values/strings.xml still defines auth_tagline",
                stringResource("values/strings.xml", "auth_tagline"));
        assertNull("values-vi/strings.xml still defines auth_tagline",
                stringResource("values-vi/strings.xml", "auth_tagline"));
    }

    @Test
    public void friendRequestDetailDialogUsesShortTitleActorBodyAndTonalAccept() throws Exception {
        String source = readSource("com/nexachat/feature/activity/ui/ActivityFragment.java");
        assertTrue("detail dialog must opt into the emphasized dialog overlay",
                source.contains("R.style.ThemeOverlay_NexaChat_MaterialAlertDialog_Emphasized"));
        assertTrue("detail dialog title must be the short friend-request label",
                source.contains(".setTitle(R.string.social_activity_alert_friend_request_title)"));
        assertFalse("detail dialog must not use the raw activity sentence as its title",
                source.contains(".setTitle(getString(R.string.activity_friend_request"));
        assertTrue("detail dialog body must name the actor",
                source.contains("getString(R.string.activity_friend_request, actor)"));
        assertTrue("detail dialog body must keep the contacts disclosure",
                source.contains("R.string.activity_friend_disclosure"));
        assertTrue("Accept stays the positive action",
                source.contains(".setPositiveButton(R.string.activity_friend_accept"));
        assertTrue("Decline stays the negative action",
                source.contains(".setNegativeButton(R.string.activity_friend_decline"));
        assertFalse("No duplicate Cancel beside Decline; outside/back dismisses",
                source.contains(".setNeutralButton("));
    }

    @Test
    public void hostFriendRequestAlertUsesEmphasizedPrimaryAction() throws Exception {
        String source = readSource("com/nexachat/core/ui/activity/NexaHostActivity.java");
        assertTrue("foreground alert must opt into the emphasized dialog overlay",
                source.contains("R.style.ThemeOverlay_NexaChat_MaterialAlertDialog_Emphasized"));
        assertTrue("foreground alert keeps the short request title",
                source.contains("R.string.social_activity_alert_friend_request_title"));
        assertTrue("foreground alert still routes View request to the activity center",
                source.contains("R.string.social_activity_alert_view_request"));
        assertTrue("foreground alert keeps Close as the secondary action",
                source.contains(".setNegativeButton(R.string.action_close, null)"));
    }

    @Test
    public void emphasizedDialogOverlayPromotesPositiveButtonToTonal() throws Exception {
        Document styles = parse("values/styles_nexachat.xml");
        Element overlay = findStyle(styles, "ThemeOverlay.NexaChat.MaterialAlertDialog.Emphasized");
        assertNotNull("missing emphasized dialog overlay", overlay);
        assertEquals("ThemeOverlay.NexaChat.MaterialAlertDialog", overlay.getAttribute("parent"));
        assertEquals("@style/Widget.NexaChat.Button.Tonal.Dialog",
                styleItem(overlay, "buttonBarPositiveButtonStyle"));

        Element tonalButton = findStyle(styles, "Widget.NexaChat.Button.Tonal.Dialog");
        assertNotNull("missing dialog tonal button style", tonalButton);
        assertEquals("Widget.NexaChat.Button.Tonal", tonalButton.getAttribute("parent"));
        assertEquals("@style/ShapeAppearance.NexaChat.Button",
                styleItem(tonalButton, "shapeAppearance"));
        assertEquals("@dimen/space_md", styleItem(tonalButton, "android:paddingLeft"));
        assertEquals("@dimen/space_md", styleItem(tonalButton, "android:paddingRight"));

        Element tonal = findStyle(styles, "Widget.NexaChat.Button.Tonal");
        assertNotNull("missing shared tonal button style", tonal);
        assertEquals("?attr/colorPrimaryContainer", styleItem(tonal, "backgroundTint"));
        assertEquals("?attr/colorOnPrimaryContainer", styleItem(tonal, "android:textColor"));
        assertEquals("@dimen/min_touch_target", styleItem(tonal, "android:minHeight"));
    }

    @Test
    public void friendRequestCopyExistsInBothLocales() throws Exception {
        assertEquals("Friend request",
                stringResource("values/strings.xml", "social_activity_alert_friend_request_title"));
        assertEquals("Lời mời kết bạn",
                stringResource("values-vi/strings.xml", "social_activity_alert_friend_request_title"));
        assertTrue(stringResource("values/strings.xml", "activity_friend_request").contains("%1$s"));
        assertTrue(stringResource("values-vi/strings.xml", "activity_friend_request").contains("%1$s"));
    }

    private Document parse(String relative) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        return factory.newDocumentBuilder().parse(new File(resDir, relative));
    }

    private String readSource(String relative) throws Exception {
        for (File candidate : List.of(
                new File("src/main/java/" + relative),
                new File("app/src/main/java/" + relative),
                new File("android/app/src/main/java/" + relative),
                new File("../app/src/main/java/" + relative))) {
            if (candidate.isFile()) {
                return new String(Files.readAllBytes(candidate.toPath()), StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("Missing source " + relative);
    }

    private static Element findById(Document doc, String id) {
        NodeList nodes = doc.getElementsByTagName("*");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element el = (Element) nodes.item(i);
            if (("@+id/" + id).equals(el.getAttributeNS(NS_ANDROID, "id"))) {
                return el;
            }
        }
        return null;
    }

    private static Element findStyle(Document doc, String name) {
        NodeList nodes = doc.getElementsByTagName("style");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element style = (Element) nodes.item(i);
            if (name.equals(style.getAttribute("name"))) {
                return style;
            }
        }
        return null;
    }

    private static String styleItem(Element style, String name) {
        NodeList items = style.getElementsByTagName("item");
        for (int i = 0; i < items.getLength(); i++) {
            Element item = (Element) items.item(i);
            if (name.equals(item.getAttribute("name"))) {
                return item.getTextContent().trim();
            }
        }
        throw new AssertionError("Missing style item " + name + " in " + style.getAttribute("name"));
    }

    private String stringResource(String valuesFile, String name) throws Exception {
        Document doc = parse(valuesFile);
        NodeList nodes = doc.getElementsByTagName("string");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element node = (Element) nodes.item(i);
            if (name.equals(node.getAttribute("name"))) {
                return node.getTextContent().trim();
            }
        }
        return null;
    }
}
