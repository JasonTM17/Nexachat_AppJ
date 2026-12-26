package com.nexachat.res;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * Guards the final Android polish wave: chat history skeleton inside the message
 * viewport, shared EmptyStateView for bot surfaces, visible character counters on
 * poll/reminder fields, and wrap-safe search placeholders.
 */
public final class FinalPolishLayoutContractTest {
    private static final String ANDROID = "http://schemas.android.com/apk/res/android";
    private static final String APP = "http://schemas.android.com/apk/res-auto";

    @Test
    public void chatLoadingSkeletonSitsInTheMessageViewportAndNotOverTheComposer() throws Exception {
        for (String folder : new String[]{"layout", "layout-land"}) {
            Document doc = parse(folder + "/fragment_chat.xml");
            Element loading = byId(doc, "loadingState");
            assertEquals("com.nexachat.core.ui.components.LoadingStateView",
                    loading.getTagName());
            assertEquals(folder + ": loading skeleton fills the message region",
                    "@id/chatSearchBar", app(loading, "layout_constraintTop_toBottomOf"));
            assertEquals(folder + ": loading skeleton stops above the composer stack",
                    "@id/mentionPicker", app(loading, "layout_constraintBottom_toTopOf"));
            assertFalse(folder + ": loading must not cover the composer bar",
                    "parent".equals(app(loading, "layout_constraintBottom_toBottomOf")));
            assertEquals("gone", android(loading, "visibility"));
        }

        String chat = readSource("feature/chat/ui/ChatFragment.java");
        assertTrue("chat history loading must enable the shared shimmer skeleton",
                chat.contains("binding.loadingState.setSkeletonEnabled(true);"));
        int render = chat.indexOf("private void renderConversationState()");
        int renderEnd = chat.indexOf("private void bindGroupInfoShortcut(", render);
        assertTrue(render >= 0 && renderEnd > render);
        String body = chat.substring(render, renderEnd);
        assertTrue("ChatEmptyPolicy still decides when loading is shown",
                body.contains("ChatEmptyPolicy.showLoading(state.isLoading(), hasError, hasMessages)"));
        assertTrue("rendering chat loading re-enables skeleton mode after a search",
                body.contains("binding.loadingState.setSkeletonEnabled(true);"));

        String search = readSource("feature/chat/ui/ChatSearchBinder.java");
        assertTrue("in-chat search keeps its labelled spinner instead of the history skeleton",
                search.contains("binding.loadingState.setSkeletonEnabled(!showLoading);"));
        assertTrue(search.contains("binding.loadingState.setLabel(context.getString(R.string.search_in_chat_loading));"));
        assertTrue("closing search restores skeleton mode for history loading",
                search.contains("binding.loadingState.setSkeletonEnabled(true);"));
    }

