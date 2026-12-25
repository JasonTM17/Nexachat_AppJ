package com.nexachat.core.ui;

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
 * Contract guards for the on-device emulator audit findings (UX-02..UX-07): no
 * raw bracketed sticker fallback, single-row inbox filters, the emoji/sticker
 * composer shortcut staying on compact/large-type phones, real chat header
 * identity while loading, theme-primary liked state, and autofocus search.
 */
public final class EmulatorAuditUxContractTest {
    private static final String ANDROID = "http://schemas.android.com/apk/res/android";
    private static final String APP = "http://schemas.android.com/apk/res-auto";

    @Test
    public void stickerFallbackIsFriendlyAndPreviewIsUnbracketed() throws Exception {
        Document en = parseRes("values/strings_stickers.xml");
        Document vi = parseRes("values-vi/strings_stickers.xml");
        assertEquals("Sticker unavailable", byName(en, "sticker_fallback"));
        assertEquals("Sticker", byName(en, "sticker_preview"));
        assertEquals("Nhãn dán không khả dụng", byName(vi, "sticker_fallback"));
        assertEquals("Nhãn dán", byName(vi, "sticker_preview"));
        for (String value : new String[] {
                byName(en, "sticker_fallback"), byName(en, "sticker_preview"),
                byName(vi, "sticker_fallback"), byName(vi, "sticker_preview")}) {
            assertNotNull(value);
            assertFalse("sticker copy must not use raw bracketed placeholders: " + value,
                    value.contains("[") || value.contains("]"));
        }

        String shared = readSource("feature/chat/model/SharedContent.java");
        assertFalse("SharedContent fallbacks must not leak bracketed placeholder text",
                shared.contains("[Sticker]"));

        String binder = readSource("feature/chat/adapter/MessageBubbleBinder.java");
        int fallback = binder.indexOf("private void showStickerFallback(");
        int end = binder.indexOf("private void restoreFallbackMetaColors(", fallback);
        assertTrue(fallback >= 0 && end > fallback);
        String body = binder.substring(fallback, end);
        assertTrue("fallback must use the localized friendly label",
                body.contains("body.setText(R.string.sticker_fallback);"));
        assertTrue("fallback must show a neutral sticker glyph",
                body.contains("body.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_sticker_24, 0, 0, 0);"));
        assertTrue("glyph must follow the bubble text color",
                body.contains("TextViewCompat.setCompoundDrawableTintList(body, body.getTextColors());"));
        assertTrue(body.contains("body.setCompoundDrawablePadding("));
    }

    @Test
    public void composerKeepsStickerShortcutVisibleInCompactAndLargeTypeModes() throws Exception {
        String source = readSource("feature/chat/model/ChatComposer.java");
        int start = source.indexOf("private void updateComposerShortcuts(");
        int end = source.indexOf("public void onPickSticker()", start);
        assertTrue(start >= 0 && end > start);
        String method = source.substring(start, end);
        assertTrue("UX-04: sticker button stays visible whenever composer tools are available",
                method.contains("binding.composerBar.stickerButton.setVisibility(tools ? View.VISIBLE : View.GONE);"));
        assertFalse("sticker button must no longer be hidden by the compact rule",
                method.contains("(!compact || panelOpen)"));
        assertTrue("camera still yields on compact widths",
                method.contains("binding.composerBar.cameraButton.setVisibility(tools && !compact && width >= 432 ? View.VISIBLE : View.GONE);"));
    }

