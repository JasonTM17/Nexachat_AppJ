package com.nexachat.feature.feed;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import com.nexachat.R;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;
import com.nexachat.feature.feed.model.AuthorProfileSheetPolicy;
/**
 * Peer-profile sheet Message action: hidden in the direct chat where it would
 * only bounce back to the same conversation, and a real navigation (never a
 * spinner-then-nothing no-op) from feed, post detail, shorts, activity, and
 * group info.
 */
public final class AuthorProfileMessageActionTest {

    @Test
    public void messageActionPolicyCoversEveryCallerOrigin() {
        int chat = R.id.chatFragment;
        assertEquals(AuthorProfileSheetPolicy.ChatAction.NAVIGATE,
                AuthorProfileSheetPolicy.afterConversationOpened(true, R.id.publicFeedFragment, chat));
        assertEquals(AuthorProfileSheetPolicy.ChatAction.NAVIGATE,
                AuthorProfileSheetPolicy.afterConversationOpened(true, R.id.postDetailFragment, chat));
        assertEquals(AuthorProfileSheetPolicy.ChatAction.NAVIGATE,
                AuthorProfileSheetPolicy.afterConversationOpened(true, R.id.shortVideoFragment, chat));
        assertEquals(AuthorProfileSheetPolicy.ChatAction.NAVIGATE,
                AuthorProfileSheetPolicy.afterConversationOpened(true, R.id.activityFragment, chat));
        assertEquals(AuthorProfileSheetPolicy.ChatAction.NAVIGATE,
                AuthorProfileSheetPolicy.afterConversationOpened(true, R.id.groupDetailFragment, chat));
        assertEquals(AuthorProfileSheetPolicy.ChatAction.DISMISS,
                AuthorProfileSheetPolicy.afterConversationOpened(true, R.id.chatFragment, chat));
        assertEquals(AuthorProfileSheetPolicy.ChatAction.ERROR,
                AuthorProfileSheetPolicy.afterConversationOpened(false, R.id.activityFragment, chat));
        assertEquals(AuthorProfileSheetPolicy.ChatAction.ERROR,
                AuthorProfileSheetPolicy.afterConversationOpened(true, 0, chat));
    }

    @Test
    public void directChatCallerHidesMessage() throws Exception {
        String chat = read("src/main/java/com/nexachat/feature/chat/ui/ChatFragment.java");
        assertTrue("direct chat opens the peer sheet without Message",
                chat.contains("AuthorProfileSheetFragment.forDirectChatPeer("));

        String sheet = read("src/main/java/com/nexachat/feature/feed/ui/AuthorProfileSheetFragment.java");
        assertTrue("forDirectChatPeer passes isMine=false, showFilter=false, showMessage=false",
                sheet.contains("return newInstance(authorId, displayName, avatarUrl, false, false, false);"));
        assertTrue("Message is hidden for own/self and direct-chat origins",
                sheet.contains("isMine || !showMessage ? View.GONE : View.VISIBLE"));
        assertTrue("the 5-arg constructor keeps Message visible for other origins",
                sheet.contains("return newInstance(authorId, displayName, avatarUrl, isMine, showFilterPosts, true);"));
    }

    @Test
    public void activityAndGroupCallersKeepMessageVisible() throws Exception {
        String activity = normalize(read("src/main/java/com/nexachat/feature/activity/ui/ActivityFragment.java"));
        assertTrue("activity follow rows open the sheet with Message visible",
                activity.contains("AuthorProfileSheetFragment.newInstance( item.actorId(), item.actorName(), item.actorAvatarUrl(), false, false)"));
        assertTrue("activity hosts the sheet on its child manager",
                activity.contains("FragmentManager fm = getChildFragmentManager();"));

        String group = normalize(read("src/main/java/com/nexachat/feature/group/ui/GroupDetailFragment.java"));
        assertTrue("group members open the same profile sheet", group.contains("AuthorProfileSheetFragment.newInstance("));
        assertTrue("group member profile sheet hides the feed-only filter",
                group.contains("selected.getAvatarUrl(), isMine, false)"));
        assertTrue("group member sheet shows Message for other members",
                group.contains("boolean isMine = state.getMyUserId() != null && state.getMyUserId().equals(selected.getUserId());"));
    }

    @Test
    public void openChatNavigatesOrDismissesAndNeverLeavesADeadButton() throws Exception {
        String sheet = read("src/main/java/com/nexachat/feature/feed/ui/AuthorProfileSheetFragment.java");
        assertFalse("the old destination whitelist silently returned for chat/activity origins",
                sheet.contains("destination.getId() != R.id.publicFeedFragment"));
        assertTrue(sheet.contains("AuthorProfileSheetPolicy.afterConversationOpened("));
        assertTrue(sheet.contains("R.id.chatFragment)"));
        assertTrue("already in the direct chat closes the sheet",
                sheet.contains("if (action == AuthorProfileSheetPolicy.ChatAction.DISMISS) {"));
        assertTrue("unknown/absent nav shows an inline error instead of a no-op",
                sheet.contains("if (action == AuthorProfileSheetPolicy.ChatAction.ERROR) {")
                        && sheet.contains("showError(R.string.feed_open_chat_error);"));
        assertTrue(sheet.contains("nav.navigate(R.id.chatFragment, args);"));
        assertTrue("missing nav host is caught rather than crashing",
                sheet.contains("catch (IllegalStateException noNavHost)"));

        int ready = sheet.indexOf("onReady.accept(conversationId);");
        int progressGone = sheet.lastIndexOf("binding.authorProfileProgress.setVisibility(View.GONE);", ready);
        int reenable = sheet.lastIndexOf("setActionsEnabled(true);", ready);
        assertTrue("the spinner is cleared before the navigation callback runs", progressGone >= 0);
        assertTrue("actions are re-enabled before the navigation callback runs", reenable >= 0);
    }

    @Test
    public void feedFilterResultFlowIsUnchanged() throws Exception {
        String sheet = read("src/main/java/com/nexachat/feature/feed/ui/AuthorProfileSheetFragment.java");
        int filter = sheet.indexOf("RESULT_FILTER_AUTHOR");
        assertTrue(filter >= 0);
        String filterBlock = sheet.substring(sheet.indexOf("binding.authorProfileFilter.setOnClickListener"),
                sheet.indexOf("binding.authorProfileMessage.setOnClickListener"));
        assertTrue(filterBlock.contains("setFragmentResult(RESULT_FILTER_AUTHOR, result)"));
        assertTrue(filterBlock.contains("dismissAllowingStateLoss()"));
    }

    private static String normalize(String source) {
        return source.replaceAll("\\s+", " ");
    }

    private static String read(String relative) throws Exception {
        for (String prefix : new String[]{"", "android/app/", "app/"}) {
            Path path = Path.of(prefix + relative);
            if (Files.isRegularFile(path)) {
                return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("Could not locate " + relative);
    }
}
