package com.nexachat.feature.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;

/** Guards Java focus wiring. The device journey independently checks the visible destination. */
public final class ChatJumpFocusContractTest {
    @Test
    public void citationJumpKeepsRoomAboveTheFirstLineOnCompactScreens() throws IOException {
        String timeline = read("src/main/java/com/nexachat/feature/chat/ChatTimeline.java");
        String scroll = timeline.substring(timeline.indexOf("private void scrollToPendingCitation"),
                timeline.indexOf("private int citationPosition"));
        assertTrue(scroll.contains("list.getHeight() - list.getPaddingTop() - list.getPaddingBottom()"));
        assertTrue(scroll.contains("Math.min(viewport / 6,"));
        assertTrue(scroll.contains("manager.scrollToPositionWithOffset(position, contextOffset)"));
    }

    @Test
    public void chatResolvesTheCurrentSourceRowAfterScrollingAndBeforeFocusing() throws IOException {
        String timeline = read("src/main/java/com/nexachat/feature/chat/ChatTimeline.java");
        String chat = read("src/main/java/com/nexachat/feature/chat/ChatFragment.java");
        assertTrue(chat.contains("viewModel.getCitationJumps().observe(getViewLifecycleOwner()"));
        assertTrue(chat.contains("timeline.renderCitationJump(jump);"));
        assertTrue(chat.contains("timeline.detach();"));
        assertTrue(timeline.contains("OneShotPreDrawListener.add(list, () -> focusAttachedCitation(list, jump))"));
        String focus = timeline.substring(timeline.indexOf("private boolean focusAttachedCitation"),
                timeline.indexOf("private void clearPendingCitationFocus"));
        assertTrue(focus.contains("pendingCitationFocus != jump"));
        assertTrue(focus.contains("citationPosition(jump.messageId())"));
        assertTrue(focus.indexOf("finishIfCitationWasRecalled") < focus.indexOf("focusChatView"));
        assertTrue(focus.indexOf("findViewHolderForAdapterPosition") < focus.indexOf("focusChatView"));
        assertTrue(focus.contains("focusChatView(holder.itemView)"));
    }

    @Test
    public void citationFocusResumesAfterSheetWindowClosesBeforeTheDeadline() throws IOException {
        String timeline = read("src/main/java/com/nexachat/feature/chat/ChatTimeline.java");
        assertTrue(timeline.contains("focusAttachedCitation(binding.messageList, pendingCitationFocus)"));
        String clear = timeline.substring(timeline.indexOf("private void clearPendingCitationFocus"),
                timeline.indexOf("private void cancelPendingCitationFocus"));
        assertTrue(timeline.contains("citationFocusObserver.addOnWindowFocusChangeListener(citationWindowFocus)"));
        assertTrue(clear.contains("ViewTreeObserver observer = citationFocusObserver;"));
        assertTrue(clear.contains("citationFocusObserver = null;"));
        assertTrue(clear.contains("observer.removeOnWindowFocusChangeListener(citationWindowFocus)"));
        assertTrue(clear.contains("removeCallbacks(citationFocusDeadline)"));
    }

    @Test
    public void sourceIsDispatchedAfterSheetDismissal() throws IOException {
        String sheet = read("src/main/java/com/nexachat/feature/ask/AskBottomSheetFragment.java");
        String click = sheet.substring(sheet.indexOf("private void handleCitationClick"),
                sheet.indexOf("private void dismissSheet"));
        int verify = click.indexOf("viewModel.openCitation(turn, target, verified ->");
        int select = click.indexOf("selectedSource = verified;");
        int dismiss = click.indexOf("dismiss();");
        assertTrue(verify >= 0 && select > verify && dismiss > select);
        assertTrue(!click.contains("selectedSource = target;"));

        String dismissal = sheet.substring(sheet.indexOf("public void onDismiss"),
                sheet.indexOf("public void onDestroyView"));
        assertTrue(dismissal.contains("!requireActivity().isChangingConfigurations()"));
        int close = dismissal.indexOf("viewModel.close()");
        int removed = dismissal.indexOf("super.onDismiss(dialog)", close);
        int delivered = dismissal.indexOf("listener.onDismissed(source)", removed);
        assertTrue(close >= 0 && removed > close && delivered > removed);
    }

    @Test
    public void pagedMessageJumpResolvesOnCommitWithBoundedTimeoutFeedback() throws IOException {
        String timeline = read("src/main/java/com/nexachat/feature/chat/ChatTimeline.java");
        int start = timeline.indexOf("private void jumpToLoadedMessage(String messageId)");
        int end = timeline.indexOf("void renderCitationJump");
        assertTrue(start >= 0 && end > start);
        String jump = timeline.substring(start, end);
        assertEquals(1, count(jump, "submitMessages("));
        assertTrue("jump must record the pending target for the commit callback",
                jump.contains("pendingJumpMessageId = messageId;"));
        assertTrue("jump must arm a bounded timeout instead of polling",
                jump.contains("postDelayed(jumpCommitTimeout, JUMP_COMMIT_TIMEOUT_MS)"));
        assertTrue("no retry-poll loop may remain", !jump.contains("awaitLoadedMessage"));
        assertTrue("jump must also resolve targets already present in the adapter",
                jump.contains("resolvePendingJump()"));
        assertTrue(jump.contains("loadedMessageIndex(target)"));
        assertTrue("timeout clears the pulse", jump.contains("clearMessagePulse(target);"));
        assertTrue("timeout surfaces feedback to the user",
                jump.contains("R.string.reply_unavailable"));

        int submit = timeline.indexOf("void submitMessages(List<ChatMessage> messages)");
        int commit = timeline.indexOf("scrollToPendingCitation();", submit);
        int commitEnd = timeline.indexOf("});", commit);
        assertTrue("submitList commit callback must resolve the pending jump after rows commit",
                commit > submit && commitEnd > commit
                        && timeline.substring(commit, commitEnd).contains("resolvePendingJump();"));
        assertTrue("detach must cancel the pending jump timeout",
                timeline.substring(timeline.indexOf("void detach()"),
                        timeline.indexOf("@Nullable ChatViewModel.CitationJumpResult pendingCitation()"))
                        .contains("cancelPendingJump();"));
    }

    private static int count(String text, String needle) {
        int count = 0;
        int from = 0;
        while ((from = text.indexOf(needle, from)) >= 0) {
            count++;
            from += needle.length();
        }
        return count;
    }

    @Test
    public void normalDismissalTracksTheOpenerAndWaitsForWindowFocus() throws IOException {
        String fragment = read("src/main/java/com/nexachat/feature/chat/ChatFragment.java");
        assertTrue(fragment.contains("showAsk(v.getId())"));
        assertTrue(fragment.contains("showAsk(R.id.moreButton)"));
        assertTrue(fragment.contains("putInt(ARG_ASK_OPENER_ID, openerId)"));
        assertTrue(fragment.contains("observer.addOnWindowFocusChangeListener(listener)"));
    }

    private static String read(String path) throws IOException {
        return new String(Files.readAllBytes(Path.of(path)), StandardCharsets.UTF_8);
    }
}
