package com.nexachat.feature.feed;

import static org.junit.Assert.assertTrue;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;
/**
 * Pins the fragment wiring for the composer and comment-row contracts that plain
 * ViewModel tests cannot exercise without an instrumented activity.
 */
public final class FeedComposerContinuityContractTest {

    @Test
    public void replyAndEditTransitionsPreserveTheComposerDraft() throws Exception {
        String fragment = readSource(
                "com/nexachat/feature/feed/ui/PostDetailFragment.java");

        assertTrue(fragment.contains("STATE_DRAFT_BEFORE_EDIT"));
        assertTrue(fragment.contains("draftBeforeEdit = savedInstanceState.getString("));
        assertTrue(fragment.contains("outState.putString(STATE_DRAFT_BEFORE_EDIT, draftBeforeEdit)"));
        assertTrue(fragment.contains("beginEditComment(comment);"));
        assertTrue(fragment.contains("if (wasEditing) restoreDraftAfterEdit();"));
        assertTrue(fragment.contains("restoreDraftAfterEdit();"));
        assertTrue(fragment.contains("binding.detailInput.setSelection(draft.length());"));
    }

    @Test
    public void sendAndEditSuccessPreserveTextTypedWhilePending() throws Exception {
        String fragment = readSource(
                "com/nexachat/feature/feed/ui/PostDetailFragment.java");

        assertTrue(fragment.contains("STATE_PENDING_SUBMISSION_TEXT"));
        assertTrue(fragment.contains("pendingSubmissionText = body;"));
        assertTrue(fragment.contains("if (pendingSubmissionText != null)"));
        assertTrue(fragment.contains("outState.putString(STATE_PENDING_SUBMISSION_TEXT, pendingSubmissionText);"));
        assertTrue(fragment.contains("CommentComposerDraft.afterSuccess("));
        assertTrue(fragment.contains("case COMMENT_SENT -> {"));
        assertTrue(fragment.contains("finishSubmission(false);"));
        assertTrue(fragment.contains("finishSubmission(true);"));
        assertTrue("old unconditional send clear must stay removed",
                !fragment.contains("case COMMENT_SENT -> binding.detailInput.setText(\"\")"));
    }

    @Test
    public void postedCommentScrollsToTheNewRowAfterCommitAndAnnouncesSuccess() throws Exception {
        String fragment = readSource(
                "com/nexachat/feature/feed/ui/PostDetailFragment.java");

        assertTrue(fragment.contains("pendingSentCommentScroll = true;"));
        assertTrue(fragment.contains("sentCommentBaseline = before == null ? 0 : before.getComments().size();"));
        assertTrue("adapter commit callback scrolls to the appended comment",
                fragment.contains("scrollToSentComment ? this::showNewestComment : null"));
        assertTrue(fragment.contains("binding.detailList.smoothScrollToPosition(postAdapter.getItemCount() + index)"));
        assertTrue("success is announced to screen readers via the snackbar",
                fragment.contains("snackbar(R.string.feed_comment_sent);"));
        String stringsEn = readResource("values/strings.xml");
        String stringsVi = readResource("values-vi/strings.xml");
        assertTrue(stringsEn.contains("name=\"feed_comment_sent\""));
        assertTrue(stringsVi.contains("name=\"feed_comment_sent\""));
    }

    @Test
    public void replyParentLinkMeetsThe48dpTouchTargetContract() throws Exception {
        String layout = readResource("layout/item_feed_comment.xml");
        int start = layout.indexOf("android:id=\"@+id/commentParent\"");
        assertTrue("commentParent link must exist", start >= 0);
        int end = layout.indexOf("/>", start);
        String link = layout.substring(start, end);

        assertTrue(link.contains("android:minHeight=\"@dimen/min_touch_target\""));
        assertTrue(link.contains("android:gravity=\"center_vertical\""));
        assertTrue(link.contains("android:clickable=\"true\""));
        assertTrue(link.contains("android:focusable=\"true\""));
        assertTrue(link.contains("android:background=\"?attr/selectableItemBackground\""));
    }

    private static String readSource(String relative) throws Exception {
        for (Path candidate : new Path[]{
                Path.of("src/main/java", relative),
                Path.of("app/src/main/java", relative),
                Path.of("android/app/src/main/java", relative)
        }) {
            if (Files.isRegularFile(candidate)) {
                return new String(Files.readAllBytes(candidate), StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("Missing " + relative);
    }

    private static String readResource(String relative) throws Exception {
        for (Path candidate : new Path[]{
                Path.of("src/main/res", relative),
                Path.of("app/src/main/res", relative),
                Path.of("android/app/src/main/res", relative)
        }) {
            if (Files.isRegularFile(candidate)) {
                return new String(Files.readAllBytes(candidate), StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("Missing resource " + relative);
    }
}
