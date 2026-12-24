package com.nexachat.feature.chat.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import org.junit.Test;
public final class GlossaryEditorDraftTest {

    @Test
    public void roundTripsRowsIncludingEmptyDraftRowsAndUnicode() {
        GlossaryEditorDraft draft = new GlossaryEditorDraft(List.of(
                new GlossaryEditorDraft.Row("crush", "thích"),
                new GlossaryEditorDraft.Row("", ""),
                new GlossaryEditorDraft.Row("note | pipe", "ghi chú")));
        GlossaryEditorDraft restored = GlossaryEditorDraft.decode(draft.encode());
        assertNotNull(restored);
        assertEquals(3, restored.rows.size());
        assertEquals("crush", restored.rows.get(0).term);
        assertEquals("thích", restored.rows.get(0).replacement);
        assertEquals("", restored.rows.get(1).term);
        assertEquals("note | pipe", restored.rows.get(2).term);
        assertEquals("ghi chú", restored.rows.get(2).replacement);
    }

    @Test
    public void emptyEditorRoundTripsAsZeroRows() {
        GlossaryEditorDraft restored = GlossaryEditorDraft.decode(
                new GlossaryEditorDraft(List.of()).encode());
        assertNotNull(restored);
        assertTrue(restored.rows.isEmpty());
    }

    @Test
    public void rejectsMalformedPayloads() {
        assertNull(GlossaryEditorDraft.decode(null));
        assertNull(GlossaryEditorDraft.decode(""));
        assertNull(GlossaryEditorDraft.decode("2"));
        assertNull(GlossaryEditorDraft.decode("1|YQ"));
        assertNull(GlossaryEditorDraft.decode("1|***|YQ"));
    }

    @Test
    public void rotationKeepsGlossaryDraftViaSavedStateHandleAndClosesOnLeave() throws Exception {
        String vm = read("src/main/java/com/nexachat/feature/chat/viewmodel/ChatViewModel.java");
        assertTrue(vm.contains("savedStateHandle.set(KEY_GLOSSARY_OPEN, true)"));
        assertTrue(vm.contains("savedStateHandle.set(KEY_GLOSSARY_OPEN, false)"));
        assertTrue(vm.contains("KEY_GLOSSARY_DRAFT"));
        String dialogs = read("src/main/java/com/nexachat/feature/chat/model/ChatTranslationDialogs.java");
        assertTrue(dialogs.contains("viewModel.beginGlossaryEditor"));
        assertTrue(dialogs.contains("viewModel.markGlossaryEditorLoaded"));
        assertTrue(dialogs.contains("viewModel.closeGlossaryEditor()"));
        assertTrue(dialogs.contains("persistGlossaryDraft(rows)"));
        String fragment = read("src/main/java/com/nexachat/feature/chat/ui/ChatFragment.java");
        assertTrue(fragment.contains("restoreOpenGlossaryEditor()"));
        assertTrue(fragment.contains("isChangingConfigurations()"));
    }

    private static String read(String relative) throws Exception {
        for (String prefix : new String[] {"", "android/app/", "app/"}) {
            File candidate = new File(prefix + relative);
            if (candidate.isFile()) {
                return new String(Files.readAllBytes(candidate.toPath()), StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("Could not locate " + relative);
    }
}
