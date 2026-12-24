package com.nexachat.feature.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
/**
 * Contract checks for the Zalo-style emoji shortcut suggestion chip and the
 * ChatComposer wiring that expands shortcuts on delimiter space and send.
 * The app has no Robolectric dependency, so behavior is pinned through the
 * pure expander tests plus layout/source assertions on the composer path.
 */
public final class ChatComposerEmojiShortcutContractTest {

    private static final String ANDROID = "http://schemas.android.com/apk/res/android";

    @Test
    public void suggestionChipLayoutIsHiddenCompactAndTappable() throws Exception {
        Document layout = parse("layout/view_emoji_shortcut_suggestion.xml");
        Element row = element(layout, "emojiShortcutSuggestionRow");
        assertEquals("gone", row.getAttributeNS(ANDROID, "visibility"));
        assertEquals("match_parent", row.getAttributeNS(ANDROID, "layout_width"));
        assertEquals("wrap_content", row.getAttributeNS(ANDROID, "layout_height"));

        Element chip = element(layout, "emojiShortcutSuggestion");
        assertEquals("com.google.android.material.button.MaterialButton", chip.getTagName());
        assertEquals("wrap_content", chip.getAttributeNS(ANDROID, "layout_width"));
        assertEquals("wrap_content", chip.getAttributeNS(ANDROID, "layout_height"));
        assertTrue("minHeight must keep the 48dp touch target",
                dp(chip.getAttributeNS(ANDROID, "minHeight")) >= 48);
        assertTrue("minWidth must keep the 48dp touch target",
                dp(chip.getAttributeNS(ANDROID, "minWidth")) >= 48);
        assertEquals("@style/Widget.NexaChat.Button.Tonal", chip.getAttribute("style"));
        assertFalse("copy is supplied at runtime from the matched shortcut",
                chip.hasAttributeNS(ANDROID, "text"));
        assertFalse("chip copy must wrap at 200% font scale",
                chip.hasAttributeNS(ANDROID, "maxLines"));
    }

    @Test
    public void composerInflatesChipIntoComposerRootAboveTheInputRow() throws Exception {
        String source = readSource("feature/chat/model/ChatComposer.java");
        assertTrue(source.contains("setupEmojiShortcutSuggestion();"));
        String setup = between(source, "private void setupEmojiShortcutSuggestion()",
                "private static boolean isImeComposing");
        assertTrue(setup.contains("ViewEmojiShortcutSuggestionBinding.inflate("));
        assertTrue("chip sits above the input row inside composerRoot",
                setup.contains("composerRoot.addView(chip.getRoot(), 0)"));
        assertTrue(setup.contains("emojiShortcutSuggestionRow = chip.getRoot()"));
        assertTrue(setup.contains("emojiShortcutSuggestion.setOnClickListener(v -> applyEmojiShortcutSuggestion())"));

        String update = between(source, "private void updateEmojiShortcutSuggestion(",
                "private void hideEmojiShortcutSuggestion()");
        assertTrue(update.contains("R.string.emoji_shortcut_suggestion_label"));
        assertTrue(update.contains("R.string.emoji_shortcut_suggestion_cd"));
        assertTrue(update.contains("token.getEmoji()") && update.contains("token.getShortcut()"));
        assertTrue(update.contains("token == null"));
        assertTrue(update.contains("hideEmojiShortcutSuggestion();"));
        assertTrue(update.contains("setVisibility(View.VISIBLE)"));

        String hide = between(source, "private void hideEmojiShortcutSuggestion()",
                "private void applyEmojiShortcutSuggestion()");
        assertTrue(hide.contains("setVisibility(View.GONE)"));
    }

