package com.nexachat.ux;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;
/**
 * Repeat taps on group-info tiles/rows and chat shared-content cards must not
 * push duplicate destinations, double-request a chat, or pop past the chat screen.
 */
public final class RepeatTapNavigationContractTest {

    @Test
    public void groupInfoOpensAndExitsAreGuardedAgainstRepeatTaps() throws Exception {
        String source = read("com/nexachat/feature/group/service/GroupInfoActions.java");
        assertTrue("media/starred tiles must push through the destination guard",
                source.contains("SafeNavigation.navigateIfAt(fragment, R.id.groupDetailFragment, destination, args)"));
        assertFalse("must not keep an unguarded raw navigate for tiles",
                source.contains("findNavController(fragment).navigate(destination, args)"));

        String search = slice(source, "ui.searchTile.setOnClickListener", 500);
        int guard = search.indexOf("if (!onGroupDetailDestination()) return;");
        int result = search.indexOf("setFragmentResult(");
        int up = search.indexOf("navigateUp()");
        assertTrue("search tile must check the current destination before popping",
                guard >= 0 && guard < result && result < up);

        String pins = slice(source, "pinDialog = dialogs.track(", 900);
        int pinGuard = pins.indexOf("if (!onGroupDetailDestination()) return;");
        int pinUp = pins.indexOf("navigateUp()");
        assertTrue("pin jump must check the current destination before popping",
                pinGuard >= 0 && pinGuard < pinUp);

        String helper = methodBody(source, "private boolean onGroupDetailDestination()");
        assertTrue(helper.contains("!fragment.isAdded() || fragment.isStateSaved()"));
        assertTrue(helper.contains("current.getId() == R.id.groupDetailFragment"));
    }

    @Test
    public void chatSharedContentNavigationIsGuardedAgainstRepeatTaps() throws Exception {
        String source = read("com/nexachat/feature/chat/service/ChatAttachmentActions.java");
        assertTrue(source.contains("private boolean contactChatInFlight;"));

        String contact = methodBody(source, "void onMessageContact(");
        int set = contact.indexOf("contactChatInFlight = true;");
        int subscribe = contact.indexOf(".subscribe(");
        assertTrue("contact card must claim the in-flight slot before requesting",
                set >= 0 && set < subscribe);
        assertTrue("callbacks must release the contact in-flight slot",
                contact.contains("contactChatInFlight = false;"));
        assertTrue("contact chat push must use the guarded navigation helper",
                contact.contains("SafeNavigation.navigateIfAt(")
                        && contact.contains("R.id.chatFragment, R.id.chatFragment"));
        assertFalse("must not bypass the guard with a raw navigate",
                contact.contains(".navigate(R.id.chatFragment, args)"));
        String detach = methodBody(source, "void detach()");
        assertTrue("detach must reset an abandoned in-flight request",
                detach.contains("contactChatInFlight = false;"));

        String contactStateSaved = bracedBlockAfter(contact, "if (fragment.isStateSaved()) {");
        assertTrue("state-saved contact navigation must hand off to the full app, not drop",
                contactStateSaved.contains("openInFullApp.accept(resolvedConversationId, null);"));

        String media = methodBody(source, "void onOpenMedia(");
        assertTrue("media open must use the guarded push from the chat destination",
                media.contains("SafeNavigation.navigateIfAt(")
                        && media.contains("R.id.chatFragment, R.id.mediaViewerFragment, args, null"));
        assertFalse("media open must not keep a raw navigate call",
                media.contains("NavHostFragment.findNavController(fragment).navigate("));
        String mediaStateSaved = bracedBlockAfter(media, "if (fragment.isStateSaved()) {");
        assertTrue("state-saved media open must hand off to the full-app chat, not drop",
                mediaStateSaved.contains("openInFullApp.accept(conversationId, null);"));
    }

    private static String bracedBlockAfter(String source, String marker) {
        int start = source.indexOf(marker);
        assertTrue("missing " + marker, start >= 0);
        int brace = source.indexOf('{', start);
        assertTrue("missing block opening for " + marker, brace >= 0);
        int depth = 0;
        for (int index = brace; index < source.length(); index++) {
            char c = source.charAt(index);
            if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return source.substring(brace, index + 1);
                }
            }
        }
        throw new AssertionError("Unbalanced block for " + marker);
    }

    private static String slice(String source, String marker, int length) {
        int start = source.indexOf(marker);
        assertTrue("missing " + marker, start >= 0);
        return source.substring(start, Math.min(source.length(), start + length));
    }

    private static String methodBody(String source, String signature) {
        int start = source.indexOf(signature);
        assertTrue("missing method " + signature, start >= 0);
        int brace = source.indexOf('{', start);
        assertTrue("missing method body for " + signature, brace >= 0);
        int depth = 0;
        for (int index = brace; index < source.length(); index++) {
            char c = source.charAt(index);
            if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return source.substring(start, index + 1);
                }
            }
        }
        throw new AssertionError("Unbalanced body for " + signature);
    }

    private static String read(String relative) throws Exception {
        for (Path candidate : new Path[] {
                Path.of("src/main/java", relative),
                Path.of("app/src/main/java", relative),
                Path.of("android/app/src/main/java", relative)}) {
            if (Files.isRegularFile(candidate)) {
                return Files.readString(candidate, StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("Missing " + relative);
    }
}
