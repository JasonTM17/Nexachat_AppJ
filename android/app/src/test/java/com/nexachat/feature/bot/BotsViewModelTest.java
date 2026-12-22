package com.nexachat.feature.bot;

import static org.junit.Assert.*;

import androidx.arch.core.executor.testing.InstantTaskExecutorRule;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import org.junit.Rule;
import org.junit.Test;

public final class BotsViewModelTest {
    @Rule public final InstantTaskExecutorRule taskExecutor = new InstantTaskExecutorRule();

    @Test public void loadPublishesOnlyConfirmedInstallationAndRefreshRetainsIt() {
        Fixture f = new Fixture(Runnable::run);
        f.vm.initialize("chat-a");
        assertTrue(f.state().isLoading());
        assertNull(f.state().getConfirmed());
        f.repo.requests.get(0).success(data(false, true, true));
        assertFalse(f.state().isLoading());
        assertFalse(f.state().getConfirmed().getBots().get(0).isInstalled());
        f.vm.refresh();
        assertTrue(f.state().isLoading());
        assertNotNull(f.state().getConfirmed());
        f.repo.requests.get(1).fail(BotRepository.Failure.OFFLINE);
        assertEquals(BotRepository.Failure.OFFLINE, f.state().getError());
        assertNotNull(f.state().getConfirmed());
        f.vm.retry();
        f.repo.requests.get(2).success(data(true, true, true));
        assertNull(f.state().getError());
        assertTrue(f.state().getConfirmed().getBots().get(0).isInstalled());
    }

    @Test public void olderGetCannotOverwriteAConfirmedMutation() {
        Fixture f = loaded();
        f.vm.refresh();
        Request oldGet = f.repo.requests.get(1);
        assertTrue(f.vm.setInstalled("helper_bot", true));
        assertEquals("helper_bot", f.state().getPendingUsername());
        assertFalse(f.state().getConfirmed().getBots().get(0).isInstalled());
        f.repo.requests.get(2).success(data(true, true, true));
        oldGet.success(data(false, true, true));
        assertTrue(oldGet.cancelled);
        assertTrue(f.state().getConfirmed().getBots().get(0).isInstalled());
        assertNull(f.state().getPendingUsername());
    }

    @Test public void failedMutationPreservesConfirmedStateAndRetryRepeatsOperation() {
        Fixture f = loaded();
        f.vm.setInstalled("helper_bot", true);
        f.repo.requests.get(1).fail(BotRepository.Failure.OFFLINE);
        assertFalse(f.state().getConfirmed().getBots().get(0).isInstalled());
        f.vm.retry();
        Request retry = f.repo.requests.get(2);
        assertEquals("helper_bot", retry.username);
        assertTrue(retry.installed);
        retry.success(data(true, true, true));
        assertTrue(f.state().getConfirmed().getBots().get(0).isInstalled());
    }

    @Test public void pendingMutationPreventsSecondMutationOrRefresh() {
        Fixture f = loaded();
        assertTrue(f.vm.setInstalled("helper_bot", true));
        assertFalse(f.vm.setInstalled("helper_bot", false));
        f.vm.refresh();
        assertEquals(2, f.repo.requests.size());
        f.repo.requests.get(1).success(data(true, true, true));
        assertTrue(f.state().getConfirmed().getBots().get(0).isInstalled());
    }

    @Test public void readonlyOrUnavailableStateNeverMakesAnInstallationRequest() {
        Fixture f = new Fixture(Runnable::run);
        f.vm.initialize("chat-a");
        f.repo.requests.get(0).success(data(false, false, true));
        assertFalse(f.vm.setInstalled("helper_bot", true));
        f.vm.refresh();
        f.repo.requests.get(1).success(data(false, true, false));
        assertFalse(f.vm.setInstalled("helper_bot", true));
        assertEquals(2, f.repo.requests.size());
    }