    @Test
    public void skeletonRowsUseVisibleSurfaceContainerHighBlocks() throws Exception {
        Document row = parse("layout/include_shimmer_row.xml");
        int bars = 0;
        int avatars = 0;
        NodeList views = row.getElementsByTagName("View");
        for (int i = 0; i < views.getLength(); i++) {
            Element view = (Element) views.item(i);
            String background = android(view, "background");
            if ("@drawable/bg_skeleton_avatar".equals(background)) {
                avatars++;
            } else {
                assertEquals("skeleton text bar must use the contrasting skeleton drawable",
                        "@drawable/bg_skeleton_block", background);
                bars++;
            }
        }
        assertEquals("avatar slot plus two text bars", 3, bars + avatars);
        assertEquals("one circular avatar placeholder", 1, avatars);
        assertEquals("two text bars", 2, bars);
        Document avatar = parse("drawable/bg_skeleton_avatar.xml");
        assertEquals("oval", android(avatar.getDocumentElement(), "shape"));
        Element avatarSolid = (Element) avatar.getElementsByTagName("solid").item(0);
        assertNotNull(avatarSolid);
        assertEquals("?attr/colorSurfaceContainerHigh", android(avatarSolid, "color"));
        String rowXml = Files.readString(
                locate("layout/include_shimmer_row.xml"), StandardCharsets.UTF_8);
        assertFalse("surfaceContainerLowest (grouped-list band) is invisible on the list surface",
                rowXml.contains("bg_grouped_list_band"));

        Document block = parse("drawable/bg_skeleton_block.xml");
        Element solid = (Element) block.getElementsByTagName("solid").item(0);
        assertNotNull(solid);
        assertEquals("?attr/colorSurfaceContainerHigh", android(solid, "color"));

        Document loading = parse("layout/view_loading_state.xml");
        Element container = byId(loading, "loadingSkeletonContainer");
        assertEquals("@string/loading_status", android(container, "contentDescription"));
        assertEquals("polite", android(container, "accessibilityLiveRegion"));
        int includes = 0;
        NodeList includeNodes = loading.getElementsByTagName("include");
        for (int i = 0; i < includeNodes.getLength(); i++) {
            Element include = (Element) includeNodes.item(i);
            if ("@layout/include_shimmer_row".equals(include.getAttribute("layout"))) {
                includes++;
            }
        }
        assertEquals("shared loading view renders five skeleton rows", 5, includes);

        // Light and dark ladders keep the high surface step visibly distinct from the list surface.
        String lightColors = Files.readString(
                locate("values/colors_nexachat.xml"), StandardCharsets.UTF_8);
        String nightColors = Files.readString(
                locate("values-night/colors_nexachat.xml"), StandardCharsets.UTF_8);
        assertTrue(lightColors.contains("<color name=\"surface_light\">#FFFFFFFF</color>"));
        assertTrue(lightColors.contains(
                "<color name=\"surface_container_high_light\">#FFE9E9EE</color>"));
        assertTrue(nightColors.contains("<color name=\"surface_light\">#FF0B0C0F</color>"));
        assertTrue(nightColors.contains(
                "<color name=\"surface_container_high_light\">#FF202229</color>"));
        String amoled = Files.readString(locate("values/colors_amoled.xml"), StandardCharsets.UTF_8);
        assertTrue(amoled.contains("<color name=\"amoled_black\">#FF000000</color>"));
        assertTrue(amoled.contains(
                "<color name=\"amoled_surface_container_high\">#FF1D1F25</color>"));
    }

    @Test
    public void skeletonAvatarPlaceholderIsCircularAndMatchesLoadedAvatarSize() throws Exception {
        Document row = parse("layout/include_shimmer_row.xml");
        Element avatar = null;
        NodeList views = row.getElementsByTagName("View");
        for (int i = 0; i < views.getLength(); i++) {
            Element view = (Element) views.item(i);
            if ("@drawable/bg_skeleton_avatar".equals(android(view, "background"))) {
                avatar = view;
            }
        }
        assertNotNull("skeleton avatar slot uses the circular placeholder drawable", avatar);
        assertEquals("@dimen/avatar_sm", android(avatar, "layout_width"));
        assertEquals("@dimen/avatar_sm", android(avatar, "layout_height"));

        Document dimens = parse("values/dimens_nexachat.xml");
        NodeList dimenNodes = dimens.getElementsByTagName("dimen");
        String avatarSm = null;
        for (int i = 0; i < dimenNodes.getLength(); i++) {
            Element node = (Element) dimenNodes.item(i);
            if ("avatar_sm".equals(node.getAttribute("name"))) {
                avatarSm = node.getTextContent().trim();
            }
        }
        assertEquals("skeleton avatar matches the loaded 40dp list avatar", "40dp", avatarSm);

        Document shape = parse("drawable/bg_skeleton_avatar.xml");
        Element oval = shape.getDocumentElement();
        assertEquals("shape", oval.getTagName());
        assertEquals("skeleton avatar placeholder must be a circle, not a rounded square",
                "oval", android(oval, "shape"));
        Element fill = (Element) shape.getElementsByTagName("solid").item(0);
        assertNotNull("skeleton avatar needs the skeleton fill", fill);
        assertEquals("avatar placeholder shares the skeleton fill with the text bars",
                "?attr/colorSurfaceContainerHigh", android(fill, "color"));
        assertEquals("no rounded-rectangle corners on the circle placeholder", 0,
                shape.getElementsByTagName("corners").getLength());

        // Loaded rows keep circular avatars at the skeleton's avatar column.
        Element inboxAvatar = byId(parse("layout/item_inbox_conversation.xml"), "avatar");
        assertEquals("com.nexachat.core.ui.components.AvatarView", inboxAvatar.getTagName());
        assertEquals("@dimen/avatar_inbox_size", android(inboxAvatar, "layout_width"));
    }

