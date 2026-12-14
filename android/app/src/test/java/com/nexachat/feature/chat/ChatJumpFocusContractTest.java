package com.nexachat.feature.chat;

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
        String fragment = read("src/main/java/com/nexachat/feature/chat/ChatFragment.java");
        String scroll = fragment.substring(fragment.indexOf("private void scrollToPendingCitation"),
                fragment.indexOf("private int citationPosition"));
        assertTrue(scroll.contains("list.getHeight() - list.getPaddingTop() - list.getPaddingBottom()"));
        assertTrue(scroll.contains("Math.min(viewport / 6,"));
        assertTrue(scroll.contains("manager.scrollToPositionWithOffset(position, contextOffset)"));
    }

    @Test
    public void chatResolvesTheCurrentSourceRowAfterScrollingAndBeforeFocusing() throws IOException {
        String fragment = read("src/main/java/com/nexachat/feature/chat/ChatFragment.java");
        assertTrue(fragment.contains("viewModel.getCitationJumps().observe(getViewLifecycleOwner()"));
        assertTrue(fragment.contains("OneShotPreDrawListener.add(list, () -> focusAttachedCitation(list, jump))"));
        String focus = fragment.substring(fragment.indexOf("private boolean focusAttachedCitation"),
                fragment.indexOf("private void clearPendingCitationFocus"));
        assertTrue(focus.contains("pendingCitationFocus != jump"));
        assertTrue(focus.contains("citationPosition(jump.messageId())"));
        assertTrue(focus.indexOf("finishIfCitationWasRecalled") < focus.indexOf("focusChatView"));
        assertTrue(focus.indexOf("findViewHolderForAdapterPosition") < focus.indexOf("focusChatView"));
        assertTrue(focus.contains("focusChatView(holder.itemView)"));
    }

    @Test
    public void citationFocusResumesAfterSheetWindowClosesBeforeTheDeadline() throws IOException {
        String fragment = read("src/main/java/com/nexachat/feature/chat/ChatFragment.java");
        assertTrue(fragment.contains("focusAttachedCitation(binding.messageList, pendingCitationFocus)"));
        String clear = fragment.substring(fragment.indexOf("private void clearPendingCitationFocus"),
                fragment.indexOf("private void cancelPendingCitationFocus"));
        assertTrue(fragment.contains("citationFocusObserver.addOnWindowFocusChangeListener(citationWindowFocus)"));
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