    @Test public void oldConversationCallbacksCannotPublishEvenWhenCancellationIgnored() {
        Fixture f = new Fixture(Runnable::run);
        f.vm.initialize("chat-a");
        Request old = f.repo.requests.get(0);
        f.vm.initialize("chat-b");
        old.success(data(true, true, true));
        old.fail(BotRepository.Failure.OFFLINE);
        assertTrue(old.cancelled);
        assertEquals("chat-b", f.state().getConversationId());
        assertNull(f.state().getConfirmed());
        f.repo.requests.get(1).success(data(false, true, true));
        assertFalse(f.state().getConfirmed().getBots().get(0).isInstalled());
    }

    @Test public void newSessionClearsDataAndFencesOldMutationWithSameConversation() {
        Fixture f = loaded();
        f.vm.setInstalled("helper_bot", true);
        Request old = f.repo.requests.get(1);
        f.session.change(2L, true);
        assertNull(f.state().getConfirmed());
        assertEquals(2L, f.state().getSessionEpoch());
        old.success(data(true, true, true));
        assertNull(f.state().getConfirmed());
        assertTrue(old.cancelled);
        f.repo.requests.get(2).success(data(false, true, true));
        assertFalse(f.state().getConfirmed().getBots().get(0).isInstalled());
    }

    @Test public void queuedSuccessCannotPublishIntoAnotherConversation() {
        Queue queue = new Queue();
        Fixture f = new Fixture(queue);
        f.vm.initialize("chat-a");
        queue.drain();
        f.repo.requests.get(0).success(data(true, true, true));
        f.vm.initialize("chat-b");
        queue.drain();
        assertEquals("chat-b", f.state().getConversationId());
        assertNull(f.state().getConfirmed());
    }

    @Test public void queuedSuccessCannotPublishAfterSessionClosingBeforeSignalDelivery() {
        Queue queue = new Queue();
        Fixture f = new Fixture(queue);
        f.vm.initialize("chat-a");
        queue.drain();
        f.repo.requests.get(0).success(data(true, true, true));
        f.session.closeWithoutSignal();
        queue.drain();
        assertNull(f.state().getConfirmed());
        f.session.change(1L, false);
        queue.drain();
        assertFalse(f.state().isAvailable());
        assertFalse(f.state().isLoading());
    }

    @Test public void clearedViewModelDropsQueuedAndLateCallbacks() {
        Queue queue = new Queue();
        Fixture f = new Fixture(queue);
        f.vm.initialize("chat-a");
        queue.drain();
        Request old = f.repo.requests.get(0);
        old.success(data(true, true, true));
        f.vm.onCleared();
        old.fail(BotRepository.Failure.OFFLINE);
        queue.drain();
        assertNull(f.state().getConfirmed());
        assertTrue(old.cancelled);
        assertTrue(f.session.unsubscribed);
    }

    @Test public void permissionFailureRetainsCatalogButClosesSuggestionsAndMutation() {
        Fixture f = loaded();
        f.vm.refresh();
        f.repo.requests.get(1).fail(BotRepository.Failure.NOT_MEMBER);
        assertNotNull(f.state().getConfirmed());
        assertFalse(f.state().isAvailable());
        assertFalse(f.state().canManage());
        assertFalse(f.vm.setInstalled("helper_bot", true));
    }

    @Test public void demotionRejectsFurtherManagementButKeepsInstalledBotUseAvailable() {
        Fixture f = loaded();
        f.vm.setInstalled("helper_bot", true);
        f.repo.requests.get(1).fail(BotRepository.Failure.NOT_ADMIN);
        assertTrue(f.state().isAvailable());
        assertFalse(f.state().canManage());
        assertFalse(f.vm.setInstalled("helper_bot", true));
        assertEquals(2, f.repo.requests.size());
    }

