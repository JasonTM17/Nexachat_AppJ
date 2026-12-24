package com.nexachat.res;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import java.io.File;
import java.util.List;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Before;
import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
/**
 * Verifies Phase 5 UI/UX layout, theme attribute, scroll container, toolbar, and
 * empty-state FAB clearance invariants across NexaChat Android resources.
 */
public final class Phase5UiUxContractsTest {

    private static final String NS_ANDROID = "http://schemas.android.com/apk/res/android";
    private static final String NS_APP = "http://schemas.android.com/apk/res-auto";
    private static final String NESTED_SCROLL_VIEW = "androidx.core.widget.NestedScrollView";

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
            if (candidate.isDirectory() && new File(candidate, "values/styles_nexachat.xml").isFile()) {
                resDir = candidate;
                return;
            }
        }
        throw new IllegalStateException("Could not locate res directory");
    }

    @Test
    public void longAuthLabelsCanWrapAtLargeFontSizes() throws Exception {
        for (String[] field : List.of(
                new String[] {"register", "confirmPassword", "auth_confirm_password_label"},
                new String[] {"forgot_password", "forgotPhone", "auth_login_identifier_label"},
                new String[] {"forgot_password", "forgotConfirmPassword", "auth_confirm_password_label"})) {
            Document doc = parse("layout/fragment_" + field[0] + ".xml");
            Element label = findById(doc, field[1] + "Label");
            assertNotNull(field[1] + " must have a separate label", label);
            assertEquals("@id/" + field[1] + "Input", label.getAttributeNS(NS_ANDROID, "labelFor"));
            assertEquals("@string/" + field[2], label.getAttributeNS(NS_ANDROID, "text"));
            assertEquals("wrap_content", label.getAttributeNS(NS_ANDROID, "layout_height"));
            assertEquals("", label.getAttributeNS(NS_ANDROID, "maxLines"));
            assertEquals("false", findById(doc, field[1] + "Layout").getAttributeNS(NS_APP, "hintEnabled"));
        }
    }

    @Test
    public void authFormsEnforceTabletMaxWidthViaConstraintLayout() throws Exception {
        List<String[]> forms = List.of(
                new String[] {"layout/fragment_login.xml", "contentColumn"},
                new String[] {"layout/fragment_register.xml", "registerColumn"},
                new String[] {"layout/fragment_forgot_password.xml", "forgotColumn"},
                new String[] {"layout/fragment_complete_profile.xml", "completeProfileColumn"}
        );
        for (String[] pair : forms) {
            Document doc = parse(pair[0]);
            Element column = findById(doc, pair[1]);
            assertNotNull(pair[0] + " missing #" + pair[1], column);
            assertEquals(pair[0] + " column must use 0dp constraint width",
                    "0dp", column.getAttributeNS(NS_ANDROID, "layout_width"));
            assertEquals(pair[0] + " column must enforce auth_form_max_width via constraint",
                    "@dimen/auth_form_max_width",
                    column.getAttributeNS(NS_APP, "layout_constraintWidth_max"));
            assertEquals(pair[0] + " LinearLayout must not rely on ignored android:maxWidth",
                    "", column.getAttributeNS(NS_ANDROID, "maxWidth"));
        }
        Element email = findById(parse("layout/fragment_complete_profile.xml"), "completeProfileEmail");
        assertNotNull(email);
        assertEquals("2", email.getAttributeNS(NS_ANDROID, "maxLines"));
    }

    @Test
    public void stylesBindSurfaceAndTonalTokensThroughThemeAttrsForAmoled() throws Exception {
        Document styles = parse("values/styles_nexachat.xml");
        assertEquals("?attr/colorSurfaceContainerHigh",
                styleItem(styles, "Widget.NexaChat.TextInputLayout", "boxBackgroundColor"));
        assertEquals("?attr/colorSurfaceContainerLowest",
                styleItem(styles, "Widget.NexaChat.TextInputLayout.Dialog", "boxBackgroundColor"));
        assertEquals("?attr/colorPrimary",
                styleItem(styles, "Widget.NexaChat.Button.Outlined", "strokeColor"));
        assertEquals("?attr/colorPrimaryContainer",
                styleItem(styles, "Widget.NexaChat.Button.Tonal", "backgroundTint"));
        assertEquals("?attr/colorOnPrimaryContainer",
                styleItem(styles, "Widget.NexaChat.Button.Tonal", "android:textColor"));
        assertEquals("?attr/colorPrimary",
                styleItem(styles, "Widget.NexaChat.TabLayout", "tabIndicatorColor"));
    }

    @Test
    public void sheetsAndDialogsProvideScrollableContainers() throws Exception {
        for (String sheet : List.of(
                "layout/sheet_attachment_picker.xml",
                "layout/sheet_author_profile.xml",
                "layout/sheet_report.xml",
                "layout/sheet_shared_content.xml",
                "layout/sheet_streak_milestone.xml")) {
            Document doc = parse(sheet);
            assertTrue(sheet + " must wrap content in NestedScrollView",
                    doc.getElementsByTagName(NESTED_SCROLL_VIEW).getLength() > 0);
        }
        Document dialog = parse("layout/dialog_conversation_settings.xml");
        assertEquals("ScrollView", dialog.getDocumentElement().getTagName());
    }

    @Test
    public void conversationSettingsRowsSurviveNarrowWidthsAndLargeFonts() throws Exception {
        Document doc = parse("layout/dialog_conversation_settings.xml");

        Element label = findById(doc, "translateLangLabel");
        Element value = findById(doc, "translateLangValue");
        assertNotNull("translate language label", label);
        assertNotNull("translate language value", value);
        Element textColumn = (Element) label.getParentNode();
        assertEquals("LinearLayout", textColumn.getTagName());
        assertEquals("label and value must share a vertical column",
                "vertical", textColumn.getAttributeNS(NS_ANDROID, "orientation"));
        assertTrue("value must sit under the label", value.getParentNode() == textColumn);
        for (Element text : List.of(label, value)) {
            assertEquals("the text column must own its width",
                    "match_parent", text.getAttributeNS(NS_ANDROID, "layout_width"));
            assertEquals("long localized values must not squeeze the label",
                    "", text.getAttributeNS(NS_ANDROID, "layout_weight"));
        }

        Element actions = findById(doc, "wallpaperActions");
        assertNotNull("wallpaper actions container", actions);
        assertEquals("stack the wallpaper actions so neither button can be starved",
                "vertical", actions.getAttributeNS(NS_ANDROID, "orientation"));
        for (String id : List.of("wallpaperCustomPhotoButton", "wallpaperResetButton")) {
            Element button = findById(doc, id);
            assertNotNull(id, button);
            assertEquals(id + " must use the full row at 320 dp",
                    "match_parent", button.getAttributeNS(NS_ANDROID, "layout_width"));
            assertEquals(id + " must keep the label wrap-able at 200% font",
                    "wrap_content", button.getAttributeNS(NS_ANDROID, "layout_height"));
            assertEquals(id + " must not share horizontal weight",
                    "", button.getAttributeNS(NS_ANDROID, "layout_weight"));
        }
    }

    @Test
    public void emptyStatesClearFabsAndInboxChipsMinimizeFadingEdgeClip() throws Exception {
        for (String[] pair : List.of(
                new String[] {"layout/fragment_inbox.xml", "emptyState"},
                new String[] {"layout/fragment_public_feed.xml", "feedEmpty"},
                new String[] {"layout/fragment_poll.xml", "pollEmpty"},
                new String[] {"layout/fragment_reminder.xml", "reminderEmpty"})) {
            Element empty = findById(parse(pair[0]), pair[1]);
            assertNotNull(pair[0] + " missing #" + pair[1], empty);
            assertEquals("@dimen/fab_clearance",
                    empty.getAttributeNS(NS_ANDROID, "paddingBottom"));
        }
        Document inbox = parse("layout/fragment_inbox.xml");
        Element scroll = findById(inbox, "inboxFilterScroll");
        assertEquals("8dp", scroll.getAttributeNS(NS_ANDROID, "fadingEdgeLength"));
        assertEquals("12dp", scroll.getAttributeNS(NS_ANDROID, "paddingHorizontal"));
        Element chips = findById(inbox, "inboxFilterChips");
        assertEquals("@dimen/space_xs", chips.getAttributeNS(NS_APP, "chipSpacingHorizontal"));
    }

    @Test
    public void chatToolbarsAvoidTrailingBadgesAndReclaimNavigationInset() throws Exception {
        for (String layout : List.of("layout/fragment_chat.xml", "layout-land/fragment_chat.xml")) {
            Document doc = parse(layout);
            Element barrier = findById(doc, "chatToolbarTrailingBarrier");
            assertNotNull(layout + " missing chatToolbarTrailingBarrier", barrier);
            Element toolbar = findById(doc, "chatToolbar");
            assertNotNull(toolbar);
            assertEquals("@dimen/min_touch_target",
                    toolbar.getAttributeNS(NS_APP, "contentInsetStartWithNavigation"));
            assertEquals("@id/chatToolbarTrailingBarrier",
                    toolbar.getAttributeNS(NS_APP, "layout_constraintEnd_toStartOf"));
            assertFalse(toolbar.getAttributeNS(NS_APP, "titleMarginEnd").isEmpty());
        }
    }

    @Test
    public void inboxPreviewBannersAndTextMessageImagesHonorPolishContracts() throws Exception {
        Document inboxItem = parse("layout/item_inbox_conversation.xml");
        Element preview = findById(inboxItem, "preview");
        assertNotNull(preview);
        assertEquals("@dimen/space_xs", preview.getAttributeNS(NS_ANDROID, "layout_marginStart"));
        assertEquals("0dp", preview.getAttributeNS(NS_APP, "layout_goneMarginStart"));

        Document replyBanner = parse("layout/include_chat_reply_edit_banner.xml");
        Element accentBar = findById(replyBanner, "replyAccentBar");
        assertNotNull(accentBar);
        assertEquals("32dp", accentBar.getAttributeNS(NS_ANDROID, "minHeight"));
        Element replyPreview = findById(replyBanner, "replyPreview");
        assertNotNull(replyPreview);
        assertFalse(replyPreview.hasAttributeNS(NS_ANDROID, "maxLines"));
        assertFalse(replyPreview.hasAttributeNS(NS_ANDROID, "ellipsize"));
        assertEquals("vertical", replyPreview.getAttributeNS(NS_ANDROID, "scrollbars"));
        assertEquals("false", replyPreview.getAttributeNS(NS_ANDROID, "fadeScrollbars"));

        Document pinnedBanner = parse("layout/include_chat_pinned_banner.xml");
        Element pinnedRoot = findById(pinnedBanner, "pinnedRoot");
        assertNotNull(pinnedRoot);
        assertEquals("?attr/selectableItemBackground",
                pinnedRoot.getAttributeNS(NS_ANDROID, "foreground"));
        Element pinnedText = findById(pinnedBanner, "pinnedText");
        assertNotNull(pinnedText);
        Element viewport = findById(pinnedBanner, "pinnedViewport");
        assertEquals("com.nexachat.feature.chat.ui.PinnedPreviewScrollView", viewport.getTagName());
        assertEquals(viewport, pinnedText.getParentNode());
        assertEquals("vertical", viewport.getAttributeNS(NS_ANDROID, "scrollbars"));
        assertEquals("false", viewport.getAttributeNS(NS_ANDROID, "fadeScrollbars"));
        assertEquals("", pinnedText.getAttributeNS(NS_ANDROID, "maxLines"));
        assertEquals("", pinnedText.getAttributeNS(NS_ANDROID, "ellipsize"));

        for (String layout : List.of(
                "layout/item_message_text_incoming.xml",
                "layout/item_message_text_outgoing.xml")) {
            Element image = findById(parse(layout), "messageImage");
            assertNotNull(layout + " missing messageImage", image);
            assertEquals("@drawable/bg_message_image",
                    image.getAttributeNS(NS_ANDROID, "background"));
        }
    }

    @Test
    public void noteEditorInputIsMultilineAndTopAligned() throws Exception {
        Element input = findById(parse("layout/dialog_note_form.xml"), "noteInput");
        assertNotNull(input);
        assertEquals("text|textCapSentences|textMultiLine",
                input.getAttributeNS(NS_ANDROID, "inputType"));
        assertEquals("4", input.getAttributeNS(NS_ANDROID, "maxLines"));
        assertEquals("top|start", input.getAttributeNS(NS_ANDROID, "gravity"));
    }

    @Test
    public void amoledSwitchRowGivesTextTheWeightedMiddleColumn() throws Exception {
        Document doc = parse("layout/fragment_profile.xml");
        Element row = findById(doc, "amoledBlackRow");
        assertNotNull(row);
        assertEquals("top", row.getAttributeNS(NS_ANDROID, "gravity"));
        assertEquals("@dimen/space_xs", row.getAttributeNS(NS_ANDROID, "paddingHorizontal"));
        Element iconTile = findById(doc, "amoledBlackIconTile");
        assertNotNull(iconTile);
        assertEquals("28dp", iconTile.getAttributeNS(NS_ANDROID, "layout_width"));
        assertEquals("28dp", iconTile.getAttributeNS(NS_ANDROID, "layout_height"));
        assertEquals("@dimen/space_sm", iconTile.getAttributeNS(NS_ANDROID, "layout_marginEnd"));
        Element textColumn = findById(doc, "amoledBlackTextColumn");
        assertNotNull(textColumn);
        assertEquals("0dp", textColumn.getAttributeNS(NS_ANDROID, "layout_width"));
        assertEquals("1", textColumn.getAttributeNS(NS_ANDROID, "layout_weight"));
    }

    @Test
    public void shortVideoActionsKeepLocalizedLabelsAndTouchTargets() throws Exception {
        Document doc = parse("layout/fragment_short_video.xml");
        for (String id : List.of("clipShare", "clipOriginal")) {
            Element button = findById(doc, id);
            assertNotNull(id, button);
            assertEquals("wrap_content", button.getAttributeNS(NS_ANDROID, "layout_width"));
            assertEquals("wrap_content", button.getAttributeNS(NS_ANDROID, "layout_height"));
            assertEquals("@dimen/min_touch_target", button.getAttributeNS(NS_ANDROID, "minWidth"));
            assertEquals("@dimen/min_touch_target", button.getAttributeNS(NS_ANDROID, "minHeight"));
            assertFalse(id + " must honor the system font scale",
                    button.hasAttributeNS(NS_ANDROID, "autoSizeTextType"));
            assertFalse(id + " must allow displayed labels to wrap",
                    button.hasAttributeNS(NS_ANDROID, "maxLines"));
            assertFalse(id + " must show the full label",
                    button.hasAttributeNS(NS_ANDROID, "ellipsize"));
        }
        assertEquals("@string/short_video_send_chat",
                findById(doc, "clipShare").getAttributeNS(NS_ANDROID, "text"));
        assertEquals("@string/short_video_original",
                findById(doc, "clipOriginal").getAttributeNS(NS_ANDROID, "text"));
    }

    @Test
    public void shortVideoActionIconsUseMatchingSpacingAndReadableLabels() throws Exception {
        Document doc = parse("layout/fragment_short_video.xml");
        Element share = findById(doc, "clipShare");
        Element original = findById(doc, "clipOriginal");
        assertEquals("@drawable/ic_send", share.getAttributeNS(NS_APP, "icon"));
        assertEquals("@drawable/ic_description", original.getAttributeNS(NS_APP, "icon"));
        for (Element button : List.of(share, original)) {
            assertEquals("@dimen/space_sm", button.getAttributeNS(NS_APP, "iconPadding"));
            assertEquals("@color/nexa_on_media_meta", button.getAttributeNS(NS_APP, "iconTint"));
        }
    }

    @Test
    public void shortVideoActionsUseCompactShapesAndAVideoSafeOutline() throws Exception {
        Document doc = parse("layout/fragment_short_video.xml");
        Element share = findById(doc, "clipShare");
        Element original = findById(doc, "clipOriginal");
        for (Element button : List.of(share, original)) {
            assertEquals("@style/Widget.NexaChat.ShortVideo.Action", button.getAttribute("style"));
        }
        assertEquals("@color/nexa_short_video_share", share.getAttributeNS(NS_APP, "backgroundTint"));
        assertEquals("@color/nexa_short_video_action_stroke", original.getAttributeNS(NS_APP, "strokeColor"));
    }

    private Document parse(String relative) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        return factory.newDocumentBuilder().parse(new File(resDir, relative));
    }

    private static Element findById(Document doc, String id) {
        NodeList nodes = doc.getElementsByTagName("*");
        String target = "@+id/" + id;
        for (int i = 0; i < nodes.getLength(); i++) {
            Element node = (Element) nodes.item(i);
            if (target.equals(node.getAttributeNS(NS_ANDROID, "id"))) {
                return node;
            }
        }
        return null;
    }

    private static String styleItem(Document styles, String styleName, String itemName) {
        NodeList nodes = styles.getElementsByTagName("style");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element style = (Element) nodes.item(i);
            if (!styleName.equals(style.getAttribute("name"))) {
                continue;
            }
            NodeList items = style.getElementsByTagName("item");
            for (int j = 0; j < items.getLength(); j++) {
                Element item = (Element) items.item(j);
                if (itemName.equals(item.getAttribute("name"))) {
                    return item.getTextContent().trim();
                }
            }
        }
        return "";
    }
}
