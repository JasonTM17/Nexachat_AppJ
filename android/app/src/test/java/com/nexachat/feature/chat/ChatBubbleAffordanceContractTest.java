package com.nexachat.feature.chat;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;
/**
 * Bubble windows have no NavHost, so chat actions that would call the nav
 * graph must either be hidden/disabled or hand off to the full app instead of
 * ending in error_generic or a silent no-op.
 */
public final class ChatBubbleAffordanceContractTest {

    @Test
    public void bubbleGroupHeaderDoesNotAdvertiseADeadEndClick() throws IOException {
        String source = read("src/main/java/com/nexachat/feature/chat/ui/ChatFragment.java");
        int start = source.indexOf("private void bindGroupInfoShortcut(");
        int end = source.indexOf("private void openPeerProfile()", start);
        assertTrue(start >= 0 && end > start);
        String body = source.substring(start, end);
        int bubbleGuard = body.indexOf("if (bubbleMode && group)");
        int actionReplace = body.indexOf("replaceAccessibilityAction");
        assertTrue("group header must branch before wiring the click action",
                bubbleGuard >= 0 && bubbleGuard < actionReplace);
        String guard = body.substring(bubbleGuard, actionReplace > bubbleGuard ? bubbleGuard + 700 : body.length());
        assertTrue("header click listener cleared in bubble mode", guard.contains("setOnClickListener(null)"));
        assertTrue("header is not clickable in bubble mode", guard.contains("setClickable(false)"));
        assertTrue("avatar hit target cleared in bubble mode",
                guard.contains("chatHeaderAvatarHit.setOnClickListener(null)"));
        assertTrue("group header click must bail out before the NavHost action label",
                guard.contains("return;"));
    }

    @Test
    public void bubbleNavDestinationsHandOffToTheFullAppInsteadOfErroring() throws IOException {
        String source = read("src/main/java/com/nexachat/feature/chat/ui/ChatFragment.java");
        assertHandoff(source, "private void openEncryption()", "private String chatAccountId()");
        assertHandoff(source, "private void openStarred()", "private void confirmBlockPeer()");
        assertHandoff(source, "private void openGroupBoard()", "private void openArchive()");
        assertHandoff(source, "private void openArchive()", "private void showAsk(");
        int openMedia = source.indexOf("public void onOpenMedia(");
        int openMediaEnd = source.indexOf("public void onOpenFile(", openMedia);
        assertTrue(openMedia >= 0 && openMediaEnd > openMedia);
        String mediaBody = source.substring(openMedia, openMediaEnd);
        assertTrue("bubble media tap hands off to the full app",
                mediaBody.contains("if (bubbleMode) {") && mediaBody.contains("openInFullApp(null);"));
    }

    @Test
    public void bubbleMediaAndContactActionsRouteThroughTheFullAppHandoff() throws IOException {
        String actions = read("src/main/java/com/nexachat/feature/chat/service/ChatAttachmentActions.java");
        String fragment = read("src/main/java/com/nexachat/feature/chat/ui/ChatFragment.java");
        assertTrue(actions.contains("private final boolean bubbleMode;"));
        assertTrue(actions.contains("private final java.util.function.BiConsumer<String, String> openInFullApp;"));
        int media = actions.indexOf("void onOpenMedia(");
        int mediaEnd = actions.indexOf("void onOpenFile(", media);
        assertTrue(media >= 0 && mediaEnd > media);
        String mediaBody = actions.substring(media, mediaEnd);
        assertTrue("bubble media open hands off with the conversation id",
                mediaBody.contains("if (bubbleMode)") && mediaBody.contains("openInFullApp.accept(conversationId, null);"));
        int contact = actions.indexOf("void onMessageContact(");
        int contactEnd = actions.indexOf("void onOpenMedia(", contact);
        assertTrue(contact >= 0 && contactEnd > contact);
        String contactBody = actions.substring(contact, contactEnd);
        assertTrue("bubble contact message hands off to the resolved conversation",
                contactBody.contains("if (bubbleMode)") && contactBody.contains("openInFullApp.accept(resolvedConversationId, null);"));
        assertTrue("ChatFragment wires bubble mode and the full-app launcher into attachment actions",
                fragment.contains("contactsRepository, contactPicker, conversationId, bubbleMode, this::openInFullApp"));
    }

    private static void assertHandoff(String source, String startMarker, String endMarker) {
        int start = source.indexOf(startMarker);
        int end = source.indexOf(endMarker, start);
        assertTrue("missing " + startMarker, start >= 0 && end > start);
        String body = source.substring(start, end);
        int bubble = body.indexOf("if (bubbleMode)");
        int nav = body.indexOf("SafeNavigation.navigateIfAt");
        assertTrue(startMarker + " must handle bubble mode before navigating",
                bubble >= 0 && (nav < 0 || bubble < nav));
        assertTrue(startMarker + " must hand off to openInFullApp in bubble mode",
                body.contains("openInFullApp(null);"));
        assertFalse(startMarker + " must not show error_generic to bubble users",
                body.substring(bubble, Math.min(body.length(), bubble + 180)).contains("error_generic"));
    }

    private static String read(String relative) throws IOException {
        for (String prefix : new String[] {"", "android/app/", "app/"}) {
            Path path = Path.of(prefix + relative);
            if (Files.isRegularFile(path)) {
                return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("Could not locate " + relative);
    }
}
