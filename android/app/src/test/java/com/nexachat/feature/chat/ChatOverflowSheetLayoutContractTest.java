package com.nexachat.feature.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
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
 * Static layout and source contracts for the chat options bottom sheet: shared sheet scaffold,
 * quick actions, 56dp grouped rows, scrollable list cap and the policy-backed dispatch.
 */
public final class ChatOverflowSheetLayoutContractTest {
    private static final String ANDROID = "http://schemas.android.com/apk/res/android";
    private static final String APP = "http://schemas.android.com/apk/res-auto";

    private static final String[] NEW_LAYOUTS = {
            "sheet_chat_overflow.xml",
            "item_chat_menu_quick_action.xml",
            "item_chat_menu_row.xml",
            "item_chat_menu_section.xml",
            "item_chat_menu_section_header.xml"
    };

    @Test
    public void sheetUsesSharedSurfaceHandleTitleAndCloseButton() throws Exception {
        Document sheet = parse("src/main/res/layout/sheet_chat_overflow.xml");
        Element root = sheet.getDocumentElement();
        assertEquals("vertical", root.getAttributeNS(ANDROID, "orientation"));
        assertEquals("@drawable/bg_sheet_surface", root.getAttributeNS(ANDROID, "background"));

        Element include = handleInclude(sheet);
        assertEquals("@layout/include_sheet_handle", include.getAttribute("layout"));

        Element title = findById(sheet, "chatMenuTitle");
        assertEquals("@string/chat_menu_title", title.getAttributeNS(ANDROID, "text"));
        assertEquals("?attr/textAppearanceTitleLarge", title.getAttributeNS(ANDROID, "textAppearance"));
        assertEquals("?attr/colorOnSurface", title.getAttributeNS(ANDROID, "textColor"));

        Element close = findById(sheet, "chatMenuClose");
        assertEquals("ImageButton", close.getTagName());
        assertEquals("@dimen/min_touch_target", close.getAttributeNS(ANDROID, "layout_width"));
        assertEquals("@dimen/min_touch_target", close.getAttributeNS(ANDROID, "layout_height"));
        assertEquals("@string/cd_close", close.getAttributeNS(ANDROID, "contentDescription"));
        assertEquals("@drawable/ic_close", close.getAttributeNS(ANDROID, "src"));
    }

    @Test
    public void quickRowAndScrollableSectionsHaveStableIds() throws Exception {
        Document sheet = parse("src/main/res/layout/sheet_chat_overflow.xml");
        Element quickRow = findById(sheet, "chatMenuQuickRow");
        assertEquals("horizontal", quickRow.getAttributeNS(ANDROID, "orientation"));
        assertEquals("false", quickRow.getAttributeNS(ANDROID, "baselineAligned"));
        assertEquals("top|center_horizontal", quickRow.getAttributeNS(ANDROID, "gravity"));

        Element scroll = findById(sheet, "chatMenuScroll");
        assertEquals("androidx.core.widget.NestedScrollView", scroll.getTagName());
        assertEquals("match_parent", scroll.getAttributeNS(ANDROID, "layout_width"));
        assertEquals("wrap_content", scroll.getAttributeNS(ANDROID, "layout_height"));
        assertEquals("vertical", scroll.getAttributeNS(ANDROID, "scrollbars"));
        assertEquals("ifContentScrolls", scroll.getAttributeNS(ANDROID, "overScrollMode"));
        assertEquals("false", scroll.getAttributeNS(ANDROID, "fadeScrollbars"));

        Element sections = findById(sheet, "chatMenuSections");
        assertEquals("vertical", sections.getAttributeNS(ANDROID, "orientation"));
        assertEquals("sections must live inside the scrolling viewport",
                scroll, sections.getParentNode());
        assertTrue("grouped rows are added at runtime",
                sections.getElementsByTagName("*").getLength() == 0);
    }

