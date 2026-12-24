package com.nexachat.feature.chat;

import org.junit.Test;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import javax.xml.parsers.DocumentBuilderFactory;
import java.nio.file.Path;
import static org.junit.Assert.*;
/** Structural checks for input growth and composer context in both orientations. */
public final class ChatComposerLayoutContractTest {
    private static final String ANDROID = "http://schemas.android.com/apk/res/android";
    private static final String APP = "http://schemas.android.com/apk/res-auto";

    private static Element view(String file, String id) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        NodeList nodes = factory.newDocumentBuilder().parse(Path.of("src/main/res", file).toFile())
                .getElementsByTagName("*");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element node = (Element) nodes.item(i);
            if (("@+id/" + id).equals(node.getAttributeNS(ANDROID, "id"))) return node;
        }
        throw new AssertionError("Missing " + id + " in " + file);
    }

    @Test public void incomingRowsReserveSenderSpaceAndWrapReactionsBeforeTheEdge() throws Exception {
        for (String type : new String[]{"text", "audio", "file", "image", "video"}) {
            String file = "layout/item_message_" + type + "_incoming.xml";
            assertEquals("@id/senderAvatar", view(file, "bubbleContainer")
                    .getAttributeNS(APP, "layout_constraintStart_toEndOf"));
            assertEquals("noHideDescendants", view(file, "senderAvatar")
                    .getAttributeNS(ANDROID, "importantForAccessibility"));
            assertEquals("true", view(file, "reactionsRow")
                    .getAttributeNS(APP, "layout_constrainedWidth"));
        }
    }

    @Test public void composerAllowsNewlinesAndGrowsWithinSixLines() throws Exception {
        Element input = view("layout/include_chat_composer_bar.xml", "messageInput");
        assertTrue(input.getAttributeNS(ANDROID, "inputType").contains("textMultiLine"));
        assertEquals("wrap_content", input.getAttributeNS(ANDROID, "layout_height"));
        assertEquals("6", input.getAttributeNS(ANDROID, "maxLines"));
        assertTrue(input.getAttributeNS(ANDROID, "imeOptions").contains("actionNone"));
    }

    @Test public void replyContextIsAdjacentToInputInBothOrientations() throws Exception {
        for (String dir : new String[]{"layout", "layout-land"}) {
            Element banner = view(dir + "/fragment_chat.xml", "replyEditBanner");
            assertEquals("@id/composerBar", banner.getAttributeNS(APP, "layout_constraintBottom_toTopOf"));
            Element error = view(dir + "/fragment_chat.xml", "chatError");
            assertEquals("@id/replyEditBanner", error.getAttributeNS(APP, "layout_constraintBottom_toTopOf"));
            Element unread = view(dir + "/fragment_chat.xml", "unreadBanner");
            assertEquals("@id/pinnedBanner", unread.getAttributeNS(APP, "layout_constraintTop_toBottomOf"));
        }
    }

    @Test public void warningLivesInTheSharedComposerInBothOrientations() throws Exception {
        Element warning = view("layout/include_chat_composer_bar.xml", "safetyWarning");
        assertEquals("polite", warning.getAttributeNS(ANDROID, "accessibilityLiveRegion"));
        assertEquals("gone", warning.getAttributeNS(ANDROID, "visibility"));
        for (String dir : new String[]{"layout", "layout-land"}) {
            assertEquals("@layout/include_chat_composer_bar",
                    view(dir + "/fragment_chat.xml", "composerBar").getAttribute("layout"));
        }
    }

    @Test public void forwardPickerHasBoundedListAndSelectionGate() throws Exception {
        Element list = view("layout/dialog_forward.xml", "forwardList");
        assertEquals("0dp", list.getAttributeNS(ANDROID, "layout_height"));
        assertEquals("1", list.getAttributeNS(ANDROID, "layout_weight"));
        assertEquals("false", view("layout/dialog_forward.xml", "forwardSend").getAttributeNS(ANDROID, "enabled"));
    }

    @Test public void shareToChatListFlexesInsideCappedSheetWithoutImeDoubleLift() throws Exception {
        Element list = view("layout/sheet_share_to_chat.xml", "shareChatList");
        assertEquals("0dp", list.getAttributeNS(ANDROID, "layout_height"));
        assertEquals("1", list.getAttributeNS(ANDROID, "layout_weight"));
        String sheet = new String(java.nio.file.Files.readAllBytes(Path.of(
                "src/main/java/com/nexachat/feature/feed/ui/ShareToChatBottomSheet.java")),
                java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(sheet.contains("ImeInsets.applySystemBarBottomPadding(view)"));
        assertFalse(sheet.contains("applySheetInsets("));
        assertTrue(sheet.contains("heightPixels * 0.8f"));
    }

    @Test public void scheduleDraftHasNamedLongPressAndOverflowEntry() throws Exception {
        String composer = new String(java.nio.file.Files.readAllBytes(Path.of(
                "src/main/java/com/nexachat/feature/chat/model/ChatComposer.java")),
                java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(composer.contains("TooltipCompat.setTooltipText"));
        assertTrue(composer.contains("ACTION_LONG_CLICK"));
        assertTrue(composer.contains("R.string.scheduled_editor_title"));
        assertTrue(composer.contains("void scheduleDraft()"));
        assertTrue(composer.contains(
                "if (binding == null || viewModel == null || viewModel.isEditing())"));
        String chat = new String(java.nio.file.Files.readAllBytes(Path.of(
                "src/main/java/com/nexachat/feature/chat/ui/ChatFragment.java")),
                java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(chat.contains("case SCHEDULE_DRAFT -> composer.scheduleDraft();"));
        assertTrue(chat.contains("viewModel != null && viewModel.isEditing()"));
    }

    @Test public void composerScheduleButtonIs48DpWithNamedCopyImmediatelyBeforeActionSlot()
            throws Exception {
        Element button = view("layout/include_chat_composer_bar.xml", "scheduleButton");
        assertEquals("ImageButton", button.getTagName());
        assertEquals("@dimen/min_touch_target", button.getAttributeNS(ANDROID, "layout_width"));
        assertEquals("@dimen/min_touch_target", button.getAttributeNS(ANDROID, "layout_height"));
        assertEquals("@string/scheduled_editor_title",
                button.getAttributeNS(ANDROID, "contentDescription"));
        assertEquals("@drawable/ic_schedule_send", button.getAttributeNS(ANDROID, "src"));
        assertEquals("?attr/colorPrimary", button.getAttributeNS(APP, "tint"));
        assertEquals("gone", button.getAttributeNS(ANDROID, "visibility"));

        Element root = view("layout/include_chat_composer_bar.xml", "composerRoot");
        Element inputRow = (Element) root.getElementsByTagName("LinearLayout").item(0);
        int scheduleIndex = -1;
        int slotIndex = -1;
        int childIndex = 0;
        for (int i = 0; i < inputRow.getChildNodes().getLength(); i++) {
            if (!(inputRow.getChildNodes().item(i) instanceof Element child)) {
                continue;
            }
            String id = child.getAttributeNS(ANDROID, "id");
            if ("@+id/scheduleButton".equals(id)) scheduleIndex = childIndex;
            if ("@+id/composerActionSlot".equals(id)) slotIndex = childIndex;
            childIndex++;
        }
        assertTrue("scheduleButton must exist in the composer action row", scheduleIndex >= 0);
        assertEquals("scheduleButton must sit directly before the Send/Mic slot",
                scheduleIndex + 1, slotIndex);
    }

    @Test public void composerScheduleButtonUsesPureRulesAndOpensEditorWithoutSending()
            throws Exception {
        String composer = new String(java.nio.file.Files.readAllBytes(Path.of(
                "src/main/java/com/nexachat/feature/chat/model/ChatComposer.java")),
                java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(composer.contains("ScheduleButtonRules.shouldShow("));
        assertTrue(composer.contains("binding.composerBar.scheduleButton.setOnClickListener"));
        assertTrue(composer.contains("updateScheduleButton(state);"));
        assertTrue(composer.contains("updateScheduleButton();"));
        assertTrue(composer.contains("binding.composerBar.scheduleButton.setVisibility("));
        assertTrue(composer.contains("binding.composerBar.scheduleButton.setEnabled("));
        assertTrue(composer.contains("binding.composerBar.scheduleButton,\n"
                + "                fragment.getString(R.string.scheduled_editor_title)"));
        int clickStart = composer.indexOf("binding.composerBar.scheduleButton.setOnClickListener");
        int clickEnd = composer.indexOf("messageInput.setOnEditorActionListener", clickStart);
        assertTrue(clickStart >= 0 && clickEnd > clickStart);
        String clickHandler = composer.substring(clickStart, clickEnd);
        assertTrue("schedule button opens the editor", clickHandler.contains("openScheduleSend();"));
        assertTrue("blank draft is a no-op", clickHandler.contains("hasSendableDraftText()"));
        assertFalse("schedule button must never send", clickHandler.contains("viewModel.send("));
        assertFalse("schedule button must not submit edits",
                clickHandler.contains("viewModel.submitEdit("));
    }
}
