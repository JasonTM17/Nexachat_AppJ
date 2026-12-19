package com.nexachat.feature.ask;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.file.Path;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** Wiring contract for Ask sheet scrolling, accessibility, and history verification. */
public final class AskSheetContractTest {

    private static final String ANDROID = "http://schemas.android.com/apk/res/android";
    private static final String SHEET_SOURCE =
            "src/main/java/com/nexachat/feature/ask/AskBottomSheetFragment.java";

    @Test
    public void renderScrollsToBottomWhenTurnsGrow() throws Exception {
        String source = read(SHEET_SOURCE);
        assertTrue("new turns must trigger a posted scroll to the bottom",
                source.contains("fullScroll(View.FOCUS_DOWN)"));
        int call = source.indexOf("fullScroll");
        int post = source.lastIndexOf(".post(", call);
        int arrow = source.lastIndexOf("->", call);
        assertTrue("the scroll must run inside a posted runnable",
                post >= 0 && arrow > post);
        String runnable = source.substring(arrow, source.indexOf(";", call));
        assertFalse("the posted runnable must not dereference binding;"
                        + " onDestroyView nulls it before the runnable may run",
                runnable.contains("binding."));
    }

    @Test
    public void askCounterIsAPoliteLiveRegion() throws Exception {
        assertEquals("polite", sheetView("askCounter").getAttributeNS(ANDROID, "accessibilityLiveRegion"));
    }

    @Test
    public void historyStatusAndRetryAreAccessibleAndInitiallyHidden() throws Exception {
        Element message = sheetView("askHistoryMessage");
        assertEquals("polite", message.getAttributeNS(ANDROID, "accessibilityLiveRegion"));
        assertEquals("gone", message.getAttributeNS(ANDROID, "visibility"));

        Element retry = sheetView("askHistoryRetry");
        assertEquals("gone", retry.getAttributeNS(ANDROID, "visibility"));
        assertEquals("@dimen/min_touch_target", retry.getAttributeNS(ANDROID, "minHeight"));
        assertEquals("@string/ask_history_retry", retry.getAttributeNS(ANDROID, "text"));
    }

    @Test
    public void historyChecksBindToTheSheetAndTheOwningCitationTurn() throws Exception {
        String source = read(SHEET_SOURCE);
        assertTrue(source.contains("viewModel.getHistoryState().observe(getViewLifecycleOwner(), this::renderHistory)"));
        assertTrue(source.contains("binding.askHistoryRetry.setOnClickListener(ignored -> viewModel.retryHistory())"));
        assertTrue(source.contains("handleCitationClick(turn, target)"));

        String startAndStop = source.substring(source.indexOf("public void onStart()"), source.indexOf("public void onDismiss("));
        assertTrue(startAndStop.contains("viewModel.onHistoryVisible()"));
        String stop = startAndStop.substring(startAndStop.indexOf("public void onStop()"));
        assertTrue(stop.contains("viewModel.onHistoryHidden()"));
        assertTrue("clear old answer and citation views even if LiveData is inactive",
                stop.contains("renderTurns(List.of())"));

        String click = source.substring(source.indexOf("private void handleCitationClick("),
                source.indexOf("private void dismissSheet()"));
        int verifyCall = click.indexOf("viewModel.openCitation(turn, target, verified ->");
        int bindingGuard = click.indexOf("binding != sourceBinding");
        int performJump = click.indexOf("selectedSource = verified;");
        assertTrue("dismiss only for the approved jump from the same active view",
                verifyCall >= 0 && bindingGuard > verifyCall && performJump > bindingGuard
                        && click.indexOf("dismiss();") > performJump);
    }

    @Test
    public void followUpInputStaysEnabledWhileAnAnswerLoads() throws Exception {
        String source = read(SHEET_SOURCE);
        assertFalse("typing the next question must never be blocked by a loading answer",
                source.contains("askQuestion.setEnabled("));

        int send = source.indexOf("binding.askSend.setEnabled(");
        assertTrue("the send action must stay gated", send >= 0);
        String sendGate = source.substring(send, source.indexOf(';', send));
        assertTrue("only the send action follows the ask model's loading/retry state",
                sendGate.contains("canStartQuestion")
                        && sendGate.contains("getDraft().trim().isEmpty()"));
    }

