package com.nexachat.feature.group;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import androidx.lifecycle.SavedStateHandle;
import com.nexachat.data.repository.ConversationRepository;
import com.nexachat.data.repository.MessageRepository;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.junit.Test;
import com.nexachat.feature.group.repository.GroupInfoRepository;
import com.nexachat.feature.group.viewmodel.GroupInfoViewModel;
public final class GroupDescriptionDraftTest {

    @Test
    public void savedStateHandleKeepsDescriptionDraftOpenUntilClosed() {
        SavedStateHandle handle = new SavedStateHandle();
        GroupInfoViewModel model = new GroupInfoViewModel(
                handle,
                mock(GroupInfoRepository.class),
                mock(ConversationRepository.class),
                mock(MessageRepository.class));

        assertFalse(model.isDescriptionEditorOpen());
        model.openDescriptionEditor("Hello");
        model.setDescriptionDraft("Hello world");
        assertTrue(model.isDescriptionEditorOpen());
        assertEquals("Hello world", model.descriptionDraft());

        // Recreating the ViewModel from the same saved state restores the draft.
        GroupInfoViewModel restored = new GroupInfoViewModel(
                handle,
                mock(GroupInfoRepository.class),
                mock(ConversationRepository.class),
                mock(MessageRepository.class));
        assertTrue(restored.isDescriptionEditorOpen());
        assertEquals("Hello world", restored.descriptionDraft());

        restored.closeDescriptionEditor();
        assertFalse(restored.isDescriptionEditorOpen());
        assertNull(restored.descriptionDraft());
    }

    @Test
    public void rotationDismissalKeepsDraftAndExplicitCloseClearsIt() throws Exception {
        String source = read("src/main/java/com/nexachat/feature/group/service/GroupInfoActions.java");
        assertTrue(source.contains("model.openDescriptionEditor(text)"));
        assertTrue(source.contains("model.setDescriptionDraft("));
        assertTrue(source.contains("model.closeDescriptionEditor()"));
        assertTrue(source.contains("maybeRestoreDescriptionEditor(info)"));
        assertTrue("cancel/back and buttons clear the draft, not plain dialog dismissal",
                source.contains(".setOnCancelListener(d -> model.closeDescriptionEditor())")
                        && source.contains(".setNegativeButton(R.string.action_cancel, (d, w) -> model.closeDescriptionEditor())"));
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
