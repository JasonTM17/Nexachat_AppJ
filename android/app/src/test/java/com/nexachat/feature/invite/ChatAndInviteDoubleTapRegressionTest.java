package com.nexachat.feature.invite;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import java.io.File;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.junit.Test;
/** Guards friend-invite and forwarded-message chat navigation against repeat taps. */
public final class ChatAndInviteDoubleTapRegressionTest {

    @Test
    public void repeatActionWindowBlocksDoubleTapAndAllowsLaterAction() throws Exception {
        Class<?> cls = Class.forName("com.nexachat.core.common.SafeNavigation");
        Method m = cls.getMethod("shouldAcceptRepeatAction", long.class, long.class, long.class);
        assertTrue((boolean) m.invoke(null, -1L, 1000L, 600L));
        assertFalse((boolean) m.invoke(null, 1000L, 1000L, 600L));
        assertFalse((boolean) m.invoke(null, 1000L, 1450L, 600L));
        assertTrue((boolean) m.invoke(null, 1000L, 1600L, 600L));
        assertTrue("Clock rollback must never lock user out permanently",
                (boolean) m.invoke(null, 1000L, 900L, 600L));
    }

    @Test
    public void chatOpenConversationBlocksDuplicateChatPushOnDoubleTap() throws Exception {
        String source = readMain("com/nexachat/feature/chat/ui/ChatFragment.java");
        int start = source.indexOf("private void openConversation(String id) {");
        assertTrue(start > 0);
        int end = source.indexOf("private NavController safeNavController()", start);
        assertTrue(end > start);
        String slice = source.substring(start, end);

        assertTrue(slice.contains("bubbleMode"));
        assertTrue(slice.contains("!isAdded()") || slice.contains("isAdded()"));
        assertTrue(slice.contains("isStateSaved()"));
        assertTrue(slice.contains("safeNavController()"));
        assertTrue("Must verify current destination is chatFragment before pushing another chat",
                slice.contains("R.id.chatFragment"));
        assertTrue("Must not push a duplicate of the conversation already on screen",
                slice.contains("ARG_CONVERSATION_ID"));
        assertTrue("Same-destination chat pushes need a repeat-tap debounce window",
                slice.contains("shouldAcceptRepeatAction("));
        assertTrue(slice.contains("lastOpenConversationNavAtMs = now"));
        assertTrue(slice.contains("IllegalArgumentException"));
        assertFalse("Must not bypass safeNavController with a raw NavHostFragment lookup",
                slice.contains("NavHostFragment.findNavController"));
    }

    @Test
    public void inviteJoinBackOpenChatAndSignInGuardRepeatTapsAndBusyState() throws Exception {
        String source = readMain("com/nexachat/feature/invite/ui/InviteJoinFragment.java");

        int backStart = source.indexOf("private void navigateBackOrInbox() {");
        int backEnd = source.indexOf("private void render(", backStart);
        assertTrue(backStart > 0 && backEnd > backStart);
        String backSlice = source.substring(backStart, backEnd);
        assertTrue(backSlice.contains("isStateSaved()"));
        assertTrue(backSlice.contains("R.id.inviteJoinFragment"));
        assertTrue(backSlice.contains("SafeNavigation.navigateIfAt("));

        int chatStart = source.indexOf("private void openChat() {");
        int chatEnd = source.indexOf("@Override", chatStart);
        assertTrue(chatStart > 0 && chatEnd > chatStart);
        String chatSlice = source.substring(chatStart, chatEnd);
        assertTrue(chatSlice.contains(
                "SafeNavigation.navigateIfAt(this, R.id.inviteJoinFragment, R.id.chatFragment, args)"));
        assertTrue(source.contains("binding.openChatButton.setEnabled(!state.isBusy())"));

        assertTrue("Sign-in action must go through a guarded helper",
                source.contains("private void openLoginForInvite()"));
        int loginStart = source.indexOf("private void openLoginForInvite() {");
        int loginEnd = source.indexOf("private void openChat()", loginStart);
        assertTrue(loginStart > 0 && loginEnd > loginStart);
        String loginSlice = source.substring(loginStart, loginEnd);
        assertTrue(loginSlice.contains("R.id.inviteJoinFragment"));
        assertTrue(loginSlice.contains("isStateSaved()"));
        assertTrue(loginSlice.contains("IllegalArgumentException"));
        assertFalse("Repeat taps must not hit raw unguarded action navigation",
                source.contains("NavHostFragment.findNavController(this).navigate("));
    }

    private static String readMain(String relativePackagePath) throws Exception {
        String[] roots = {
                "src/main/java/",
                "app/src/main/java/",
                "android/app/src/main/java/"
        };
        for (String root : roots) {
            File f = new File(root + relativePackagePath);
            if (f.isFile()) {
                return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            }
        }
        throw new IllegalStateException("Source not found for " + relativePackagePath);
    }
}