    @Test
    public void botEmptyStatesUseTheSharedEmptyStateView() throws Exception {
        Document myBots = parse("layout/fragment_my_bots.xml");
        Element myBotsEmpty = byId(myBots, "myBotsEmptyState");
        assertEquals("com.nexachat.core.ui.components.EmptyStateView", myBotsEmpty.getTagName());
        String myBotsSource = readSource("feature/bot/owner/ui/MyBotsFragment.java");
        assertTrue(myBotsSource.contains("binding.myBotsEmptyState.setIcon(R.drawable.ic_smart_toy);"));
        assertTrue(myBotsSource.contains("binding.myBotsEmptyState.setTitle(getString(R.string.bot_owner_empty_heading));"));
        assertTrue(myBotsSource.contains("binding.myBotsEmptyState.setMessage(getString(R.string.bot_owner_empty_body));"));

        Document sheet = parse("layout/sheet_bots.xml");
        Element botsEmpty = byId(sheet, "botsEmpty");
        assertEquals("com.nexachat.core.ui.components.EmptyStateView", botsEmpty.getTagName());
        String sheetSource = readSource("feature/bot/ui/BotsBottomSheetFragment.java");
        assertTrue(sheetSource.contains("binding.botsEmpty.setIcon(R.drawable.ic_smart_toy);"));
        assertTrue(sheetSource.contains("binding.botsEmpty.setTitle(getString(emptyRes));"));
        assertTrue("installed-tab empty state offers the Discover action",
                sheetSource.contains("binding.botsEmpty.setAction(R.string.bot_discovery_tab_discover,"));
        assertTrue("other empty tabs clear the action button",
                sheetSource.contains("binding.botsEmpty.clearAction();"));
    }

    @Test
    public void groupReceiptSitsBelowPrimaryBubbleMetaRow() throws Exception {
        Document doc = parse("layout/include_message_bubble_meta.xml");
        Element root = byId(doc, "bubbleMetaRow");
        assertEquals("vertical", android(root, "orientation"));
        Element primary = byId(doc, "bubbleMetaStatusRow");
        assertEquals("horizontal", android(primary, "orientation"));
        assertEquals(root, primary.getParentNode());
        Element time = byId(doc, "timeLabel");
        assertEquals(primary, time.getParentNode());
        Element receipt = byId(doc, "groupReceiptText");
        assertEquals("group receipt must sit directly below the primary meta row",
                root, receipt.getParentNode());
    }

    @Test
    public void chatColorSwatchesUseDayNightAppPaletteTokens() throws Exception {
        String source = readSource("feature/profile/ui/ProfileFragment.java");
        int start = source.indexOf("private void bindChatColorSwatches(");
        int end = source.indexOf("private void renderChatColorSelection(", start);
        assertTrue(start >= 0 && end > start);
        String body = source.substring(start, end);
        assertTrue("chat color swatches must use AppPalette.swatchColorRes for dark contrast",
                body.contains("AppPalette.swatchColorRes(color)"));
        assertTrue("chat color swatch checkmark must use AppPalette.swatchOnColorRes",
                body.contains("AppPalette.swatchOnColorRes()"));
        assertFalse("chat color swatches must not tint with raw dark bubbleArgb",
                body.contains("bubbleArgb("));
    }

    @Test
    public void pollAndReminderFieldsShowCharacterCountersMatchingTheirMaxLength() throws Exception {
        assertCounter("layout/sheet_create_poll.xml", "pollQuestionInput", "200");
        assertCounter("layout/item_poll_option_input.xml", "optionInput", "100");
        assertCounter("layout/sheet_reminder_editor.xml", "reminderEditorTitleInput", "200");
    }

