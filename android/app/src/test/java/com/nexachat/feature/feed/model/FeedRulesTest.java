package com.nexachat.feature.feed.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import com.nexachat.core.ui.support.ReactionExtraCatalog;
import com.nexachat.core.ui.support.ReactionSet;
import java.util.List;
import org.junit.Test;
import com.nexachat.feature.feed.repository.FeedRepository;
public final class FeedRulesTest {

    @Test public void normalizeTrimsAndDropsBlankBodies() {
        assertEquals("hello", FeedRules.normalize("  hello  "));
        assertNull(FeedRules.normalize(null));
        assertNull(FeedRules.normalize(""));
        assertNull(FeedRules.normalize("   \n\t "));
    }

    @Test public void normalizeSearchQueryTrimsAndCapsAtMaxLength() {
        assertNull(FeedRules.normalizeSearchQuery(null));
        assertNull(FeedRules.normalizeSearchQuery("   "));
        assertNull(FeedRules.normalizeSearchQuery(" \u3000 "));
        assertEquals("xin chào", FeedRules.normalizeSearchQuery("  xin chào  "));
        assertEquals("xin chào", FeedRules.normalizeSearchQuery("\u3000xin chào\u3000"));
        assertEquals(64, FeedRules.MAX_SEARCH_LENGTH);
        assertEquals(64, FeedRules.normalizeSearchQuery("x".repeat(150)).length());
        assertEquals("ab", FeedRules.normalizeSearchQuery("a\0b"));
        assertNull(FeedRules.normalizeSearchQuery("\0\0"));
    }

    @Test public void lengthCountsTheTrimmedBody() {
        assertEquals(0, FeedRules.length(null));
        assertEquals(0, FeedRules.length("   "));
        assertEquals(5, FeedRules.length("  hello  "));
    }

    @Test public void aPostNeedsTextOrAnImage() {
        assertFalse(FeedRules.canSubmitPost(null, false));
        assertFalse(FeedRules.canSubmitPost("   ", false));
        assertTrue(FeedRules.canSubmitPost("hello", false));
        assertTrue(FeedRules.canSubmitPost(null, true));
        assertTrue(FeedRules.canSubmitPost("   ", true));
    }

    @Test public void aVideoPostRequiresANonBlankCaption() {
        assertFalse(FeedRules.canSubmitPost(null, false, true));
        assertFalse(FeedRules.canSubmitPost("   ", false, true));
        assertTrue(FeedRules.canSubmitPost("caption", false, true));
        assertFalse(FeedRules.canSubmitPost("a".repeat(FeedRules.MAX_POST_LENGTH + 1), false, true));
    }

    @Test public void editingAPostRequiresANonBlankCaptionWithinLimit() {
        assertFalse(FeedRules.canSubmitEditedPost(null));
        assertFalse(FeedRules.canSubmitEditedPost("   "));
        assertTrue(FeedRules.canSubmitEditedPost("updated"));
        assertFalse(FeedRules.canSubmitEditedPost("a".repeat(FeedRules.MAX_POST_LENGTH + 1)));
    }

    @Test public void aPostBodyMustFitTheServerLimit() {
        assertTrue(FeedRules.canSubmitPost("a".repeat(FeedRules.MAX_POST_LENGTH), false));
        assertFalse(FeedRules.canSubmitPost("a".repeat(FeedRules.MAX_POST_LENGTH + 1), false));
        assertFalse("an over-long body is refused even with an image",
                FeedRules.canSubmitPost("a".repeat(FeedRules.MAX_POST_LENGTH + 1), true));
    }

    @Test public void aCommentNeedsTextAndMustFitTheServerLimit() {
        assertFalse(FeedRules.canSubmitComment(null));
        assertFalse(FeedRules.canSubmitComment("  "));
        assertTrue(FeedRules.canSubmitComment("hi"));
        assertTrue(FeedRules.canSubmitComment("a".repeat(FeedRules.MAX_COMMENT_LENGTH)));
        assertFalse(FeedRules.canSubmitComment("a".repeat(FeedRules.MAX_COMMENT_LENGTH + 1)));
    }

    @Test public void aReactionPillIsInsetToReachTheTouchTargetWithoutGrowingTheLook() {
        assertEquals(8, FeedRules.reactionPillInset(48, 32));
        assertEquals(0, FeedRules.reactionPillInset(32, 32));
        assertEquals(0, FeedRules.reactionPillInset(24, 32));
        assertEquals(12, FeedRules.reactionPillInset(60, 36));
    }

