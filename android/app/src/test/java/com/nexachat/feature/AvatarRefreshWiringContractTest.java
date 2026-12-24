package com.nexachat.feature;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;
/** Guards the lifecycle triggers that keep peer avatars in sync across screens. */
public final class AvatarRefreshWiringContractTest {

    @Test
    public void inboxRefreshesThrottledOnResumeAndPeriodicallyWhileVisible() throws Exception {
        String fragment = read("com/nexachat/feature/inbox/ui/InboxFragment.java");
        String viewModel = read("com/nexachat/feature/inbox/viewmodel/InboxViewModel.java");
        assertTrue(viewModel.contains("refreshIfStale(long minIntervalMs)"));
        assertTrue(viewModel.contains("refreshThrottle.shouldRefresh(minIntervalMs)"));
        assertTrue(viewModel.contains("refreshThrottle.markRefreshed()"));
        assertTrue(fragment.contains(
                "viewModel.refreshIfStale(InboxViewModel.RESUME_REFRESH_MIN_INTERVAL_MS)"));
        assertTrue(fragment.contains("InboxViewModel.PERIODIC_REFRESH_INTERVAL_MS"));
        assertTrue("periodic inbox refresh must stop on pause",
                fragment.contains("autoRefreshHandler.removeCallbacks(periodicRefresh);"));
    }

    @Test
    public void chatResumeRefreshesInboxSoHeaderAvatarRebindsFromRoom() throws Exception {
        String fragment = read("com/nexachat/feature/chat/ui/ChatFragment.java");
        String chatViewModel = read("com/nexachat/feature/chat/viewmodel/ChatViewModel.java");
        String repository = read("com/nexachat/data/repository/ConversationRepository.java");
        assertTrue(fragment.contains(
                "inboxViewModel.refreshIfStale(InboxViewModel.RESUME_REFRESH_MIN_INTERVAL_MS)"));
        assertTrue(fragment.contains("binding.chatHeaderAvatar.setAvatarUrl(headerAvatarUrl)"));
        assertTrue("conversation flow maps the shared Room row avatar",
                repository.contains("row.getOtherUserAvatar()"));
        assertTrue("chat state maps the conversation display avatar for the header",
                chatViewModel.contains("blankToNull(conversation.getDisplayAvatar())"));
    }

    @Test
    public void contactsRefreshSharedCacheThrottledOnResumeAndPeriodically() throws Exception {
        String fragment = read("com/nexachat/feature/contacts/ui/ContactsFragment.java");
        String viewModel = read("com/nexachat/feature/contacts/viewmodel/ContactsViewModel.java");
        assertTrue(viewModel.contains("refreshIfStale(long minIntervalMs)"));
        assertTrue(viewModel.contains("refreshThrottle.shouldRefresh(minIntervalMs)"));
        assertTrue("refreshIfStale reuses loadContacts so shared cache updates",
                viewModel.contains("loadContacts();"));
        assertTrue(fragment.contains(
                "viewModel.refreshIfStale(ContactsViewModel.RESUME_REFRESH_MIN_INTERVAL_MS)"));
        assertTrue(fragment.contains("ContactsViewModel.PERIODIC_REFRESH_INTERVAL_MS"));
        assertTrue("periodic contact refresh must stop on pause",
                fragment.contains("handler.removeCallbacks(periodicRefresh);"));
    }

    @Test
    public void throttleConstantsMatchDocumentedCadence() {
        assertEquals(15_000L, com.nexachat.feature.inbox.viewmodel.InboxViewModel.RESUME_REFRESH_MIN_INTERVAL_MS);
        assertEquals(30_000L, com.nexachat.feature.inbox.viewmodel.InboxViewModel.PERIODIC_REFRESH_INTERVAL_MS);
        assertEquals(15_000L, com.nexachat.feature.contacts.viewmodel.ContactsViewModel.RESUME_REFRESH_MIN_INTERVAL_MS);
        assertEquals(30_000L, com.nexachat.feature.contacts.viewmodel.ContactsViewModel.PERIODIC_REFRESH_INTERVAL_MS);
    }

    private static String read(String relative) throws Exception {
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
}