    private static void assertCounter(String layout, String inputId, String max) throws Exception {
        Document doc = parse(layout);
        Element input = byId(doc, inputId);
        assertNotNull(layout + " missing @" + inputId, input);
        assertEquals(layout + ": input maxLength must equal the counter max",
                max, android(input, "maxLength"));
        Element parent = (Element) input.getParentNode();
        assertEquals("com.google.android.material.textfield.TextInputLayout", parent.getTagName());
        assertEquals(layout + ": counter must be visible", "true",
                app(parent, "counterEnabled"));
        assertEquals(layout + ": counter max must match maxLength", max,
                app(parent, "counterMaxLength"));
    }

    @Test
    public void searchHintsStayWholeAtLargeFont() throws Exception {
        Document search = parse("layout/fragment_user_search.xml");
        Element input = byId(search, "searchInput");
        assertEquals("@string/search_input_hint", android(input, "hint"));
        String en = stringValue("values/strings.xml", "search_input_hint");
        String vi = stringValue("values-vi/strings.xml", "search_input_hint");
        assertEquals("Name, message", en);
        assertEquals("Tên, tin nhắn", vi);
        assertTrue("short placeholder must not ellipsize at 1.5x on 320dp", en.length() <= 16);
        assertTrue("short placeholder must not ellipsize at 1.5x on 320dp", vi.length() <= 16);

        for (String layout : new String[]{
                "layout/fragment_inbox.xml", "layout-land/fragment_inbox.xml",
                "layout/fragment_contacts.xml", "layout-land/fragment_contacts.xml"}) {
            Document doc = parse(layout);
            Element hint = null;
            NodeList textViews = doc.getElementsByTagName("TextView");
            for (int i = 0; i < textViews.getLength(); i++) {
                Element view = (Element) textViews.item(i);
                if ("@string/inbox_search_hint".equals(android(view, "text"))) {
                    hint = view;
                }
            }
            assertNotNull(layout + " must keep the search hint label", hint);
            assertFalse(layout + ": search hint must wrap instead of ellipsizing at large font",
                    hint.hasAttributeNS(ANDROID, "maxLines"));
            assertFalse(layout + ": search hint must wrap instead of ellipsizing at large font",
                    hint.hasAttributeNS(ANDROID, "ellipsize"));
        }
    }

    private static String stringValue(String relative, String name) throws Exception {
        Document doc = parse(relative);
        NodeList strings = doc.getElementsByTagName("string");
        for (int i = 0; i < strings.getLength(); i++) {
            Element node = (Element) strings.item(i);
            if (name.equals(node.getAttribute("name"))) {
                return node.getTextContent().trim();
            }
        }
        throw new AssertionError("Missing string " + name + " in " + relative);
    }

    private static Element byId(Document doc, String id) {
        NodeList nodes = doc.getElementsByTagName("*");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element element = (Element) nodes.item(i);
            if (("@+id/" + id).equals(element.getAttributeNS(ANDROID, "id"))) return element;
        }
        throw new AssertionError("Missing @" + id);
    }

    private static String android(Element element, String name) {
        return element.getAttributeNS(ANDROID, name);
    }

    private static String app(Element element, String name) {
        return element.getAttributeNS(APP, name);
    }

    private static Document parse(String relative) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        return factory.newDocumentBuilder().parse(locate(relative).toFile());
    }

    private static Path locate(String relative) {
        for (String base : new String[]{"src/main/res/", "app/src/main/res/", "android/app/src/main/res/"}) {
            Path candidate = Path.of(base + relative);
            if (Files.isRegularFile(candidate)) return candidate;
        }
        throw new AssertionError("Missing res/" + relative);
    }

    private static String readSource(String relativeUnderMainJava) throws Exception {
        for (String base : new String[]{
                "src/main/java/com/nexachat/", "app/src/main/java/com/nexachat/",
                "android/app/src/main/java/com/nexachat/"}) {
            Path candidate = Path.of(base + relativeUnderMainJava);
            if (Files.isRegularFile(candidate)) {
                return Files.readString(candidate, StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("Missing source " + relativeUnderMainJava);
    }
}