    @Test
    public void rowsAreFiftySixDpWithTonalIconTitleSupportingChevronAndBadge() throws Exception {
        Document row = parse("src/main/res/layout/item_chat_menu_row.xml");
        Element root = row.getDocumentElement();
        assertEquals("@dimen/sheet_action_row_min_height", root.getAttributeNS(ANDROID, "minHeight"));
        assertEquals("wrap_content", root.getAttributeNS(ANDROID, "layout_height"));
        assertEquals("true", root.getAttributeNS(ANDROID, "clickable"));
        assertEquals("true", root.getAttributeNS(ANDROID, "focusable"));
        assertEquals("?attr/selectableItemBackground", root.getAttributeNS(ANDROID, "background"));

        Element icon = findById(row, "chatMenuRowIcon");
        assertEquals("@dimen/icon_tile_size", icon.getAttributeNS(ANDROID, "layout_width"));
        assertEquals("@dimen/icon_tile_size", icon.getAttributeNS(ANDROID, "layout_height"));
        assertEquals("@drawable/bg_quick_action_icon_accent", icon.getAttributeNS(ANDROID, "background"));
        assertEquals("@dimen/space_sm", icon.getAttributeNS(ANDROID, "padding"));
        assertEquals("no", icon.getAttributeNS(ANDROID, "importantForAccessibility"));

        Element title = findById(row, "chatMenuRowTitle");
        assertEquals("?attr/textAppearanceTitleMedium", title.getAttributeNS(ANDROID, "textAppearance"));
        assertFalse("row titles wrap at 200% font", title.hasAttributeNS(ANDROID, "maxLines"));
        assertFalse(title.hasAttributeNS(ANDROID, "ellipsize"));

        Element supporting = findById(row, "chatMenuRowSupporting");
        assertEquals("wrap_content", supporting.getAttributeNS(ANDROID, "layout_height"));
        assertFalse("supporting copy wraps instead of ellipsizing",
                supporting.hasAttributeNS(ANDROID, "maxLines") || supporting.hasAttributeNS(ANDROID, "ellipsize"));
        assertEquals("gone", supporting.getAttributeNS(ANDROID, "visibility"));

        Element badge = findById(row, "chatMenuRowBadge");
        assertEquals("gone", badge.getAttributeNS(ANDROID, "visibility"));
        assertEquals("no", badge.getAttributeNS(ANDROID, "importantForAccessibility"));
        assertEquals("@drawable/bg_chat_menu_badge", badge.getAttributeNS(ANDROID, "background"));

        Element chevron = findById(row, "chatMenuRowChevron");
        assertEquals("@dimen/icon_size", chevron.getAttributeNS(ANDROID, "layout_width"));
        assertEquals("@drawable/ic_keyboard_arrow_right", chevron.getAttributeNS(ANDROID, "src"));
        assertEquals("no", chevron.getAttributeNS(ANDROID, "importantForAccessibility"));
    }

    @Test
    public void quickActionColumnsAreWeightedButtonsWithCircularTonalIcon() throws Exception {
        Document quick = parse("src/main/res/layout/item_chat_menu_quick_action.xml");
        Element root = quick.getDocumentElement();
        assertEquals("0dp", root.getAttributeNS(ANDROID, "layout_width"));
        assertEquals("1", root.getAttributeNS(ANDROID, "layout_weight"));
        assertEquals("wrap_content", root.getAttributeNS(ANDROID, "layout_height"));
        assertEquals("@dimen/min_touch_target", root.getAttributeNS(ANDROID, "minHeight"));
        assertEquals("true", root.getAttributeNS(ANDROID, "clickable"));
        assertEquals("true", root.getAttributeNS(ANDROID, "focusable"));
        assertEquals("@drawable/bg_chat_menu_quick_action", root.getAttributeNS(ANDROID, "background"));

        Element icon = findById(quick, "chatMenuQuickIcon");
        assertEquals("@dimen/icon_tile_size", icon.getAttributeNS(ANDROID, "layout_width"));
        assertEquals("@dimen/icon_tile_size", icon.getAttributeNS(ANDROID, "layout_height"));
        assertEquals("@drawable/bg_quick_action_icon_accent", icon.getAttributeNS(ANDROID, "background"));
        assertEquals("@dimen/space_sm", icon.getAttributeNS(ANDROID, "padding"));
        assertEquals("no", icon.getAttributeNS(ANDROID, "importantForAccessibility"));

        Element label = findById(quick, "chatMenuQuickLabel");
        assertEquals("?attr/textAppearanceLabelLarge", label.getAttributeNS(ANDROID, "textAppearance"));
        assertFalse("quick labels wrap at 200% font", label.hasAttributeNS(ANDROID, "maxLines"));
        assertFalse(label.hasAttributeNS(ANDROID, "ellipsize"));
    }

