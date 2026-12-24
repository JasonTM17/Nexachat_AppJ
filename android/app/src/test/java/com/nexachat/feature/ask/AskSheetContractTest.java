package com.nexachat.feature.ask;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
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
            "src/main/java/com/nexachat/feature/ask/ui/AskBottomSheetFragment.java";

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
        assertTrue(source.contains("AskNotFoundCopy.serverHint(lastTurn)"));
        assertTrue("abstain announcements avoid duplicating the status with the default hint",
                source.contains("hint.equalsIgnoreCase(base.toString().trim())"));
        assertTrue(source.contains("R.plurals.ask_answer_ready"));

        String viewModel = read("src/main/java/com/nexachat/feature/ask/viewmodel/AskViewModel.java");
        assertTrue("abstain clears the matching composer draft",
                viewModel.contains("turn.getStatus() == AskTurn.Status.NOT_FOUND"));
        String chat = read("src/main/java/com/nexachat/feature/chat/ui/ChatFragment.java");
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

    @Test
    public void newThreadConfirmsBeforeClearingMultiTurnThreads() throws Exception {
        String source = read(SHEET_SOURCE);
        assertTrue("New thread routes through a confirmation-aware handler",
                source.contains("binding.askNewThread.setOnClickListener(ignored -> onNewThreadClicked())"));
        assertTrue(source.contains("AskSheetPolicy.confirmNewThread(turns)"));
        assertTrue("multi-turn clears only after the confirm dialog",
                source.contains("R.string.ask_new_thread_confirm_title")
                        && source.contains("R.string.ask_new_thread_confirm_message"));
        assertTrue("cancel dismisses without clearing, confirm calls clearThread",
                source.contains("setNegativeButton(R.string.ask_cancel, null)")
                        && source.indexOf("viewModel.clearThread();",
                                source.indexOf("R.string.ask_new_thread_confirm_title")) > 0);
        Element newThread = sheetView("askNewThread");
        assertEquals("@string/ask_new_thread", newThread.getAttributeNS(ANDROID, "contentDescription"));
        assertEquals("a plus icon reads as new instead of edit", "@drawable/ic_add",
                newThread.getAttributeNS(ANDROID, "src"));
        Element action = sheetView("askCounter");
        assertEquals("polite", action.getAttributeNS(ANDROID, "accessibilityLiveRegion"));
    }

    @Test
    public void followUpCounterUsesFollowUpCopyInBothLocales() throws Exception {
        String source = read(SHEET_SOURCE);
        assertTrue(source.contains("AskSheetPolicy.counterLabelRes(followUp)"));
        String en = read("src/main/res/values/strings.xml");
        String vi = read("src/main/res/values-vi/strings.xml");
        for (String key : new String[]{
                "ask_follow_up_counter", "ask_new_thread_confirm_title",
                "ask_new_thread_confirm_message"}) {
            assertTrue(key + " missing from values/strings.xml", en.contains("name=\"" + key + "\""));
            assertTrue(key + " missing from values-vi/strings.xml", vi.contains("name=\"" + key + "\""));
        }
        assertTrue(en.contains("name=\"ask_follow_up_counter\">Follow-up: %1$d/500<"));
        assertTrue(vi.contains("name=\"ask_follow_up_counter\">Hỏi thêm: %1$d/500<"));
    }

    @Test
    public void answerActionsWrapIntoTwoRowsInsideTheCard() throws Exception {
        Element actions = turnView("askAnswerActions");
        assertEquals("vertical", actions.getAttributeNS(ANDROID, "orientation"));
        Element primary = turnView("askAnswerPrimaryActions");
        Element feedback = turnView("askAnswerFeedbackActions");
        assertEquals("horizontal", primary.getAttributeNS(ANDROID, "orientation"));
        assertEquals("horizontal", feedback.getAttributeNS(ANDROID, "orientation"));
        for (String id : new String[]{"askCopyButton", "askShareButton", "askRegenerateButton"}) {
            Element button = turnView(id);
            assertEquals(id + " stays 48dp wide", "@dimen/min_touch_target",
                    button.getAttributeNS(ANDROID, "layout_width"));
            assertEquals(id + " stays 48dp tall", "@dimen/min_touch_target",
                    button.getAttributeNS(ANDROID, "layout_height"));
            assertEquals(id + " lives in the primary row", "@+id/askAnswerPrimaryActions",
                    parentId(button));
        }
        for (String id : new String[]{"askFeedbackUp", "askFeedbackDown"}) {
            Element button = turnView(id);
            assertEquals(id + " stays 48dp wide", "@dimen/min_touch_target",
                    button.getAttributeNS(ANDROID, "layout_width"));
            assertEquals(id + " lives in the feedback row", "@+id/askAnswerFeedbackActions",
                    parentId(button));
        }
    }

    @Test
    public void sheetSizingUsesWindowInsetsNotDisplayMetrics() throws Exception {
        String source = read(SHEET_SOURCE);
        assertFalse("sheet height must not be derived from full display metrics",
                source.contains("getDisplayMetrics().heightPixels * 0.9f"));
        assertTrue("sheet frame height comes from the pure viewport rule",
                source.contains("AskSheetViewport.sheetHeight("));
        assertTrue("root bottom padding follows system bars and IME through one helper",
                source.contains("AskSheetViewport.bottomInset("));
        assertFalse("system-bar-only padding ignores the keyboard under edge-to-edge",
                source.contains("applySystemBarBottomPadding"));
        assertTrue("sheet frame is re-attached when the dialog starts",
                source.contains("attachSheetFrame(bottomSheet)"));
        assertTrue("window/dialog height changes re-apply the frame",
                source.contains("sheetParent.addOnLayoutChangeListener(sheetParentLayoutListener)"));
        assertTrue("compact windows collapse the drag handle",
                source.contains("AskSheetViewport.compactChrome("));
        assertTrue("header stays below the cutout and status bar",
                source.contains("WindowInsetsCompat.Type.displayCutout()"));

        Element handle = sheetView("askHandle");
        assertEquals("handle include keeps the shared layout", "include",
                handle.getTagName());
        assertEquals("@layout/include_sheet_handle", handle.getAttribute("layout"));
    }

    @Test
    public void headerShowsChatNameSubtitleAndKeepsRoundActions() throws Exception {
        String source = read(SHEET_SOURCE);
        assertTrue(source.contains("AskSheetPolicy.conversationSubtitle("));
        assertTrue(source.contains("binding.askSubtitle.setVisibility("));
        assertTrue(source.contains("R.string.ask_conversation_fallback"));
        Element subtitle = sheetView("askSubtitle");
        assertEquals("wrap_content", subtitle.getAttributeNS(ANDROID, "layout_height"));
        assertEquals("", subtitle.getAttributeNS(ANDROID, "maxLines"));
        assertEquals("", subtitle.getAttributeNS(ANDROID, "ellipsize"));
        assertEquals("@string/ask_conversation_fallback",
                subtitle.getAttributeNS(ANDROID, "text"));
        Element title = sheetView("askTitle");
        assertEquals("@string/ask_title", title.getAttributeNS(ANDROID, "text"));
        Element icon = sheetView("askHeaderIcon");
        assertEquals("no", icon.getAttributeNS(ANDROID, "importantForAccessibility"));
        Element close = sheetView("askClose");
        assertEquals("@string/ask_close_accessibility",
                close.getAttributeNS(ANDROID, "contentDescription"));
        for (String id : new String[]{"askNewThread", "askClose"}) {
            Element button = sheetView(id);
            assertEquals(id + " stays 48dp wide", "@dimen/min_touch_target",
                    button.getAttributeNS(ANDROID, "layout_width"));
            assertEquals(id + " stays 48dp tall", "@dimen/min_touch_target",
                    button.getAttributeNS(ANDROID, "layout_height"));
            assertEquals(id + " uses the round tonal icon background",
                    "@drawable/bg_ask_icon_button", button.getAttributeNS(ANDROID, "background"));
        }
        for (String locale : new String[]{"src/main/res/values/strings_ask.xml",
                "src/main/res/values-vi/strings_ask.xml"}) {
            assertTrue(locale + " must define the subtitle fallback",
                    read(locale).contains("name=\"ask_conversation_fallback\""));
        }
    }

    @Test
    public void startersAreTwoColumnCardsThatFillTheDraftWithoutTruncation() throws Exception {
        String source = read(SHEET_SOURCE);
        assertTrue(source.contains("AskSuggestions.gridColumns("));
        assertTrue(source.contains("binding.askSuggestions.addOnLayoutChangeListener(suggestionsLayoutListener)"));
        assertTrue("cards keep the full label and example in their content description",
                source.contains("card.getRoot().setContentDescription("));

        Element card = suggestionView("suggestionButton");
        assertEquals("vertical", card.getAttributeNS(ANDROID, "orientation"));
        assertEquals("true", card.getAttributeNS(ANDROID, "clickable"));
        assertEquals("true", card.getAttributeNS(ANDROID, "focusable"));
        assertEquals("@dimen/min_touch_target", card.getAttributeNS(ANDROID, "minHeight"));
        for (String id : new String[]{"suggestionTitle", "suggestionExample"}) {
            Element node = suggestionView(id);
            assertEquals(id + " wraps its height", "wrap_content",
                    node.getAttributeNS(ANDROID, "layout_height"));
            assertEquals(id + " never ellipsizes", "", node.getAttributeNS(ANDROID, "ellipsize"));
            assertEquals(id + " never caps lines", "", node.getAttributeNS(ANDROID, "maxLines"));
        }
        Element suggestionIcon = suggestionView("suggestionIcon");
        assertEquals("24dp", suggestionIcon.getAttributeNS(ANDROID, "layout_width"));
        assertEquals("24dp", suggestionIcon.getAttributeNS(ANDROID, "layout_height"));
        assertEquals("no", suggestionView("suggestionIcon")
                .getAttributeNS(ANDROID, "importantForAccessibility"));
        assertEquals("the card labels itself as one accessible control", "no",
                suggestionView("suggestionExample").getAttributeNS(ANDROID, "importantForAccessibility"));
    }

    @Test
    public void cancelSharesTheSendSlotSoTheComposerNeverJumps() throws Exception {
        Element send = sheetView("askSend");
        Element cancel = sheetView("askCancel");
        Element slot = sheetView("askActionSlot");
        assertEquals("@+id/askActionSlot", parentId(send));
        assertEquals("cancel lives in the same slot as send", "@+id/askActionSlot", parentId(cancel));
        assertEquals("slot measures hidden children so its width never changes",
                "true", slot.getAttributeNS(ANDROID, "measureAllChildren"));
        assertEquals("cancel starts hidden", "gone", cancel.getAttributeNS(ANDROID, "visibility"));
        assertEquals("@string/ask_cancel", cancel.getAttributeNS(ANDROID, "text"));
        assertEquals("@string/ask_send", send.getAttributeNS(ANDROID, "text"));
        assertEquals("send starts visible", "", send.getAttributeNS(ANDROID, "visibility"));
        for (String id : new String[]{"askSend", "askCancel"}) {
            assertEquals(id + " meets the 56dp composer height", "56dp",
                    sheetView(id).getAttributeNS(ANDROID, "minHeight"));
        }
        String source = read(SHEET_SOURCE);
        assertTrue(source.contains("binding.askCancel.setVisibility(loading ? View.VISIBLE : View.GONE)"));
        assertTrue(source.contains("binding.askSend.setVisibility(loading ? View.GONE : View.VISIBLE)"));
        Element root = sheetView("askSheetRoot");
        Element lastChild = null;
        for (int i = root.getChildNodes().getLength() - 1; i >= 0; i--) {
            if (root.getChildNodes().item(i) instanceof Element child) {
                lastChild = child;
                break;
            }
        }
        assertNotNull("sheet root has children", lastChild);
        assertNotNull("the live announcement stays the last, zero-height sheet row",
                findByIdElement(lastChild, "@+id/askLiveAnnouncement"));
    }

    private static Element suggestionView(String id) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        Document document = factory.newDocumentBuilder()
                .parse(Path.of("src/main/res/layout/item_ask_suggestion.xml").toFile());
        NodeList nodes = document.getElementsByTagName("*");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element node = (Element) nodes.item(i);
            if (("@+id/" + id).equals(node.getAttributeNS(ANDROID, "id"))) {
                return node;
            }
        }
        throw new AssertionError("Missing " + id + " in item_ask_suggestion.xml");
    }

    private static Element findByIdElement(Element root, String fullId) {
        if (fullId.equals(root.getAttributeNS(ANDROID, "id"))) {
            return root;
        }
        org.w3c.dom.NodeList children = root.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            if (children.item(i) instanceof Element child) {
                Element found = findByIdElement(child, fullId);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static String parentId(Element element) {
        Element parent = (Element) element.getParentNode();
        return parent.getAttributeNS(ANDROID, "id");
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
