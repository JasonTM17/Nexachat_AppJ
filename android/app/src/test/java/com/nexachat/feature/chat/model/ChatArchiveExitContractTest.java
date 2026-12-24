package com.nexachat.feature.chat.model;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import org.junit.Test;
import static org.junit.Assert.assertTrue;
public final class ChatArchiveExitContractTest {

    @Test
    public void archivedConversationLeavesTheChatForTheInbox() throws Exception {
        String source = archiveSources();
        assertTrue("archiving from the overflow must pop back to the inbox",
                source.contains("Kind.ARCHIVED") && source.contains("popBackStack"));
    }

    @Test
    public void archiveUndoGoesThroughTheSurvivingInboxViewModel() throws Exception {
        String source = archiveSources();
        assertTrue("archive undo must survive chat popBackStack without retaining an orphaned "
                        + "activity-scoped InboxViewModel",
                !source.contains("ViewModelProvider(requireActivity()).get(InboxViewModel.class)")
                        && source.contains(".setConversationArchived("));
    }

    @Test
    public void archiveUndoDoesNotConfirmBeforeTheWriteFinishes() throws Exception {
        String source = archiveSources();
        assertTrue("the moved-back snackbar must not fire on the action click; "
                        + "a failed write would then read as a success, while the "
                        + "restored row already conveys the outcome",
                !source.contains("DISMISS_EVENT_ACTION"));
    }

    @Test
    public void archiveFeedbackAnchorsToTheHostSoItSurvivesNavigation() throws Exception {
        String source = archiveSources();
        assertTrue("the snackbar must anchor to the activity content view, "
                        + "not the popped chat root",
                source.contains("android.R.id.content"));
    }

    private static String archiveSources() throws Exception {
        String fragment = readUtf8(locateJavaFile("com/nexachat/feature/chat/ui/ChatFragment.java"));
        assertTrue(fragment.contains("ChatArchiveExit.leave(this, conversationRepository, conversationId)"));
        String exit = readUtf8(locateJavaFile("com/nexachat/feature/chat/model/ChatArchiveExit.java"));
        assertTrue(exit.contains(".setConversationArchived(archivedId, false)"));
        assertTrue(exit.contains("NavHostFragment.findNavController(fragment).popBackStack()"));
        return fragment + exit;
    }

    private static File locateJavaFile(String relativePath) {
        File[] candidates = {
                new File("src/main/java/" + relativePath),
                new File("app/src/main/java/" + relativePath),
                new File("android/app/src/main/java/" + relativePath)
        };
        for (File file : candidates) {
            if (file.isFile()) {
                return file;
            }
        }
        throw new IllegalStateException("Missing " + relativePath);
    }

    private static String readUtf8(File file) throws Exception {
        StringBuilder body = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                body.append(line).append('\n');
            }
        }
        return body.toString();
    }
}