    @Test public void rateLimitingIsReadFromTheApiFailure() {
        assertFalse(FeedRules.isRateLimited(null));
        assertFalse(FeedRules.isRateLimited(new IllegalStateException("boom")));
        assertTrue(FeedRules.isRateLimited(new FeedApiException(429, null)));
        assertTrue(FeedRules.isRateLimited(new FeedApiException(400, "RATE_LIMITED")));
        assertFalse(FeedRules.isRateLimited(new FeedApiException(404, "POST_NOT_FOUND")));
    }

    @Test public void videoErrorMatchersRecognizeServerCodes() {
        assertTrue(FeedRules.isSocialFeatureDisabled(
                new FeedApiException(403, "SOCIAL_FEATURE_DISABLED")));
        assertFalse(FeedRules.isSocialFeatureDisabled(new FeedApiException(403, "FORBIDDEN")));
        assertTrue(FeedRules.isFileTooLarge(new FeedApiException(413, "FILE_TOO_LARGE")));
        assertTrue(FeedRules.isMimeNotAllowed(new FeedApiException(415, "MIME_NOT_ALLOWED")));
        assertTrue(FeedRules.isMp4Mime("video/mp4"));
        assertTrue(FeedRules.isMp4Mime("VIDEO/MP4"));
        assertTrue(FeedRules.isMp4Mime("video/mp4; codecs=\"avc1.42E01E, mp4a.40.2\""));
        assertTrue(FeedRules.isMp4Mime(" application/mp4 ; charset=utf-8 "));
        assertFalse(FeedRules.isMp4Mime("video/webm"));
        assertFalse(FeedRules.isMp4Mime("video/webm; codecs=\"vp9\""));
        assertTrue(FeedRules.hasIsoBmffFtypBox(new byte[]{0, 0, 0, 20, 'f', 't', 'y', 'p', 'i', 's', 'o', 'm'}));
        assertFalse(FeedRules.hasIsoBmffFtypBox(new byte[]{0, 0, 0, 1}));
    }

    @Test public void nonstandardReactionsCanOnlyBeRemovedByTheirOwner() {
        for (String emoji : List.of("🦖", "🛸")) {
            var owned = List.of(new FeedRepository.Reaction(emoji, 2, true));
            assertEquals(emoji, FeedRules.removalOnlyEmoji(owned));
            assertTrue(FeedRules.canToggleReaction(owned, emoji));
            var others = FeedRules.toggle(owned, emoji, false);
            assertEquals(List.of(new FeedRepository.Reaction(emoji, 1, false)), others);
            assertNull(FeedRules.removalOnlyEmoji(others));
            assertFalse(FeedRules.canToggleReaction(others, emoji));
            assertFalse(FeedRules.canToggleReaction(List.of(), emoji));
        }
        assertNull(FeedRules.removalOnlyEmoji(List.of(new FeedRepository.Reaction("❤️", 1, true))));
        assertTrue(FeedRules.canToggleReaction(List.of(), "❤️"));
    }

    @Test public void extraCatalogReactionsAreSupportedAndRemovable() {
        for (String emoji : List.of("✨", "🏆", "🧡", "🔥")) {
            assertTrue(emoji, FeedRules.isReactionSupported(emoji));
            var owned = List.of(new FeedRepository.Reaction(emoji, 2, true));
            // Extra-catalog reactions are first-class picker choices, not undo-only tiles.
            assertNull(FeedRules.removalOnlyEmoji(owned));
            assertTrue(FeedRules.canToggleReaction(List.of(), emoji));
            assertTrue(FeedRules.canToggleReaction(owned, emoji));
            var others = FeedRules.toggle(owned, emoji, false);
            assertEquals(List.of(new FeedRepository.Reaction(emoji, 1, false)), others);
            assertTrue("a supported emoji stays selectable even when someone else owns it",
                    FeedRules.canToggleReaction(others, emoji));
        }
        for (String emoji : ReactionExtraCatalog.all()) {
            assertTrue(emoji, FeedRules.isReactionSupported(emoji));
            assertTrue(emoji, FeedRules.canToggleReaction(List.of(), emoji));
        }
    }

    @Test public void primaryReactionsStaySupportedAndUnchanged() {
        String[] expected = {"👍", "❤️", "😂", "😮", "😢", "🙏"};
        assertEquals(expected.length, ReactionSet.size());
        for (int i = 0; i < expected.length; i++) {
            assertEquals(expected[i], ReactionSet.emoji(i));
            assertTrue(expected[i], FeedRules.isReactionSupported(expected[i]));
            assertTrue(FeedRules.canToggleReaction(List.of(), expected[i]));
            assertNull(FeedRules.removalOnlyEmoji(
                    List.of(new FeedRepository.Reaction(expected[i], 1, true))));
        }
        assertFalse(FeedRules.isReactionSupported(null));
        assertFalse(FeedRules.isReactionSupported(""));
        assertFalse(FeedRules.isReactionSupported("🦖"));
    }