    @Test
    public void watcherGuardsImeCompositionAndAutoExpandsOnTypedSpace() throws Exception {
        String source = readSource("feature/chat/model/ChatComposer.java");
        assertTrue("IME composing spans must be detected via BaseInputConnection",
                source.contains("text instanceof Spannable spannable"));
        assertTrue(source.contains("BaseInputConnection.getComposingSpanStart(spannable) >= 0"));
        assertTrue("both text-change callbacks must skip while composing",
                countOccurrences(source, "if (isImeComposing(s))") >= 2);

        String after = between(source, "@Override public void afterTextChanged(Editable s)",
                "composerMentionDraft = viewModel.getMentionDraft();");
        assertTrue(after.contains("EmojiShortcutExpander.expandAfterSpaceTyped("));
        assertTrue(after.contains("s, start, before, count, composerMaxLength(input)"));
        assertTrue(after.contains("s.replace(edit.getReplacedStart(), edit.getReplacedEnd(), edit.getEmoji())"));
        assertTrue("caret stays after the typed delimiter space",
                after.contains("Selection.setSelection(s, Math.min(edit.getCaret(), s.length()))"));
        assertTrue("replacement must stay guarded against recursive auto-expansion",
                after.contains("if (expandingShortcut) return;"));

        String maxLength = between(source, "private int composerMaxLength(",
                "private boolean canShowEmojiShortcutSuggestion()");
        assertTrue("respects EditText LengthFilter",
                maxLength.contains("filter instanceof InputFilter.LengthFilter lengthFilter"));
        assertTrue(maxLength.contains("lengthFilter.getMax()"));
        assertTrue(maxLength.contains("EmojiShortcutExpander.DEFAULT_MAX_LENGTH"));
    }

    @Test
    public void suggestionHidesOnBlurPanelRecordingAndSend() throws Exception {
        String source = readSource("feature/chat/model/ChatComposer.java");
        String focus = between(source, "binding.composerBar.messageInput.setOnFocusChangeListener",
                "private void toggleStickerPanel()");
        assertTrue("focus and blur both refresh/hide the chip",
                focus.contains("refreshEmojiShortcutSuggestion();"));
        String show = between(source, "private void showStickerPanel()", "private void insertEmoji");
        assertTrue("opening the sticker panel hides the chip",
                show.contains("hideEmojiShortcutSuggestion();"));
        String recording = between(source, "binding.composerBar.recordingOverlay.addOnLayoutChangeListener",
                "stickerBackCallback = new OnBackPressedCallback(false)");
        assertTrue("recording start hides the chip",
                recording.contains("hideEmojiShortcutSuggestion();"));
        String render = between(source, "void render(ChatViewModel.UiState state)",
                "void bind()");
        assertTrue("state re-render (send clear / draft switch) refreshes the chip",
                render.contains("refreshEmojiShortcutSuggestion();"));

        String sendClick = between(source, "binding.composerBar.sendButton.setOnClickListener",
                "// Long-press schedules");
        int expand = sendClick.indexOf("expandRemainingShortcuts();");
        int hide = sendClick.indexOf("hideEmojiShortcutSuggestion();");
        int edit = sendClick.indexOf("viewModel.submitEdit();");
        int send = sendClick.indexOf("viewModel.send();");
        assertTrue("send/submit expands before branching", expand >= 0 && hide > expand);
        assertTrue("edit mode submits expanded draft", edit > hide);
        assertTrue("normal send sends expanded draft", send > hide);
    }

    @Test
    public void sendAppliesAllRemainingShortcutsRightToLeftBeforeViewModelReadsDraft() throws Exception {
        String source = readSource("feature/chat/model/ChatComposer.java");
        String expand = between(source, "private void expandRemainingShortcuts()", "private final");
        assertTrue(expand.contains("EmojiShortcutExpander.findAll(editable)"));
        assertTrue("right-to-left replacement keeps earlier offsets and mention shifts valid",
                expand.contains("for (int i = replacements.size() - 1; i >= 0; i--)"));
        assertTrue(expand.contains(
                "editable.replace(replacement.getStart(), replacement.getEnd(), replacement.getEmoji())"));
        assertTrue(expand.contains("expandingShortcut = true;"));

        String schedule = between(source, "private void openScheduleSend()", "void openScheduledMessages()");
        assertTrue("scheduled sends also expand remaining shortcuts",
                schedule.contains("EmojiShortcutExpander.expandAll("));

        String apply = between(source, "private void applyEmojiShortcutSuggestion()",
                "private void expandRemainingShortcuts()");
        assertTrue(apply.contains("EmojiShortcutExpander.replaceEndingAt("));
        assertTrue(apply.contains("editable.replace(edit.getReplacedStart(), edit.getReplacedEnd(), edit.getEmoji())"));
        assertTrue(apply.contains("Selection.setSelection(editable, Math.min(edit.getCaret(), editable.length()))"));
        assertTrue(apply.contains("hideEmojiShortcutSuggestion();"));
    }

