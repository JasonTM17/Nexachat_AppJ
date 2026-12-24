package com.nexachat.feature.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
/**
 * Layout/source contract for the 200% font chat header fix: the toolbar must be
 * able to grow when the title/presence wrap, the action rail stays 48dp-tappable,
 * and secondary actions moved off the bar remain reachable in overflow.
 */
public final class ChatToolbarLargeTypeLayoutContractTest {

    private static final String ANDROID = "http://schemas.android.com/apk/res/android";
    private static final String APP = "http://schemas.android.com/apk/res-auto";

    @Test
    public void languagePickerRowsCanWrapWithoutLosingTheTouchTarget() throws Exception {
        Element row = parse("src/main/res/layout/item_chat_language.xml").getDocumentElement();
        assertEquals("wrap_content", row.getAttributeNS(ANDROID, "layout_height"));
        assertEquals("@dimen/min_touch_target", row.getAttributeNS(ANDROID, "minHeight"));
        assertFalse(row.hasAttributeNS(ANDROID, "maxLines"));
        assertFalse(row.hasAttributeNS(ANDROID, "singleLine"));
    }

    @Test
    public void chatToolbarGrowsWithWrappedPresenceAndKeepsTouchTargets() throws Exception {
        for (String directory : new String[]{"layout", "layout-land"}) {
            Document doc = parse("src/main/res/" + directory + "/fragment_chat.xml");
            Element toolbar = findById(doc, "chatToolbar");
            assertEquals(directory + " toolbar must grow for wrapped title/presence",
                    "wrap_content", toolbar.getAttributeNS(ANDROID, "layout_height"));
            assertFalse(directory + " toolbar must keep end margin for the actions rail",
                    toolbar.getAttributeNS(APP, "titleMarginEnd").isEmpty());
            Element actions = findById(doc, "chatToolbarActions");
            assertEquals("@id/chatToolbarTrailingBarrier",
                    toolbar.getAttributeNS(APP, "layout_constraintEnd_toStartOf"));
            assertTrue(directory + " actions rail must stay scrollable",
                    actions.getTagName().endsWith("HorizontalScrollView"));
            for (String id : new String[]{"callButton", "videoCallButton", "askButton", "moreButton"}) {
                Element button = findById(doc, id);
                assertEquals(directory + " " + id + " min touch target width",
                        "@dimen/min_touch_target", button.getAttributeNS(ANDROID, "layout_width"));
                assertEquals(directory + " " + id + " min touch target height",
                        "@dimen/min_touch_target", button.getAttributeNS(ANDROID, "layout_height"));
            }
        }
    }

    @Test
    public void chatFragmentWiresLargeTypePolicyAndKeepsVideoCallReachable() throws Exception {
        String source = read("src/main/java/com/nexachat/feature/chat/ui/ChatFragment.java");
        assertTrue("title wrapping must follow the large-type policy",
                source.contains("ChatToolbarPolicy.toolbarTextMaxLines("));
        assertTrue("video call visibility must follow the large-type policy",
                source.contains("videoCallToolbarAvailable(toolbarWidthDp, toolbarFontScale)"));
        assertTrue("Ask visibility must follow the font-scale-aware policy",
                source.contains("state.isE2eeEnabled(), toolbarWidthDp, toolbarFontScale"));
        String menu = read("src/main/java/com/nexachat/feature/chat/model/ChatMenuPolicy.java");
        assertTrue("demoted video call must remain reachable in overflow",
                menu.contains("new Item(R.string.cd_video_call, Action.VIDEO_CALL)")
                        && source.contains("case VIDEO_CALL -> startCall(CallMediaType.VIDEO)")
                        && source.contains("onChatMenuItemSelected(items.get(which).action(), flags)"));
        assertTrue("overflow must only demote video call when the policy asks",
                source.contains("ChatToolbarPolicy.videoCallInOverflow("));
        assertFalse("the old hidden-presence fallback must be gone",
                source.contains("compactPresence"));
    }

    private static Document parse(String relative) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        return factory.newDocumentBuilder().parse(locate(relative));
    }

    private static Element findById(Document document, String id) {
        NodeList nodes = document.getElementsByTagName("*");
        for (int index = 0; index < nodes.getLength(); index++) {
            Element node = (Element) nodes.item(index);
            if (("@+id/" + id).equals(node.getAttributeNS(ANDROID, "id"))) {
                return node;
            }
        }
        throw new AssertionError("Missing view " + id);
    }

    private static String read(String relative) throws Exception {
        return new String(Files.readAllBytes(locate(relative).toPath()),
                StandardCharsets.UTF_8).replace("\r\n", "\n");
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
