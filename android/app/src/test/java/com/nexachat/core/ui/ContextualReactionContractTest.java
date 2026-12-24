package com.nexachat.core.ui;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;
/** Layout and binding guards. Real touch and reuse paths are exercised in FeedPostActionsInstrumentedTest. */
public final class ContextualReactionContractTest {
    @Test public void postsExposeQuickLikeBeforeCommentsAndKeepThePeopleList() throws IOException {
        String layout = read(Path.of("src/main/res/layout/item_feed_post.xml"));
        assertFalse(layout.contains("@+id/postReact\""));
        assertTrue(layout.contains("postLike,postComments,postShare"));
        String posts = source("feed/adapter/PostAdapter");
        assertTrue(posts.contains("ReactionPicker.bind(holder.itemView"));
        assertTrue(posts.contains("picker.bindLongPress(holder.like)"));
        assertTrue(posts.contains("bindLike(holder.like, post)"));
        assertTrue(posts.contains("listener.onReactionPeople(post, reaction.emoji())"));
        assertTrue(posts.contains("holder.reactionStrip.setVisibility(View.GONE)"));
        assertTrue(source("feed/adapter/PostMediaPagerAdapter").contains("picker.bindMedia("));
    }

    @Test public void onlyPostsAndReelsOfferUndoForAnOwnedNonstandardReaction() throws IOException {
        String undo = "picker.offerRemoval(FeedRules.removalOnlyEmoji(post.reactions()))";
        assertTrue(source("feed/adapter/PostAdapter").contains(undo));
        assertTrue(source("feed/adapter/ShortVideoPagerAdapter").contains(undo));
        assertFalse(source("chat/adapter/MessageBubbleBinder").contains("offerRemoval("));
    }

    @Test public void videoPostsHaveOnlyAConditionalSummary() throws IOException {
        String layout = read(Path.of("src/main/res/layout/fragment_short_video.xml"));
        // TikTok-style reels have one heart control plus a conditional people-list summary,
        // never a strip of per-emoji reaction choices.
        assertTrue(layout.contains("clipLikeButton"));
        assertFalse(layout.contains("clipReactionStrip"));
        assertFalse(layout.contains("clipReactionChoice"));
        assertTrue(source("feed/adapter/ShortVideoPagerAdapter").contains("ReactionPicker.bind(holder.itemView"));
        String fragment = source("feed/ui/ShortVideoFragment");
        assertTrue(fragment.contains("clipReactionCount.setClickable(total > 0)"));
        assertTrue(fragment.contains("clipReactionCount.setContentDescription(total > 0"));
        assertTrue(fragment.contains("clipLikeButton.setImageResource(liked ? R.drawable.ic_heart_filled"));
    }

    @Test public void messagesKeepTheirActionsAndOnlyOfferThePickerForSentReadableRows() throws IOException {
        String chat = source("chat/adapter/MessageBubbleBinder");
        int bind = chat.indexOf("ReactionPicker.bind(root");
        assertTrue(bind > 0);
        String conditions = chat.substring(Math.max(0, bind - 350), bind);
        assertTrue(conditions.contains("!tombstone"));
        assertTrue(conditions.contains("!message.isDecryptFailed()"));
        assertTrue(conditions.contains("ChatBubbleRules.isMessageReplyable("));
        String actions = chat.substring(bind, Math.min(chat.length(), bind + 550));
        assertTrue(actions.contains("actionListener.onMessageLongPress(message.getId())"));
        assertTrue(actions.contains("actionListener.onReactionTap(message.getId(), emoji)"));
        assertTrue(chat.contains("ReactionPicker.openFromChild("));
    }

    private static String read(Path path) throws IOException {
        return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
    }

    private static String source(String name) throws IOException {
        return read(Path.of("src/main/java/com/nexachat/feature/" + name + ".java"));
    }
}
