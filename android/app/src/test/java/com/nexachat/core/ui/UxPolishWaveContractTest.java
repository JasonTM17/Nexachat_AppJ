package com.nexachat.core.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * Contract guards for the Android UX polish wave: shared app-bar geometry, visible OTP
 * entry, dialog IME submit, wrap-safe feed author chip, Notices terminology in
 * Vietnamese, and the Activity empty state.
 */
public final class UxPolishWaveContractTest {
    private static final String ANDROID = "http://schemas.android.com/apk/res/android";
    private static final String APP = "http://schemas.android.com/apk/res-auto";

    @Test
    public void secondaryScreensShareTheAppBarHeightAndTitleAppearance() throws Exception {
        String[][] toolbars = {
                {"fragment_activity.xml", "activityToolbar"},
                {"fragment_my_bots.xml", "myBotsToolbar"},
                {"fragment_bot_manage.xml", "botManageToolbar"}
        };
        for (String[] entry : toolbars) {
            Document doc = parseRes("layout/" + entry[0]);
            Element toolbar = byId(doc, entry[1]);
            assertNotNull(entry[0] + " missing " + entry[1], toolbar);
            assertEquals(entry[0] + " toolbar height must wrap so large text is not clipped",
                    "wrap_content", toolbar.getAttributeNS(ANDROID, "layout_height"));
            assertEquals(entry[0] + " toolbar must use the shared app bar height",
                    "@dimen/app_bar_min_height", toolbar.getAttributeNS(ANDROID, "minHeight"));
            assertEquals(entry[0] + " toolbar title must match the rest of the app",
                    "?attr/textAppearanceTitleLarge",
                    toolbar.getAttributeNS(APP, "titleTextAppearance"));
            assertEquals(entry[0] + " toolbar title color",
                    "?attr/colorOnSurface", toolbar.getAttributeNS(APP, "titleTextColor"));
        }
        Document landContacts = parseRes("layout-land/fragment_contacts.xml");
        Element toolbar = byId(landContacts, "toolbar");
        assertNotNull(toolbar);
        assertEquals("landscape contacts toolbar must match the portrait height",
                "@dimen/app_bar_min_height", toolbar.getAttributeNS(ANDROID, "minHeight"));

        Document manage = parseRes("layout/fragment_bot_manage.xml");
        assertEquals("polite", byId(manage, "botManageLoadError")
                .getAttributeNS(ANDROID, "accessibilityLiveRegion"));
    }

    @Test
    public void deleteAccountEmailCodeIsVisibleWhileTyping() throws Exception {
        Document doc = parseRes("layout/fragment_delete_account.xml");
        Element code = byId(doc, "deletionCodeInput");
        assertNotNull(code);
        assertEquals("emailed deletion codes must not be masked like a password",
                "number", code.getAttributeNS(ANDROID, "inputType"));
        assertEquals("false", code.getAttributeNS(ANDROID, "saveEnabled"));
        assertEquals("actionDone", code.getAttributeNS(ANDROID, "imeOptions"));
    }

    @Test
    public void changePasswordDialogSubmitsFromTheImeDoneKey() throws Exception {
        String source = readSource("feature/profile/ui/ProfileFragment.java");
        int start = source.indexOf("private void showPasswordDialog()");
        int end = source.indexOf("private void showPhoneDialog()", start);
        assertTrue("showPasswordDialog not found", start >= 0 && end > start);
        String body = source.substring(start, end);
        assertTrue("confirm field must exist",
                body.contains("TextInputLayout confirmLayout = passwordInputLayout("));
        assertTrue("IME Done on the confirm field must submit the dialog",
                body.contains("confirm.setOnEditorActionListener((v, actionId, event) -> {")
                        && body.contains("actionId == EditorInfo.IME_ACTION_DONE")
                        && body.contains("positive.performClick();"));
        assertTrue("positive button listener must be bound once",
                body.contains("positive.setOnClickListener(v -> {"));
    }

    @Test
    public void labelEditorSubmitsFromTheImeDoneKey() throws Exception {
        String source = readSource("feature/label/ui/LabelEditorDialogFragment.java");
        assertTrue("label name input must request the Done IME action",
                source.contains("nameInput.setImeOptions(EditorInfo.IME_ACTION_DONE);"));
        assertTrue("IME Done must trigger the positive button",
                source.contains("nameInput.setOnEditorActionListener((v, actionId, event) -> {")
                        && source.contains("positive.performClick();"));
    }

