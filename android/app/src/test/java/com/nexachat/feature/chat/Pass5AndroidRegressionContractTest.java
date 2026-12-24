package com.nexachat.feature.chat;

import static org.junit.Assert.assertTrue;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.junit.Test;
public final class Pass5AndroidRegressionContractTest {

    private static String readSource(String relative) throws IOException {
        for (String prefix : new String[] {
                "src/main/", "app/src/main/", "android/app/src/main/" }) {
            Path p = Paths.get(prefix + relative);
            if (Files.isRegularFile(p)) {
                return new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
            }
        }
        throw new IllegalStateException("Missing source file: " + relative);
    }

    @Test
    public void outgoingTranslationBlockAppliesOutgoingContrastAndRestoresIncomingColors()
            throws IOException {
        String xml = readSource("res/layout/include_message_translation.xml");
        assertTrue(xml.contains("android:id=\"@+id/translationDivider\""));

        String binder = readSource("java/com/nexachat/feature/chat/adapter/MessageBubbleBinder.java");
        assertTrue(binder.contains("R.color.chat_bubble_outgoing_text"));
        assertTrue(binder.contains("com.google.android.material.R.attr.colorOnSurfaceVariant"));
        assertTrue(binder.contains("isRetryableTranslationError(errorCode)"));
    }

    @Test
    public void glossaryEditorGatesSaveUntilLoadedAndPreservesSearchAndE2eeAttachOpacity()
            throws IOException {
        String chat = readSource("java/com/nexachat/feature/chat/ui/ChatFragment.java");
        assertTrue(chat.contains("binding.composerBar.attachButton.setAlpha(1f)"));
        assertTrue(chat.contains("SAVED_SEARCH_OPEN"));
        assertTrue(chat.contains("SAVED_SEARCH_QUERY"));
        assertTrue(chat.contains("new ChatTranslationDialogs("));
        assertTrue(chat.contains(".bind(content, getViewLifecycleOwner())"));
        String dialogs = readSource("java/com/nexachat/feature/chat/model/ChatTranslationDialogs.java");
        assertTrue(dialogs.contains("positive.setEnabled(glossaryLoaded[0] && !glossarySaving[0])"));
        assertTrue(dialogs.contains("editor.setOnDismissListener(ignored -> glossarySubs.dispose())"));
        assertTrue(chat.contains("dialogTracker.dismissAll()"));
    }

    @Test
    public void remainingFragmentsAndBindersDismissTrackedDialogsInOnDestroyView()
            throws IOException {
        for (String path : new String[] {
                "java/com/nexachat/feature/inbox/ui/InboxFragment.java",
                "java/com/nexachat/feature/group/ui/GroupDetailFragment.java",
                "java/com/nexachat/feature/profile/ui/RecoveryEmailManageFragment.java",
                "java/com/nexachat/feature/profile/ui/ProfileFragment.java" }) {
            String src = readSource(path);
            assertTrue(path + " must call dialogTracker.dismissAll()",
                    src.contains("dialogTracker.dismissAll()"));
        }
        String contactBinder = readSource("java/com/nexachat/feature/contacts/ui/ContactDetailBinder.java");
        assertTrue(contactBinder.contains("dialogTracker.dismissAll()"));
    }
}