    @Test
    public void chatHeaderIsSeededWithTheTappedConversationIdentity() throws Exception {
        String inbox = readSource("feature/inbox/ui/InboxFragment.java");
        int open = inbox.indexOf("private void openConversation(@NonNull String conversationId)");
        int end = inbox.indexOf("private void ensureAdapter(", open);
        assertTrue(open >= 0 && end > open);
        String openBody = inbox.substring(open, end);
        assertTrue("inbox must seed the chat title from the tapped row",
                openBody.contains("ChatFragment.ARG_SEED_TITLE")
                        && openBody.contains("ConversationPreviewHelper.displayTitle(requireContext(), row, contactDirectory)"));
        assertTrue("inbox must seed the chat avatar", openBody.contains("ChatFragment.ARG_SEED_AVATAR"));
        assertTrue("inbox must seed the group flag", openBody.contains("ChatFragment.ARG_SEED_GROUP"));

        String chat = readSource("feature/chat/ui/ChatFragment.java");
        assertTrue(chat.contains("public static final String ARG_SEED_TITLE = \"seedTitle\";"));
        assertTrue("seed identity must be painted right after toolbar setup",
                chat.indexOf("applySeedIdentity();") > chat.indexOf("configureToolbar();"));
        assertTrue("seed must apply the title, avatar name and avatar url",
                chat.contains("binding.chatToolbar.setTitle(seedTitle);")
                        && chat.contains("binding.chatHeaderAvatar.setName(seedTitle);")
                        && chat.contains("binding.chatHeaderAvatar.setAvatarUrl(seedAvatar);"));
        int display = chat.indexOf("private String displayedPeerName()");
        int displayEnd = chat.indexOf("private static String nonBlank(", display);
        assertTrue(display >= 0 && displayEnd > display);
        String displayName = chat.substring(display, displayEnd);
        assertTrue("loaded state still wins, generic 'Chat' is only the last resort",
                displayName.contains("String fallback = seedTitle == null ? \"\" : seedTitle;")
                        && displayName.contains("return resolved.isEmpty() ? fallback : resolved;"));
        assertTrue("entry points that pass only an id seed from the inbox row once available",
                chat.contains("seedHeaderFromInbox(next);"));
        assertTrue("seeded avatar is used only while metadata has not arrived",
                chat.contains("if (headerAvatarUrl == null && seedAvatar != null"));
    }

    @Test
    public void likedPostUsesThemePrimaryInsteadOfHardcodedBlue() throws Exception {
        String source = readSource("feature/feed/adapter/PostAdapter.java");
        int start = source.indexOf("private void bindLike(");
        int end = source.indexOf("private void bindReactions(", start);
        assertTrue(start >= 0 && end > start);
        String body = source.substring(start, end);
        assertFalse("liked state must not hardcode the blue accent",
                body.contains("accent_blue_primary"));
        assertTrue("liked icon and label share the theme primary",
                body.contains("int color = MaterialColors.getColor(button, textAttr);"));
        assertTrue(body.contains("androidx.appcompat.R.attr.colorPrimary"));
    }

    @Test
    public void searchScreenFocusesTheFieldAndShowsTheImeOnFirstOpen() throws Exception {
        Document layout = parseRes("layout/fragment_user_search.xml");
        Element input = byId(layout, "searchInput");
        assertNotNull(input);
        assertEquals("actionSearch|flagNoExtractUi", input.getAttributeNS(ANDROID, "imeOptions"));

        String source = readSource("feature/contacts/ui/UserSearchFragment.java");
        assertTrue("focus must be posted after the first layout/transition",
                source.contains("if (state == null) {") && source.contains("binding.searchInput.post(this::focusSearchOnOpen);"));
        int focus = source.indexOf("private void focusSearchOnOpen()");
        assertTrue(focus > 0);
        String method = source.substring(focus);
        assertTrue(method.contains("binding.searchInput.requestFocus();"));
        assertTrue(method.contains("imm.showSoftInput(binding.searchInput, InputMethodManager.SHOW_IMPLICIT);"));
        assertFalse("focus must not run from onResume (prevents keyboard loops on back)",
                source.substring(source.indexOf("public void onResume()"), source.indexOf("private void openScannedUserSheetIfAuthenticated"))
                        .contains("focusSearchOnOpen"));
    }

    private static String byName(Document doc, String name) {
        NodeList nodes = doc.getElementsByTagName("string");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element node = (Element) nodes.item(i);
            if (name.equals(node.getAttribute("name"))) {
                return node.getTextContent().trim();
            }
        }
        return null;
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