    @Test
    public void forgotPasswordIdentifierPlaceholderCoversEmailAndPhone() throws Exception {
        Document layout = parseRes("layout/fragment_forgot_password.xml");
        Element layoutView = byId(layout, "forgotPhoneLayout");
        assertNotNull(layoutView);
        assertEquals("email-or-phone field must not show an email-only placeholder",
                "@string/auth_identifier_placeholder",
                layoutView.getAttributeNS(APP, "placeholderText"));
        Document strings = parseRes("values/strings.xml");
        Element placeholder = byName(strings, "auth_identifier_placeholder");
        assertNotNull(placeholder);
        assertEquals("false", placeholder.getAttribute("translatable"));
        String text = placeholder.getTextContent();
        assertTrue("placeholder must show an email sample", text.contains("@"));
        assertTrue("placeholder must show a phone sample", text.matches(".*\\d{6,}.*"));
    }

    @Test
    public void feedAuthorFilterChipCanWrapInsteadOfClippingItsCloseIcon() throws Exception {
        for (String folder : new String[] {"layout", "layout-land"}) {
            Document doc = parseRes(folder + "/fragment_public_feed.xml");
            Element row = byId(doc, "feedAuthorFilterRow");
            assertNotNull(folder + " missing feedAuthorFilterRow", row);
            assertEquals(folder + " filter row must be a ChipGroup",
                    "com.google.android.material.chip.ChipGroup", row.getTagName());
            assertEquals("false", row.getAttributeNS(APP, "singleLine"));
            assertEquals("false", row.getAttributeNS(APP, "singleSelection"));
            NodeList chips = row.getElementsByTagName("com.google.android.material.chip.Chip");
            assertEquals(folder + " filter row must hold both chips", 2, chips.getLength());
            Element author = byId(doc, "feedAuthorFilterChip");
            assertNotNull(author);
            assertEquals("@dimen/min_touch_target", author.getAttributeNS(ANDROID, "minHeight"));
            assertEquals("end", author.getAttributeNS(ANDROID, "ellipsize"));
            assertEquals("true", author.getAttributeNS(APP, "closeIconVisible"));
            assertNotNull(byId(doc, "feedMyPosts"));
        }
    }

    @Test
    public void vietnameseNoticesDoNotCollideWithNotificationSettings() throws Exception {
        Map<String, String> settingsStrings = loadStrings(parseRes("values-vi/strings.xml"));
        Map<String, String> safetyStrings = loadStrings(parseRes("values-vi/strings_safety.xml"));
        String notifications = settingsStrings.get("settings_notifications");
        String noticesTitle = safetyStrings.get("notices_title");
        assertNotNull(notifications);
        assertNotNull(noticesTitle);
        assertNotEquals("Vietnamese Profile must distinguish Notices from Notifications",
                notifications, noticesTitle);
        assertTrue(noticesTitle.contains("quản trị"));
        assertTrue(safetyStrings.get("notices_empty").contains("quản trị"));
        assertTrue(safetyStrings.get("notices_kind_generic").contains("quản trị"));
        assertTrue(safetyStrings.get("notices_error").contains("quản trị"));
    }

    @Test
    public void vietnameseNewChatAndActivityEmptyHintUseConsistentTerminology() throws Exception {
        Map<String, String> viMain = loadStrings(parseRes("values-vi/strings.xml"));
        Map<String, String> enMain = loadStrings(parseRes("values/strings.xml"));
        assertEquals("Cuộc trò chuyện mới", viMain.get("inbox_new_chat"));
        assertTrue(viMain.get("inbox_empty_hint").contains("Cuộc trò chuyện mới"));
        assertNotNull("English Activity empty hint missing", enMain.get("activity_empty_hint"));
        String viHint = viMain.get("activity_empty_hint");
        assertNotNull("Vietnamese Activity empty hint missing", viHint);
        assertFalse(viHint.trim().isEmpty());
        assertTrue("English hint should explain what appears in Activity",
                enMain.get("activity_empty_hint").contains("Reactions"));
        assertTrue(viHint.contains("Cảm xúc"));
    }