    @Test public void actualBackendEncryptionAndRoleErrorsHaveStableFailureTypes() {
        assertEquals(BotRepository.Failure.E2EE, RetrofitBotRepository.mapFailure(409,
                okhttp3.ResponseBody.create(okhttp3.MediaType.get("application/json"),
                        "{\"error\":{\"code\":\"E2EE_AI_UNAVAILABLE\"}}")));
        assertEquals(BotRepository.Failure.NOT_ADMIN, RetrofitBotRepository.mapFailure(403,
                okhttp3.ResponseBody.create(okhttp3.MediaType.get("application/json"),
                        "{\"error\":{\"code\":\"NOT_ADMIN\"}}")));
        assertEquals(BotRepository.Failure.RATE_LIMITED, RetrofitBotRepository.mapFailure(429, null));
    }

    private static Fixture loaded() {
        Fixture f = new Fixture(Runnable::run);
        f.vm.initialize("chat-a");
        f.repo.requests.get(0).success(data(false, true, true));
        return f;
    }
    static ConversationBotsDto data(boolean installed, boolean manage, boolean available) {
        return new ConversationBotsDto(List.of(new BotDto("bot-id", "helper_bot", "Helper Bot",
                "Helpful", installed, List.of(new BotDto.Command("help", "Help", "/help@helper_bot")))),
                manage, available, available ? null : "E2EE");
    }
    private static final class Fixture {
        final FakeRepository repo = new FakeRepository();
        final FakeSession session = new FakeSession();
        final BotsViewModel vm;
        Fixture(Executor executor) { vm = new BotsViewModel(repo, session, executor); }
        BotsViewModel.State state() { return vm.getUiState().getValue(); }
    }
    private static final class Queue implements Executor {
        final List<Runnable> actions = new ArrayList<>();
        public void execute(Runnable action) { actions.add(action); }
        void drain() { while (!actions.isEmpty()) actions.remove(0).run(); }
    }
    private static final class FakeSession implements BotsViewModel.SessionSource {
        BotsViewModel.SessionStamp stamp = new BotsViewModel.SessionStamp(1L, true);
        BotsViewModel.SessionListener listener;
        boolean unsubscribed;
        public BotRepository.Cancellable subscribe(BotsViewModel.SessionListener listener) {
            this.listener = listener; listener.onSession(stamp);
            return () -> { unsubscribed = true; this.listener = null; };
        }
        public synchronized boolean runIfCurrent(BotsViewModel.SessionStamp expected, Runnable action) {
            if (!stamp.equals(expected)) return false;
            action.run(); return true;
        }
        synchronized void change(long epoch, boolean active) {
            stamp = new BotsViewModel.SessionStamp(epoch, active);
            if (listener != null) listener.onSession(stamp);
        }
        synchronized void closeWithoutSignal() { stamp = new BotsViewModel.SessionStamp(stamp.epoch(), false); }
    }
    private static final class Request implements BotRepository.Cancellable {
        final BotRepository.Callback callback;
        final String username;
        final boolean installed;
        boolean cancelled;
        Request(BotRepository.Callback callback, String username, boolean installed) {
            this.callback = callback; this.username = username; this.installed = installed;
        }
        public void cancel() { cancelled = true; }
        void success(ConversationBotsDto data) { callback.onSuccess(data); }
        void fail(BotRepository.Failure failure) { callback.onFailure(failure); }
    }
    private static final class FakeRepository implements BotRepository {
        final List<Request> requests = new ArrayList<>();
        public Cancellable catalog(CatalogCallback callback) { throw new AssertionError("Conversation state supplies catalog"); }
        public Cancellable load(String conversationId, Callback callback) { return add(callback, null, false); }
        public Cancellable setInstalled(String conversationId, String username, boolean installed, Callback callback) {
            return add(callback, username, installed);
        }
        private Cancellable add(Callback callback, String username, boolean installed) {
            Request request = new Request(callback, username, installed); requests.add(request); return request;
        }
    }
}