    @Test
    public void sectionCardAndBadgeUseThemeTokensOnly() throws Exception {
        Document section = parse("src/main/res/drawable/bg_chat_menu_section.xml");
        Element solid = (Element) section.getElementsByTagName("solid").item(0);
        Element corners = (Element) section.getElementsByTagName("corners").item(0);
        assertNotNull(solid);
        assertNotNull(corners);
        assertEquals("?attr/colorSurfaceContainerLow", solid.getAttributeNS(ANDROID, "color"));
        assertEquals("@dimen/corner_xl", corners.getAttributeNS(ANDROID, "radius"));

        Document badge = parse("src/main/res/drawable/bg_chat_menu_badge.xml");
        Element badgeSolid = (Element) badge.getElementsByTagName("solid").item(0);
        Element badgeCorners = (Element) badge.getElementsByTagName("corners").item(0);
        assertEquals("?attr/colorSecondaryContainer", badgeSolid.getAttributeNS(ANDROID, "color"));
        assertEquals("@dimen/corner_full", badgeCorners.getAttributeNS(ANDROID, "radius"));

        Document ripple = parse("src/main/res/drawable/bg_chat_menu_quick_action.xml");
        assertEquals("ripple", ripple.getDocumentElement().getTagName());

        for (String name : NEW_LAYOUTS) {
            String xml = read("src/main/res/layout/" + name);
            assertFalse(name + " must not hard-code colours", xml.contains("\"#"));
        }
        for (String name : new String[]{"ic_event.xml", "ic_label.xml", "ic_schedule_send.xml"}) {
            Document vector = parse("src/main/res/drawable/" + name);
            assertEquals("vector", vector.getDocumentElement().getTagName());
        }
    }

    @Test
    public void sheetClassKeepsInsetsAccessibilityAndSheetScaffold() throws Exception {
        String source = readSource("feature/chat/ui/ChatOverflowSheet.java");
        assertTrue(source.contains("extends NexaBottomSheetFragment"));
        assertTrue("sheet root must lift above navigation bar and keyboard",
                source.contains("applySheetInsets(view)"));
        assertTrue("sheet announces its pane title",
                source.contains("ViewCompat.setAccessibilityPaneTitle(view, getString(R.string.chat_menu_title))"));
        assertTrue("close button exposes a tooltip",
                source.contains("TooltipCompat.setTooltipText(binding.chatMenuClose"));
        assertTrue("quick actions expose a label and tooltip",
                source.contains("row.getRoot().setContentDescription(label)")
                        && source.contains("TooltipCompat.setTooltipText(row.getRoot(), label)"));
        assertTrue("rows announce title plus supporting copy",
                source.contains("ChatMenuPresentation.rowDescription(title, supporting, \"\")"));
        assertTrue("list keeps fading edge and scrollbar affordances",
                source.contains("setVerticalFadingEdgeEnabled(true)")
                        && source.contains("setVerticalScrollBarEnabled(true)"));
        assertTrue("scroll height is capped from the pure metrics helper",
                source.contains("ChatOverflowMetrics.scrollHeightPx("));
        assertTrue("sheet behavior caps max height so sheet anchors flush to bottom",
                source.contains("setMaxHeight(") && source.contains("configureSheet("));
        assertTrue("destructive rows use the error container tile and error text",
                source.contains("R.drawable.bg_settings_tile_error")
                        && source.contains("androidx.appcompat.R.attr.colorError"));
        assertTrue("no illustrative badge number is hard-coded",
                source.contains("row.chatMenuRowBadge.setVisibility(View.GONE)")
                        && !source.contains("setText(\"2\")"));
        assertTrue("sheet survives recreation through action names, label ids and flags",
                source.contains("args.putStringArrayList(ARG_ACTIONS, actionNames)")
                        && source.contains("args.putIntArray(ARG_LABELS, labels)")
                        && source.contains("ChatMenuPolicy.Flags.restore("));
        assertTrue("recreated sheets route back through the host",
                source.contains("parent instanceof Host")
                        && source.contains("host.onChatOverflowActionSelected(action, snapshot)"));
    }