    @Test
    public void existingEmojiPickerStickerMentionsAndPanelGuardsStayIntact() throws Exception {
        String source = readSource("feature/chat/model/ChatComposer.java");
        for (String marker : new String[]{
                "setOnEmojiSelectedListener(emoji ->",
                "insertEmoji(emoji)",
                "EmojiInsertion.insert(",
                "EmojiInsertion.DEFAULT_MAX_LENGTH",
                "editable.replace(result.getReplacedStart(), result.getReplacedEnd(), emoji)",
                "viewModel.sendSharedContent(sticker)",
                "canOpenStickerPanel()",
                "stickerBackCallback",
                "updateMentionPicker(",
                "applyMentionSpans(",
                "excludeAttachFromBackGesture();"}) {
            assertTrue("missing preserved composer feature marker: " + marker,
                    source.contains(marker));
        }
    }

    @Test
    public void shortcutStringsExistInBothLocales() throws Exception {
        String en = read("src/main/res/values/strings_emoji_shortcuts.xml");
        String vi = read("src/main/res/values-vi/strings_emoji_shortcuts.xml");
        assertTrue(en.contains(
                "<string name=\"emoji_shortcut_suggestion_label\" translatable=\"false\">%1$s  %2$s</string>"));
        assertTrue(en.contains(
                "<string name=\"emoji_shortcut_suggestion_cd\">Insert %1$s for %2$s</string>"));
        assertTrue(vi.contains(
                "<string name=\"emoji_shortcut_suggestion_cd\">Chèn %1$s cho %2$s</string>"));
        assertFalse("translatable=false label belongs only in values/",
                vi.contains("emoji_shortcut_suggestion_label"));
    }

    private static int countOccurrences(String source, String needle) {
        int count = 0;
        int index = 0;
        while ((index = source.indexOf(needle, index)) >= 0) {
            count++;
            index += needle.length();
        }
        return count;
    }

    private static double dp(String value) throws Exception {
        assertNotNull(value);
        if (value.startsWith("@dimen/")) {
            String name = value.substring("@dimen/".length());
            Document dimens = parse("values/dimens_nexachat.xml");
            NodeList nodes = dimens.getElementsByTagName("dimen");
            for (int i = 0; i < nodes.getLength(); i++) {
                Element dimen = (Element) nodes.item(i);
                if (name.equals(dimen.getAttribute("name"))) {
                    return dp(dimen.getTextContent().trim());
                }
            }
            throw new AssertionError("Unknown dimen " + value);
        }
        assertTrue("expected dp value, was " + value, value.endsWith("dp"));
        return Double.parseDouble(value.substring(0, value.length() - 2));
    }

    private static String between(String source, String start, String end) {
        int from = source.indexOf(start);
        int to = source.indexOf(end, from + start.length());
        assertTrue("missing marker: " + start, from >= 0);
        if (to < 0) {
            return source.substring(from);
        }
        return source.substring(from, to);
    }

    private static Document parse(String relativeResPath) throws Exception {
        for (String candidate : new String[]{
                "src/main/res/", "app/src/main/res/", "android/app/src/main/res/", "../app/src/main/res/"}) {
            File file = new File(candidate + relativeResPath);
            if (file.isFile()) {
                DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
                factory.setNamespaceAware(true);
                return factory.newDocumentBuilder().parse(file);
            }
        }
        throw new IllegalStateException("Could not locate " + relativeResPath);
    }

    private static Element element(Document document, String id) {
        NodeList nodes = document.getElementsByTagName("*");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element node = (Element) nodes.item(i);
            if (("@+id/" + id).equals(node.getAttributeNS(ANDROID, "id"))) {
                return node;
            }
        }
        throw new AssertionError("Missing view id " + id);
    }

    private static String readSource(String relativePath) throws Exception {
        return read("src/main/java/com/nexachat/" + relativePath);
    }

    private static String read(String relativePath) throws Exception {
        for (String candidate : new String[]{
                "", "app/", "android/app/", "../app/"}) {
            File file = new File(candidate + relativePath);
            if (file.isFile()) {
                return new String(Files.readAllBytes(Path.of(file.getPath())), StandardCharsets.UTF_8);
            }
        }
        throw new IllegalStateException("Could not locate " + relativePath);
    }
}