    @Test
    public void liveAnnouncementAndStructuredAnswerWiringAreScoped() throws Exception {
        Element live = sheetView("askLiveAnnouncement");
        assertEquals("polite", live.getAttributeNS(ANDROID, "accessibilityLiveRegion"));
        assertEquals("yes", live.getAttributeNS(ANDROID, "importantForAccessibility"));
        assertEquals("false", live.getAttributeNS(ANDROID, "focusable"));
        assertEquals("0", live.getAttributeNS(ANDROID, "alpha"));

        String source = read(SHEET_SOURCE);
        assertTrue(source.contains("AskSuggestions.forConversation(group, conversationName)"));
        assertTrue(source.contains("onSuggestionClick"));
        int fill = source.indexOf("private void fillDraftFromSuggestion(");
        int nextMethod = source.indexOf("private void handleCitationClick(");
        assertTrue("chip tap handler must exist before citation handling", fill >= 0 && nextMethod > fill);
        String chipHandler = source.substring(fill, nextMethod);
        assertTrue(chipHandler.contains("viewModel.updateDraft(next)"));
        assertTrue(chipHandler.contains("input.requestFocus()"));
        assertTrue(chipHandler.contains("setSelection"));
        assertFalse("chips fill the editable draft and must never auto-send",
                chipHandler.contains("submit("));
        assertTrue(source.contains("AskNotFoundCopy.clarificationText(requireContext(), lastTurn)"));
        assertTrue(source.contains("R.plurals.ask_answer_ready"));

        String viewModel = read("src/main/java/com/nexachat/feature/ask/AskViewModel.java");
        assertTrue("abstain clears the matching composer draft",
                viewModel.contains("turn.getStatus() == AskTurn.Status.NOT_FOUND"));
        String chat = read("src/main/java/com/nexachat/feature/chat/ChatFragment.java");
        assertTrue("direct chats pass the peer name into Ask starters",
                chat.contains("state.getPeerName() : null"));
    }

    @Test
    public void answerCardContainsStructuredBlocksAndChipSections() throws Exception {
        for (String id : new String[]{"askAnswerSummary", "askAnswerBlocks", "askTurnClarification",
                "askTurnSuggestionsLabel", "askTurnSuggestions"}) {
            Element node = turnView(id);
            assertEquals(id, "wrap_content", node.getAttributeNS(ANDROID, "layout_height"));
            assertEquals(id, "", node.getAttributeNS(ANDROID, "maxLines"));
            assertEquals(id, "", node.getAttributeNS(ANDROID, "ellipsize"));
        }
    }

    private static Element turnView(String id) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        Document document = factory.newDocumentBuilder()
                .parse(Path.of("src/main/res/layout/item_ask_turn.xml").toFile());
        NodeList nodes = document.getElementsByTagName("*");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element node = (Element) nodes.item(i);
            if (("@+id/" + id).equals(node.getAttributeNS(ANDROID, "id"))) {
                return node;
            }
        }
        throw new AssertionError("Missing " + id + " in item_ask_turn.xml");
    }

    private static Element sheetView(String id) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        Document document = factory.newDocumentBuilder()
                .parse(Path.of("src/main/res/layout/bottom_sheet_ask_chat.xml").toFile());
        NodeList nodes = document.getElementsByTagName("*");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element node = (Element) nodes.item(i);
            if (("@+id/" + id).equals(node.getAttributeNS(ANDROID, "id"))) {
                return node;
            }
        }
        throw new AssertionError("Missing " + id + " in bottom_sheet_ask_chat.xml");
    }

    private static String read(String relative) throws IOException {
        return new String(Files.readAllBytes(Path.of(relative)), StandardCharsets.UTF_8);
    }
}