    @Test
    public void chatFragmentLaunchesTheSheetAndKeepsPolicyDispatch() throws Exception {
        String fragment = readSource("feature/chat/ui/ChatFragment.java");
        int start = fragment.indexOf("private void showMoreOptions()");
        int end = fragment.indexOf("private void onChatMenuItemSelected(", start);
        assertTrue("showMoreOptions must exist", start >= 0 && end > start);
        String body = fragment.substring(start, end);
        assertTrue("labels and actions still come from ChatMenuPolicy.items",
                body.contains("ChatMenuPolicy.items(flags, controls,"));
        assertTrue("the bottom sheet replaces the alert dialog",
                body.contains("ChatOverflowSheet.newInstance(items, flags)")
                        && body.contains("sheet.show(getChildFragmentManager(), ChatOverflowSheet.TAG)"));
        assertTrue("the sheet callback routes through the existing menu dispatch",
                body.contains("onChatMenuItemSelected(items.get(which).action(), flags)"));
        assertFalse("the flat AlertDialog item list must be gone",
                body.contains("MaterialAlertDialogBuilder") || body.contains(".setItems("));
        assertFalse("the old dialog row-snapping helper must be gone",
                fragment.contains("configureOverflowList("));
        assertTrue("recreated sheets route through the host callback",
                fragment.contains("implements") && fragment.contains("ChatOverflowSheet.Host")
                        && fragment.contains("public void onChatOverflowActionSelected("));
        assertTrue("scheduled list action keeps its composer handoff",
                fragment.contains("case SCHEDULED -> composer.openScheduledMessages();"));
        assertTrue("schedule draft action keeps its composer handoff",
                fragment.contains("case SCHEDULE_DRAFT -> composer.scheduleDraft();"));
    }

    private static Element handleInclude(Document document) {
        NodeList nodes = document.getElementsByTagName("include");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element node = (Element) nodes.item(i);
            if ("@layout/include_sheet_handle".equals(node.getAttribute("layout"))) {
                return node;
            }
        }
        throw new AssertionError("sheet must include the shared drag handle");
    }

    private static Document parse(String path) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        return factory.newDocumentBuilder().parse(new File(path));
    }

    private static Element findById(Document document, String id) {
        NodeList nodes = document.getElementsByTagName("*");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element node = (Element) nodes.item(i);
            if (("@+id/" + id).equals(node.getAttributeNS(ANDROID, "id"))) {
                return node;
            }
        }
        throw new AssertionError("Missing view " + id);
    }

    private static String read(String relativePath) throws Exception {
        for (String prefix : new String[]{"", "app/", "android/app/", "../app/"}) {
            File candidate = new File(prefix + relativePath);
            if (candidate.isFile()) {
                return new String(Files.readAllBytes(candidate.toPath()), StandardCharsets.UTF_8);
            }
        }
        throw new IllegalStateException("Could not locate " + relativePath);
    }

    private static String readSource(String relativePath) throws Exception {
        File[] candidates = new File[]{
                new File("src/main/java/com/nexachat/" + relativePath),
                new File("app/src/main/java/com/nexachat/" + relativePath),
                new File("android/app/src/main/java/com/nexachat/" + relativePath),
                new File("../app/src/main/java/com/nexachat/" + relativePath)
        };
        for (File candidate : candidates) {
            if (candidate.isFile()) {
                return new String(Files.readAllBytes(candidate.toPath()), StandardCharsets.UTF_8);
            }
        }
        throw new IllegalStateException("Could not locate source " + relativePath);
    }
}
