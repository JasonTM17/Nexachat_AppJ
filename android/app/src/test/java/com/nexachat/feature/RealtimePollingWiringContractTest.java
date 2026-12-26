package com.nexachat.feature;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;

/**
 * Guards the STOMP-aware polling gate (A1): Inbox (+ Notes), in-chat inbox refresh and Contacts
 * stop the 30 s REST fallback poll while realtime is connected and keep it when STOMP is
 * closed/reconnecting. Screens read connection state from their ViewModels (UI layering guard).
 */
public final class RealtimePollingWiringContractTest {

    @Test
    public void inboxScreenAndNotesRailUseStompAwareCadenceFromTheViewModel() throws Exception {
        String fragment = read("com/nexachat/feature/inbox/ui/InboxFragment.java");
        assertTrue(fragment.contains("RealtimePollingCadence pollingCadence"));
        assertTrue(fragment.contains("pollingCadence.onTimerTick("));
        assertTrue(fragment.contains("RealtimePollingCadence.RECONCILE_INTERVAL_MS"));
        assertTrue(fragment.contains("viewModel.getRealtimeConnected().observe("));
        assertTrue(fragment.contains("viewModel.isRealtimeOpen()"));
        assertTrue(fragment.contains("pollingCadence.onConnectionState("));
        assertTrue(fragment.contains("step.refreshNow()"));
        assertTrue("resume still refreshes through the documented throttle entry point",
                fragment.contains(
                        "viewModel.refreshIfStale(InboxViewModel.RESUME_REFRESH_MIN_INTERVAL_MS)"));
        assertTrue("notes rail receives the host realtime state",
                fragment.contains("new NotesRail(this, binding.inboxNotes, notesRepository,"));
        assertTrue(fragment.contains("viewModel::isRealtimeOpen"));

        String notes = read("com/nexachat/feature/notes/ui/NotesRail.java");
        assertTrue(notes.contains("RealtimePollingCadence notesCadence"));
        assertTrue(notes.contains("RealtimePollingCadence.NOTES_RECONCILE_INTERVAL_MS"));
        assertTrue(notes.contains("notesCadence.onConnectionState("));
        assertTrue(notes.contains("notesCadence.onTimerTick("));
        assertTrue(notes.contains("realtimeConnected.observe(host.getViewLifecycleOwner()"));
        assertTrue("notes keep polling while connected, just slower",
                notes.contains("handler.postDelayed(periodicRefresh, currentRefreshIntervalMs());"));

        String viewModel = read("com/nexachat/feature/inbox/viewmodel/InboxViewModel.java");
        assertTrue(viewModel.contains("realtimeSession.getIsOpen()"));
        assertTrue(viewModel.contains("public LiveData<Boolean> getRealtimeConnected()"));
        assertTrue(viewModel.contains("public boolean isRealtimeOpen()"));
        assertTrue("STOMP-open startup skips the eager inbox REST refresh",
                viewModel.contains("if (realtimeSession == null || !realtimeSession.isCurrentlyOpen())"));
    }

    @Test
    public void contactsScreenUsesStompAwareCadenceFromTheViewModel() throws Exception {
        String fragment = read("com/nexachat/feature/contacts/ui/ContactsFragment.java");
        assertTrue(fragment.contains("RealtimePollingCadence pollingCadence"));
        assertTrue(fragment.contains("pollingCadence.onTimerTick("));
        assertTrue(fragment.contains("RealtimePollingCadence.RECONCILE_INTERVAL_MS"));
        assertTrue(fragment.contains("viewModel.getRealtimeConnected().observe("));
        assertTrue(fragment.contains("viewModel.isRealtimeOpen()"));
        assertTrue(fragment.contains("pollingCadence.onConnectionState("));
        assertTrue(fragment.contains("step.refreshNow()"));
        assertTrue(fragment.contains(
                "viewModel.refreshIfStale(ContactsViewModel.RESUME_REFRESH_MIN_INTERVAL_MS)"));

        String viewModel = read("com/nexachat/feature/contacts/viewmodel/ContactsViewModel.java");
        assertTrue(viewModel.contains("realtimeSession.getIsOpen()"));
        assertTrue(viewModel.contains("public LiveData<Boolean> getRealtimeConnected()"));
        assertTrue(viewModel.contains("public boolean isRealtimeOpen()"));
    }

    @Test
    public void chatInboxPollingStopsWhileRealtimeIsOpenAndKeepsTheResumeFallback() throws Exception {
        String fragment = read("com/nexachat/feature/chat/ui/ChatFragment.java");
        assertTrue(fragment.contains("RealtimePollingCadence inboxPollingCadence"));
        assertTrue(fragment.contains("inboxPollingCadence.onTimerTick("));
        assertTrue(fragment.contains("inboxPollingCadence.onConnectionState("));
        assertTrue(fragment.contains("RealtimePollingCadence.RECONCILE_INTERVAL_MS"));
        assertTrue(fragment.contains("onInboxRealtimeChanged(realtimeConnected);"));
        assertTrue(fragment.contains("step.refreshNow()"));
        assertTrue("resume refresh stays gated on STOMP being closed/reconnecting",
                fragment.contains("if (!viewModel.isRealtimeOpen()) {\n"
                        + "                inboxViewModel.refreshIfStale("
                        + "InboxViewModel.RESUME_REFRESH_MIN_INTERVAL_MS);"));
        assertTrue("view-attachment refresh is gated on STOMP being closed/reconnecting",
                fragment.contains("if (!viewModel.isRealtimeOpen()) {\n"
                        + "            inboxViewModel.refreshOnViewAttachment();"));
        assertFalse("UI layering guard forbids injecting RealtimeSession into ChatFragment",
                fragment.contains("@Inject com.nexachat.core.network.stomp.RealtimeSession"));

        String viewModel = read("com/nexachat/feature/chat/viewmodel/ChatViewModel.java");
        assertTrue(viewModel.contains("public boolean isRealtimeOpen()"));
        assertTrue(viewModel.contains("session.isCurrentlyOpen()"));
    }

    private static String read(String relative) throws Exception {
        for (Path candidate : new Path[]{
                Path.of("src/main/java", relative),
                Path.of("app/src/main/java", relative),
                Path.of("android/app/src/main/java", relative)
        }) {
            if (Files.isRegularFile(candidate)) {
                return new String(Files.readAllBytes(candidate), StandardCharsets.UTF_8)
                        .replace("\r\n", "\n");
            }
        }
        throw new AssertionError("Missing " + relative);
    }
}