    @Test public void hasReactionReadsOnlyTheCallersOwnReaction() {
        List<FeedRepository.Reaction> reactions = List.of(
                new FeedRepository.Reaction("\uD83D\uDC4D", 4, false),
                new FeedRepository.Reaction("\u2764\uFE0F", 2, true));

        assertFalse(FeedRules.hasReaction(reactions, "\uD83D\uDC4D"));
        assertTrue(FeedRules.hasReaction(reactions, "\u2764\uFE0F"));
        assertFalse(FeedRules.hasReaction(reactions, "\uD83D\uDE02"));
        assertFalse(FeedRules.hasReaction(List.of(), "\uD83D\uDC4D"));
    }

    @Test public void togglingANewEmojiAppendsIt() {
        List<FeedRepository.Reaction> next = FeedRules.toggle(
                List.of(new FeedRepository.Reaction("\uD83D\uDC4D", 4, false)),
                "\u2764\uFE0F", true);

        assertEquals(List.of(
                new FeedRepository.Reaction("\uD83D\uDC4D", 4, false),
                new FeedRepository.Reaction("\u2764\uFE0F", 1, true)), next);
    }

    @Test public void togglingAnExistingEmojiKeepsItsSlot() {
        List<FeedRepository.Reaction> next = FeedRules.toggle(
                List.of(
                        new FeedRepository.Reaction("\uD83D\uDC4D", 4, false),
                        new FeedRepository.Reaction("\u2764\uFE0F", 2, false)),
                "\u2764\uFE0F", true);

        assertEquals(List.of(
                new FeedRepository.Reaction("\uD83D\uDC4D", 4, false),
                new FeedRepository.Reaction("\u2764\uFE0F", 3, true)), next);
    }

    @Test public void switchingReactionReplacesTheCallersPreviousEmoji() {
        List<FeedRepository.Reaction> next = FeedRules.toggle(
                List.of(
                        new FeedRepository.Reaction("\uD83D\uDC4D", 4, true),
                        new FeedRepository.Reaction("\u2764\uFE0F", 2, false)),
                "\u2764\uFE0F", true);

        assertEquals(List.of(
                new FeedRepository.Reaction("\uD83D\uDC4D", 3, false),
                new FeedRepository.Reaction("\u2764\uFE0F", 3, true)), next);
    }

    @Test public void switchingDropsAPreviousSoleReaction() {
        List<FeedRepository.Reaction> next = FeedRules.toggle(
                List.of(
                        new FeedRepository.Reaction("\uD83D\uDC4D", 1, true),
                        new FeedRepository.Reaction("\u2764\uFE0F", 1, false)),
                "\u2764\uFE0F", true);

        assertEquals(List.of(
                new FeedRepository.Reaction("\u2764\uFE0F", 2, true)), next);
    }

    @Test public void removingAnEmojiDoesNotTouchAnotherMineReactionFromStaleState() {
        List<FeedRepository.Reaction> next = FeedRules.toggle(
                List.of(
                        new FeedRepository.Reaction("\uD83D\uDC4D", 2, true),
                        new FeedRepository.Reaction("\u2764\uFE0F", 3, true)),
                "\uD83D\uDC4D", false);

        assertEquals(List.of(
                new FeedRepository.Reaction("\uD83D\uDC4D", 1, false),
                new FeedRepository.Reaction("\u2764\uFE0F", 3, true)), next);
    }

    @Test public void removingTheLastReactionDropsTheEmoji() {
        List<FeedRepository.Reaction> next = FeedRules.toggle(
                List.of(
                        new FeedRepository.Reaction("\uD83D\uDC4D", 4, false),
                        new FeedRepository.Reaction("\u2764\uFE0F", 1, true)),
                "\u2764\uFE0F", false);

        assertEquals(List.of(new FeedRepository.Reaction("\uD83D\uDC4D", 4, false)), next);
    }

    @Test public void removingAnAbsentEmojiChangesNothing() {
        List<FeedRepository.Reaction> current =
                List.of(new FeedRepository.Reaction("\uD83D\uDC4D", 4, false));

        assertEquals(current, FeedRules.toggle(current, "\uD83D\uDE02", false));
    }

    @Test public void theToggledListIsImmutable() {
        List<FeedRepository.Reaction> next = FeedRules.toggle(List.of(), "\uD83D\uDC4D", true);

        try {
            next.add(new FeedRepository.Reaction("\u2764\uFE0F", 1, true));
            throw new AssertionError("expected an immutable list");
        } catch (UnsupportedOperationException expected) {
            assertEquals(1, next.size());
        }
    }
}