    @Test
    public void activityEmptyStateOffersContextAndAction() throws Exception {
        Document activity = parseRes("layout/fragment_activity.xml");
        Element empty = byId(activity, "activityEmpty");
        assertNotNull(empty);
        assertEquals("com.nexachat.core.ui.components.EmptyStateView", empty.getTagName());
        Element cta = byId(activity, "activityFindFriends");
        assertNotNull(cta);
        assertEquals("@string/people_find_friends", cta.getAttributeNS(ANDROID, "text"));
        assertEquals("@dimen/min_touch_target", cta.getAttributeNS(ANDROID, "minHeight"));

        String source = readSource("feature/activity/ui/ActivityFragment.java");
        assertTrue(source.contains("binding.activityEmpty.setIcon(R.drawable.ic_notifications);"));
        assertTrue(source.contains("binding.activityEmpty.setTitle(getString(R.string.activity_empty));"));
        assertTrue(source.contains("binding.activityEmpty.setMessage(getString(R.string.activity_empty_hint));"));
        assertTrue(source.contains("binding.activityEmpty.setAction(R.string.people_find_friends,"));
        assertTrue("top Find friends CTA should yield to the empty state action",
                source.contains("binding.activityFindFriends.setVisibility(state.rows().isEmpty() ? View.GONE : View.VISIBLE);"));
    }

    @Test
    public void languagePickerSearchUsesTheSearchImeAction() throws Exception {
        Document layout = parseRes("layout/dialog_language_picker.xml");
        Element input = byId(layout, "languageSearchInput");
        assertNotNull(input);
        assertEquals("actionSearch", input.getAttributeNS(ANDROID, "imeOptions"));
        assertEquals("1", input.getAttributeNS(ANDROID, "maxLines"));
        String source = readSource("feature/chat/model/ChatTranslationDialogs.java");
        assertTrue(source.contains("search.setOnEditorActionListener((v, actionId, event) -> {"));
        assertTrue(source.contains("actionId != EditorInfo.IME_ACTION_SEARCH"));
        assertTrue(source.contains("imm.hideSoftInputFromWindow(search.getWindowToken(), 0);"));
    }

    private static Map<String, String> loadStrings(Document doc) {
        Map<String, String> values = new HashMap<>();
        NodeList nodes = doc.getElementsByTagName("string");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element node = (Element) nodes.item(i);
            values.put(node.getAttribute("name"), node.getTextContent().trim());
        }
        return values;
    }

    private static Element byId(Document doc, String id) {
        NodeList nodes = doc.getElementsByTagName("*");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element node = (Element) nodes.item(i);
            if (("@+id/" + id).equals(node.getAttributeNS(ANDROID, "id"))) {
                return node;
            }
        }
        return null;
    }

    private static Element byName(Document doc, String name) {
        NodeList nodes = doc.getElementsByTagName("string");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element node = (Element) nodes.item(i);
            if (name.equals(node.getAttribute("name"))) {
                return node;
            }
        }
        return null;
    }

    private static Document parseRes(String relative) throws Exception {
        File[] candidates = new File[] {
                new File("src/main/res/" + relative),
                new File("app/src/main/res/" + relative),
                new File("android/app/src/main/res/" + relative)
        };
        for (File candidate : candidates) {
            if (candidate.isFile()) {
                DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
                factory.setNamespaceAware(true);
                return factory.newDocumentBuilder().parse(candidate);
            }
        }
        throw new IllegalStateException("Missing test resource: " + relative);
    }

    private static String readSource(String relativeUnderMainJava) throws Exception {
        File[] candidates = new File[] {
                new File("src/main/java/com/nexachat/" + relativeUnderMainJava),
                new File("app/src/main/java/com/nexachat/" + relativeUnderMainJava),
                new File("android/app/src/main/java/com/nexachat/" + relativeUnderMainJava)
        };
        for (File candidate : candidates) {
            if (candidate.isFile()) {
                return new String(Files.readAllBytes(candidate.toPath()), StandardCharsets.UTF_8);
            }
        }
        throw new IllegalStateException("Missing source file: " + relativeUnderMainJava);
    }
}
