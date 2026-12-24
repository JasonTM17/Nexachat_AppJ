package com.nexachat.feature.bot.viewmodel;


import com.nexachat.feature.bot.api.BotApi;
import com.nexachat.feature.bot.dto.BotDto;
import com.nexachat.feature.bot.dto.BotPageDto;
import com.nexachat.feature.bot.repository.BotRepository;
import com.nexachat.feature.bot.viewmodel.BotsViewModel;
import com.nexachat.feature.bot.dto.ConversationBotsDto;
import com.nexachat.feature.bot.repository.RetrofitBotRepository;
import com.nexachat.feature.bot.model.SlashCommandRules;
import static org.junit.Assert.*;

import androidx.arch.core.executor.testing.InstantTaskExecutorRule;
import com.nexachat.feature.chat.model.MentionDraft;
import com.squareup.moshi.Moshi;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import okhttp3.OkHttpClient;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.Rule;
import org.junit.Test;
import retrofit2.Call;
import retrofit2.Response;
import retrofit2.Retrofit;
import retrofit2.converter.moshi.MoshiConverterFactory;

public final class BotsViewModelTest {
    @Rule public final InstantTaskExecutorRule taskExecutor = new InstantTaskExecutorRule();
    private static final SlashCommandRules.Eligibility ELIGIBLE =
            new SlashCommandRules.Eligibility(false, false, false, false, false);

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

    @Test public void discoveredBotInstallAndRetryUseTheViewModelFence() {
        Fixture f = loaded();
        f.vm.searchDiscovery("ext");
        f.repo.discoveries.get(0).success(new BotPageDto(List.of(
                metadataBot("ext-id", "ext_bot", false, 1L, true)), null));
        assertFalse(f.vm.setInstalled("unknown_bot", true));
        assertTrue(f.vm.setInstalled("ext_bot", true));
        Request install = f.repo.requests.get(1);
        assertEquals("ext_bot", install.username);
        assertTrue(install.installed);
        assertEquals("ext_bot", f.state().getPendingUsername());
        install.fail(BotRepository.Failure.OFFLINE);
        assertEquals(BotRepository.Failure.OFFLINE, f.state().getError());
        assertFalse(f.state().isMutating());
        f.vm.retry();
        Request retry = f.repo.requests.get(2);
        assertEquals("ext_bot", retry.username);
        assertTrue(retry.installed);
        retry.success(new ConversationBotsDto(List.of(
                metadataBot("bot-id", "helper_bot", false, 1L, true),
                metadataBot("ext-id", "ext_bot", true, 1L, true)), true, true, null));
        assertTrue(f.state().getConfirmed().findBot("ext_bot").isInstalled());
        assertTrue(f.state().getDiscoveryItems().get(0).isInstalled());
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
        assertNull(f.vm.selectCommand("chat-a", 1L, "bot-id", "helper_bot", "help"));
        assertTrue(SlashCommandRules.suggestions("/", 1, f.state().getConfirmed(), ELIGIBLE).isEmpty());
        f.vm.refresh();
        f.repo.requests.get(2).success(data(true, true, true));
        assertTrue(f.state().isAvailable());
        assertNotNull(f.vm.selectCommand("chat-a", 1L, "bot-id", "helper_bot", "help"));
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

    @Test public void discoveryPageIsSeparateFromCompleteInstalledSuggestionsBeyondFirstPage() {
        Fixture f = new Fixture(Runnable::run);
        f.vm.initialize("chat-a");
        List<BotDto> installed = new ArrayList<>();
        for (int i = 0; i < ConversationBotsDto.MAX_INSTALLED; i++) {
            installed.add(metadataBot("inst-" + i, "inst_bot" + i, true, 1L, true));
        }
        installed.add(metadataBot("builtin-id", "helper_bot", false, 1L, true));
        ConversationBotsDto complete = new ConversationBotsDto(installed, true, true, null);
        f.repo.requests.get(0).success(complete);
        assertEquals(ConversationBotsDto.MAX_INSTALLED,
                f.state().getConfirmed().installedCount());

        f.vm.searchDiscovery("he");
        assertEquals(1, f.repo.discoveries.size());
        DiscoveryRequest request = f.repo.discoveries.get(0);
        assertEquals("he", request.query);
        assertEquals(BotsViewModel.DISCOVERY_PAGE_SIZE, request.limit);
        assertNull(request.cursor);

        List<BotDto> pageItems = new ArrayList<>();
        for (int i = 0; i < BotPageDto.MAX_ITEMS; i++) {
            pageItems.add(metadataBot("disc-" + i, "disc_bot" + i, false, 1L, true));
        }
        request.success(new BotPageDto(pageItems, null));
        assertEquals(BotPageDto.MAX_ITEMS, f.state().getDiscoveryItems().size());
        assertEquals(complete.getBots().size(), f.state().getConfirmed().getBots().size());
        assertEquals(ConversationBotsDto.MAX_INSTALLED, f.state().getConfirmed().installedCount());
        List<SlashCommandRules.Candidate> suggestions =
                SlashCommandRules.suggestions("/", 1, f.state().getConfirmed(), ELIGIBLE);
        assertFalse(suggestions.isEmpty());
        assertEquals("inst_bot0", suggestions.get(0).getUsername());
        // Slash keystrokes stay local: no discovery or conversation traffic per letter.
        int conversationRequests = f.repo.requests.size();
        for (String draft : List.of("/", "/e", "/ec", "/echo")) {
            SlashCommandRules.suggestions(draft, draft.length(), f.state().getConfirmed(), ELIGIBLE);
        }
        assertEquals(1, f.repo.discoveries.size());
        assertEquals(conversationRequests, f.repo.requests.size());
    }

    @Test public void discoveryQueryResetCursorAndStaleQueryOrPageCallbacksIgnored() {
        Fixture f = loaded();
        f.vm.setDiscoveryQueryDraft("a");
        assertTrue(f.repo.discoveries.isEmpty());
        assertTrue(f.vm.submitDiscoveryQuery());
        DiscoveryRequest first = f.repo.discoveries.get(0);
        assertEquals("a", first.query);

        f.vm.setDiscoveryQueryDraft("b");
        assertTrue(first.cancelled);
        assertTrue(f.vm.submitDiscoveryQuery());
        DiscoveryRequest second = f.repo.discoveries.get(1);
        assertEquals("b", second.query);
        assertNull(second.cursor);
        second.success(new BotPageDto(List.of(metadataBot("b1", "b_bot", false, 1L, true)), "c1"));
        assertEquals("c1", f.state().getDiscoveryNextCursor());
        assertEquals(1, f.state().getDiscoveryItems().size());

        assertTrue(f.vm.loadMoreDiscovery());
        DiscoveryRequest page = f.repo.discoveries.get(2);
        assertEquals("c1", page.cursor);
        assertTrue(page.append);
        assertTrue(f.state().isDiscoveryLoadingMore());
        assertFalse(f.vm.loadMoreDiscovery());

        f.vm.setDiscoveryQueryDraft("c");
        assertTrue(page.cancelled);
        assertTrue(f.state().getDiscoveryItems().isEmpty());
        assertNull(f.state().getDiscoveryNextCursor());
        page.success(new BotPageDto(List.of(metadataBot("old", "old_bot", false, 1L, true)), "c2"));
        first.success(new BotPageDto(List.of(metadataBot("old2", "old2_bot", false, 1L, true)), null));
        assertTrue(f.state().getDiscoveryItems().isEmpty());
        assertNull(f.state().getDiscoveryNextCursor());
        assertTrue(f.vm.submitDiscoveryQuery());
        DiscoveryRequest third = f.repo.discoveries.get(3);
        assertEquals("c", third.query);
        assertNull(third.cursor);

        f.vm.setDiscoveryQueryDraft("x".repeat(33));
        assertEquals(BotRepository.Failure.VALIDATION, f.state().getDiscoveryError());
        int before = f.repo.discoveries.size();
        assertFalse(f.vm.submitDiscoveryQuery());
        assertEquals(before, f.repo.discoveries.size());
    }

    @Test public void loadMoreMergesByUuidAndRetriesExactCursorKeepingItems() {
        Fixture f = loaded();
        f.vm.searchDiscovery("ex");
        f.repo.discoveries.get(0).success(new BotPageDto(Arrays.asList(
                metadataBot("id-1", "one_bot", false, 1L, true),
                metadataBot("id-2", "two_bot", false, 1L, true)), "c1"));

        assertTrue(f.vm.loadMoreDiscovery());
        DiscoveryRequest firstAppend = f.repo.discoveries.get(1);
        firstAppend.success(new BotPageDto(Arrays.asList(
                metadataBot("id-2", "two_bot", false, 2L, true),
                metadataBot("id-3", "three_bot", false, 1L, true)), "c2"));
        assertEquals(List.of("id-1", "id-2", "id-3"),
                f.state().getDiscoveryItems().stream().map(BotDto::getId).toList());
        assertEquals(Long.valueOf(2L), f.state().getDiscoveryItems().get(1).getMetadataVersion());
        assertEquals("c2", f.state().getDiscoveryNextCursor());

        assertTrue(f.vm.loadMoreDiscovery());
        DiscoveryRequest failed = f.repo.discoveries.get(2);
        assertEquals("c2", failed.cursor);
        failed.fail(BotRepository.Failure.OFFLINE);
        assertEquals(3, f.state().getDiscoveryItems().size());
        assertEquals("c2", f.state().getDiscoveryNextCursor());
        assertEquals(BotRepository.Failure.OFFLINE, f.state().getDiscoveryLoadMoreError());
        assertFalse(f.state().isDiscoveryLoadingMore());

        assertTrue(f.vm.retryDiscoveryLoadMore());
        DiscoveryRequest retried = f.repo.discoveries.get(3);
        assertEquals("c2", retried.cursor);
        assertTrue(retried.append);
        retried.success(new BotPageDto(List.of(
                metadataBot("id-3", "three_bot", false, 1L, true)), null));
        assertEquals(List.of("id-1", "id-2", "id-3"),
                f.state().getDiscoveryItems().stream().map(BotDto::getId).toList());
        assertNull(f.state().getDiscoveryNextCursor());
        assertNull(f.state().getDiscoveryLoadMoreError());
        assertFalse(f.vm.loadMoreDiscovery());
        assertEquals(4, f.repo.discoveries.size());
    }

    @Test public void repeatedCursorPageIsRejectedWithoutLooping() {
        Fixture f = loaded();
        f.vm.searchDiscovery("loop");
        f.repo.discoveries.get(0).success(new BotPageDto(List.of(
                metadataBot("id-1", "loop_bot", false, 1L, true)), "same"));
        assertTrue(f.vm.loadMoreDiscovery());
        f.repo.discoveries.get(1).success(new BotPageDto(List.of(
                metadataBot("id-2", "loop_two_bot", false, 1L, true)), "same"));
        assertEquals(1, f.state().getDiscoveryItems().size());
        assertEquals("same", f.state().getDiscoveryNextCursor());
        assertEquals(BotRepository.Failure.UNKNOWN, f.state().getDiscoveryLoadMoreError());
    }

    @Test public void discoverySessionChangeAndClearCancelAndFenceCallbacks() {
        Fixture f = loaded();
        f.vm.searchDiscovery("ab");
        DiscoveryRequest old = f.repo.discoveries.get(0);
        f.vm.scheduleDiscoveryQuery("zz");
        assertFalse(f.scheduler.tasks.isEmpty());
        f.vm.onCleared();
        assertTrue(old.cancelled);
        assertTrue(f.scheduler.tasks.get(f.scheduler.tasks.size() - 1).cancelled);
        old.success(new BotPageDto(List.of(
                metadataBot("id-1", "late_bot", false, 1L, true)), null));
        assertTrue(f.state().getDiscoveryItems().isEmpty());

        Fixture session = loaded();
        session.vm.searchDiscovery("ab");
        DiscoveryRequest stale = session.repo.discoveries.get(0);
        session.session.change(2L, true);
        assertTrue(stale.cancelled);
        assertEquals("", session.state().getDiscoveryQuery());
        assertTrue(session.state().getDiscoveryItems().isEmpty());
        stale.success(new BotPageDto(List.of(
                metadataBot("id-1", "late_bot", false, 1L, true)), null));
        assertTrue(session.state().getDiscoveryItems().isEmpty());
        assertEquals(2, session.repo.requests.size());
        session.repo.requests.get(1).success(data(true, true, true));
        assertTrue(session.state().getConfirmed().getBots().get(0).isInstalled());
    }

    @Test public void discoveryDebounceCoalescesAndExplicitSubmitFetchesOnce() {
        Fixture f = loaded();
        assertTrue(f.repo.discoveries.isEmpty());
        f.vm.scheduleDiscoveryQuery("he");
        assertTrue(f.repo.discoveries.isEmpty());
        assertEquals(1, f.scheduler.tasks.size());
        assertEquals(BotsViewModel.DISCOVERY_DEBOUNCE_MS, f.scheduler.lastDelay);
        FakeScheduler.Task firstTask = f.scheduler.tasks.get(0);

        f.vm.scheduleDiscoveryQuery("hel");
        assertTrue(firstTask.cancelled);
        assertTrue(f.repo.discoveries.isEmpty());
        assertEquals(2, f.scheduler.tasks.size());
        f.scheduler.runReady();
        assertEquals(1, f.repo.discoveries.size());
        assertEquals("hel", f.repo.discoveries.get(0).query);
        assertEquals(BotsViewModel.DISCOVERY_PAGE_SIZE, f.repo.discoveries.get(0).limit);

        f.vm.scheduleDiscoveryQuery("help");
        f.scheduler.runReady();
        assertTrue(f.repo.discoveries.get(0).cancelled);
        assertEquals(2, f.repo.discoveries.size());
        assertEquals("help", f.repo.discoveries.get(1).query);

        int tasksBeforeInvalid = f.scheduler.tasks.size();
        f.vm.scheduleDiscoveryQuery("x".repeat(33));
        assertEquals(tasksBeforeInvalid, f.scheduler.tasks.size());
        int before = f.repo.discoveries.size();
        f.scheduler.runReady();
        assertEquals(before, f.repo.discoveries.size());
        assertEquals(BotRepository.Failure.VALIDATION, f.state().getDiscoveryError());

        f.vm.setDiscoveryQueryDraft("ok");
        assertTrue(f.vm.searchDiscovery("@OK"));
        assertEquals("ok", f.repo.discoveries.get(f.repo.discoveries.size() - 1).query);
    }

    @Test public void discoveryFailureRetryAndPermissionTypedErrors() {
        Fixture f = loaded();
        f.vm.searchDiscovery("ab");
        f.repo.discoveries.get(0).fail(BotRepository.Failure.RATE_LIMITED);
        assertEquals(BotRepository.Failure.RATE_LIMITED, f.state().getDiscoveryError());
        assertFalse(f.state().isDiscoveryLoading());
        assertTrue(f.state().getDiscoveryItems().isEmpty());
        assertTrue(f.vm.retryDiscovery());
        DiscoveryRequest retry = f.repo.discoveries.get(1);
        assertEquals("ab", retry.query);
        assertNull(retry.cursor);
        retry.success(new BotPageDto(List.of(
                metadataBot("id-1", "ab_bot", false, 1L, true)), "c1"));
        assertNull(f.state().getDiscoveryError());
        assertEquals(1, f.state().getDiscoveryItems().size());

        // Invalid limit/cursor/query are typed without touching the network.
        FakeBotApi api = new FakeBotApi();
        RetrofitBotRepository repository = new RetrofitBotRepository(api);
        CapturedDiscovery invalidQuery = new CapturedDiscovery();
        repository.discover("a".repeat(33), 20, null, invalidQuery);
        assertEquals(BotRepository.Failure.VALIDATION, invalidQuery.failure);
        assertEquals(0, api.discoverCalls);
        CapturedDiscovery invalidLimit = new CapturedDiscovery();
        repository.discover("ok", 51, null, invalidLimit);
        assertEquals(BotRepository.Failure.VALIDATION, invalidLimit.failure);
        CapturedDiscovery invalidCursor = new CapturedDiscovery();
        repository.discover("ok", 20, "c".repeat(513), invalidCursor);
        assertEquals(BotRepository.Failure.VALIDATION, invalidCursor.failure);
        assertEquals(0, api.discoverCalls);
    }

    @Test public void ownerMetadataChangeAndResumeRefetchOnceAndLowerVersionCannotUndo() {
        Fixture f = new Fixture(Runnable::run);
        f.vm.initialize("chat-a");
        f.repo.requests.get(0).success(new ConversationBotsDto(List.of(
                metadataBot("bot-id", "helper_bot", false, 1L, true)), true, true, null));
        assertEquals(1, f.repo.requests.size());

        f.vm.notifyOwnerMetadataChanged("bot-id");
        assertEquals(2, f.repo.requests.size());
        Request firstRefresh = f.repo.requests.get(1);
        assertNull(firstRefresh.username);
        f.vm.notifyOwnerMetadataChanged("bot-id");
        assertEquals(2, f.repo.requests.size());
        firstRefresh.success(new ConversationBotsDto(List.of(
                metadataBot("bot-id", "helper_bot", false, 2L, true)), true, true, null));
        assertEquals(3, f.repo.requests.size());
        Request secondRefresh = f.repo.requests.get(2);
        secondRefresh.success(new ConversationBotsDto(List.of(
                metadataBot("bot-id", "helper_bot", false, 3L, true)), true, true, null));
        assertEquals(3, f.repo.requests.size());
        assertEquals(Long.valueOf(3L),
                f.state().getConfirmed().getBots().get(0).getMetadataVersion());

        f.vm.refresh();
        Request staleVersion = f.repo.requests.get(3);
        staleVersion.success(new ConversationBotsDto(List.of(
                metadataBot("bot-id", "helper_bot", true, 2L, true)), true, true, null));
        assertEquals(Long.valueOf(3L),
                f.state().getConfirmed().getBots().get(0).getMetadataVersion());
        assertFalse(f.state().getConfirmed().getBots().get(0).isInstalled());
        assertEquals(BotRepository.Failure.UNKNOWN, f.state().getError());

        f.vm.refresh();
        f.repo.requests.get(4).success(new ConversationBotsDto(List.of(
                metadataBot("bot-id", "helper_bot", false, 3L, true)), true, true, null));
        int beforeResume = f.repo.requests.size();
        f.vm.onHostResume();
        assertEquals(beforeResume + 1, f.repo.requests.size());
        f.vm.onHostResume();
        assertEquals(beforeResume + 1, f.repo.requests.size());
        f.repo.requests.get(beforeResume).success(new ConversationBotsDto(List.of(
                metadataBot("bot-id", "helper_bot", false, 3L, true)), true, true, null));
        f.vm.onHostPause();
        f.vm.onHostResume();
        assertEquals(beforeResume + 2, f.repo.requests.size());
    }

    @Test public void installResponseIsCompleteAndMergesDiscoveryRowsByUuid() {
        Fixture f = loaded();
        f.vm.searchDiscovery("");
        f.repo.discoveries.get(0).success(new BotPageDto(Arrays.asList(
                metadataBot("bot-id", "helper_bot", false, 1L, true),
                metadataBot("ext-id", "ext_bot", false, 1L, true)), null));
        assertEquals(2, f.state().getDiscoveryItems().size());

        assertTrue(f.vm.setInstalled("helper_bot", true));
        f.repo.requests.get(1).success(new ConversationBotsDto(List.of(
                metadataBot("bot-id", "helper_bot", true, 1L, true),
                metadataBot("dice-id", "dice_bot", true, 1L, true),
                metadataBot("dice-uninstalled", "dice_bot_uninstalled", false, 1L, true)),
                true, true, null));
        assertEquals(3, f.state().getConfirmed().getBots().size());
        List<BotDto> items = f.state().getDiscoveryItems();
        assertEquals(List.of("bot-id", "ext-id"), items.stream().map(BotDto::getId).toList());
        assertTrue(items.get(0).isInstalled());
        assertFalse(items.get(1).isInstalled());
        assertEquals(2, f.state().getConfirmed().installedCount());
    }

    @Test public void staleSelectionCannotInsertAndMetadataChangePreservesDraft()
            throws Exception {
        Fixture f = new Fixture(Runnable::run);
        f.vm.initialize("chat-a");
        f.repo.requests.get(0).success(new ConversationBotsDto(List.of(
                metadataBot("bot-id", "helper_bot", true, 1L, true, "Echo v1")),
                true, true, null));
        SlashCommandRules.Candidate selected = SlashCommandRules.suggestions(
                "/ec", 3, f.state().getConfirmed(), ELIGIBLE).get(0);
        BotsViewModel.CommandSelection selection = f.vm.selectCommand("chat-a", 1L, selected);
        assertNotNull(selection);
        String before = "/ec đây @Bob";
        MentionDraft draft = MentionDraft.empty(before)
                .withMention(before, "bob", before.indexOf("@Bob"), 4);
        SlashCommandRules.Insertion insertion =
                f.vm.insertSelected(before, selection, ELIGIBLE);
        assertNotNull(insertion);
        assertEquals("/echo@helper_bot đây @Bob", insertion.getText());
        MentionDraft next = draft.afterEdit(insertion.getReplacementStart(),
                insertion.getReplacementEnd() - insertion.getReplacementStart(),
                insertion.getReplacementLength(), insertion.getText());
        assertEquals(1, next.getMentions().size());
        assertEquals("@Bob", insertion.getText().substring(next.getMentions().get(0).getOffset(),
                next.getMentions().get(0).getOffset() + next.getMentions().get(0).getLength()));
        assertEquals(1, f.repo.requests.size());
        assertTrue(f.repo.discoveries.isEmpty());
        assertTrue(f.state().isAvailable());
        assertFalse(f.state().isMutating());

        f.vm.refresh();
        assertNull(f.vm.insertSelected(before, selection, ELIGIBLE));
        f.repo.requests.get(1).success(new ConversationBotsDto(List.of(
                metadataBot("bot-id", "helper_bot", true, 2L, true, "Echo v2")),
                true, true, null));
        assertNull(f.vm.insertSelected(before, selection, ELIGIBLE));
        SlashCommandRules.Candidate fresh = SlashCommandRules.suggestions(
                "/ec", 3, f.state().getConfirmed(), ELIGIBLE).get(0);
        assertEquals("Echo v2", fresh.getDescription());
        BotsViewModel.CommandSelection newSelection = f.vm.selectCommand("chat-a", 1L, fresh);
        assertNotNull(newSelection);
        assertNotNull(f.vm.insertSelected(before, newSelection, ELIGIBLE));

        f.vm.refresh();
        f.repo.requests.get(2).success(new ConversationBotsDto(List.of(
                metadataBot("bot-id", "helper_bot", true, 3L, false, "Echo v3")),
                true, true, null));
        assertNull(f.vm.selectCommand("chat-a", 1L, fresh));
        assertNull(f.vm.insertSelected(before, newSelection, ELIGIBLE));
        assertTrue(SlashCommandRules.suggestions(
                "/ec", 3, f.state().getConfirmed(), ELIGIBLE).isEmpty());
    }

    @Test public void staleSelectionRejectedAfterUnavailableOrCommandRemoval() {
        Fixture f = new Fixture(Runnable::run);
        f.vm.initialize("chat-a");
        f.repo.requests.get(0).success(new ConversationBotsDto(List.of(
                new BotDto("bot-id", "helper_bot", "Helper Bot", "Helpful", true,
                        List.of(new BotDto.Command("help", "Help", "/help@helper_bot")),
                        BotDto.KIND_BUILTIN, Boolean.TRUE, 1L)), true, true, null));
        SlashCommandRules.Candidate selected = SlashCommandRules.suggestions(
                "/he", 3, f.state().getConfirmed(), ELIGIBLE).get(0);
        BotsViewModel.CommandSelection selection = f.vm.selectCommand("chat-a", 1L, selected);
        assertNotNull(selection);
        assertNotNull(f.vm.insertSelected("draft @Bob", selection, ELIGIBLE));

        f.vm.refresh();
        f.repo.requests.get(1).success(new ConversationBotsDto(List.of(
                metadataBot("bot-id", "helper_bot", true, 2L, true)),
                true, false, "E2EE"));
        assertNull(f.vm.selectCommand("chat-a", 1L, "bot-id", "helper_bot", "help"));
        assertNull(f.vm.insertSelected("draft @Bob", selection, ELIGIBLE));
        assertNull(f.vm.currentCommandCandidate("bot-id", "helper_bot", "help"));

        f.vm.refresh();
        f.repo.requests.get(2).success(new ConversationBotsDto(List.of(
                new BotDto("bot-id", "helper_bot", "Helper Bot", "Helpful", true,
                        List.of(new BotDto.Command("roll", "Roll", "/roll@helper_bot")),
                        BotDto.KIND_BUILTIN, Boolean.TRUE, 3L)),
                true, true, null));
        assertNull(f.vm.selectCommand("chat-a", 1L, "bot-id", "helper_bot", "help"));
        assertNull(f.vm.insertSelected("draft @Bob", selection, ELIGIBLE));
    }

    @Test public void staleSaveAndDiscoveryCallbacksCannotUndoRefreshedMetadata() {
        Fixture f = new Fixture(Runnable::run);
        f.vm.initialize("chat-a");
        f.repo.requests.get(0).success(new ConversationBotsDto(List.of(
                metadataBot("bot-id", "helper_bot", true, 1L, true)), true, true, null));
        f.vm.refresh();
        Request staleSave = f.repo.requests.get(1);
        f.vm.notifyOwnerMetadataChanged("bot-id");
        staleSave.success(new ConversationBotsDto(List.of(
                metadataBot("bot-id", "helper_bot", true, 2L, true)), true, true, null));
        Request refreshed = f.repo.requests.get(2);
        f.vm.searchDiscovery("he");
        f.repo.discoveries.get(0).success(new BotPageDto(List.of(
                metadataBot("bot-id", "helper_bot", false, 1L, true)), null));
        assertEquals(Long.valueOf(2L),
                f.state().getConfirmed().getBots().get(0).getMetadataVersion());
        assertEquals(Long.valueOf(2L),
                f.state().getDiscoveryItems().get(0).getMetadataVersion());
        assertTrue(f.state().getDiscoveryItems().get(0).isInstalled());
        staleSave.success(new ConversationBotsDto(List.of(
                metadataBot("bot-id", "helper_bot", false, 1L, true)), true, true, null));
        refreshed.success(new ConversationBotsDto(List.of(
                metadataBot("bot-id", "helper_bot", true, 3L, true)), true, true, null));
        assertEquals(Long.valueOf(3L),
                f.state().getConfirmed().getBots().get(0).getMetadataVersion());
        assertEquals(Long.valueOf(3L),
                f.state().getDiscoveryItems().get(0).getMetadataVersion());
    }

    @Test public void retrofitDiscoveryRouteParsesVerifiedMetadataAndLegacyCatalog() throws Exception {
        MockWebServer server = new MockWebServer();
        server.start();
        try {
            Moshi moshi = new Moshi.Builder().build();
            BotApi api = new Retrofit.Builder()
                    .baseUrl(server.url("/"))
                    .client(new OkHttpClient())
                    .addConverterFactory(MoshiConverterFactory.create(moshi))
                    .build()
                    .create(BotApi.class);
            RetrofitBotRepository repository = new RetrofitBotRepository(api);

            String botJson = "{\"id\":\"bot-1\",\"username\":\"ext_bot\",\"displayName\":\"Ext\","
                    + "\"description\":\"Desc\",\"installed\":false,\"kind\":\"EXTERNAL\","
                    + "\"enabled\":true,\"metadataVersion\":4,"
                    + "\"commands\":[{\"command\":\"echo\",\"description\":\"Echo\","
                    + "\"usage\":\"/echo@ext_bot\"}]}";
            server.enqueue(new MockResponse().setResponseCode(200)
                    .setBody("{\"items\":[" + botJson + "],\"nextCursor\":\"bmV4dA\"}"));
            CapturedDiscovery captured = new CapturedDiscovery();
            repository.discover(" @HELP ", 20, null, captured);
            captured.await();
            assertNull(captured.failure);
            assertNotNull(captured.page);
            BotDto item = captured.page.getItems().get(0);
            assertEquals("EXTERNAL", item.getKind());
            assertTrue(item.isEnabled());
            assertEquals(Long.valueOf(4L), item.getMetadataVersion());
            assertEquals("bmV4dA", captured.page.getNextCursor());
            RecordedRequest request = server.takeRequest(2, TimeUnit.SECONDS);
            assertEquals("GET", request.getMethod());
            assertEquals("/api/v1/bots/discover?q=help&limit=20", request.getPath());
            assertEquals(0, request.getBodySize());

            server.enqueue(new MockResponse().setResponseCode(200)
                    .setBody("[" + botJson.replace("\"installed\":false", "\"installed\":true") + "]"));
            CapturedCatalog catalog = new CapturedCatalog();
            repository.catalog(catalog);
            catalog.await();
            assertNull(catalog.failure);
            assertEquals(1, catalog.bots.size());
            assertTrue(catalog.bots.get(0).isInstalled());
            assertEquals(Long.valueOf(4L), catalog.bots.get(0).getMetadataVersion());

            server.enqueue(new MockResponse().setResponseCode(400)
                    .setBody("{\"error\":{\"code\":\"VALIDATION_FAILED\","
                            + "\"message\":\"raw internal stack detail\"}}"));
            CapturedDiscovery invalid = new CapturedDiscovery();
            repository.discover("ok", 20, null, invalid);
            invalid.await();
            assertEquals(BotRepository.Failure.VALIDATION, invalid.failure);
            assertNull(invalid.page);

            List<BotDto> tooMany = new ArrayList<>();
            for (int i = 0; i < BotPageDto.MAX_ITEMS + 1; i++) {
                tooMany.add(metadataBot("id-" + i, "many_bot" + i, false, 1L, true));
            }
            String tooManyJson = "{\"items\":[" + String.join(",", tooMany.stream()
                    .map(BotsViewModelTest::json).toList()) + "],\"nextCursor\":null}";
            server.enqueue(new MockResponse().setResponseCode(200).setBody(tooManyJson));
            CapturedDiscovery unbounded = new CapturedDiscovery();
            repository.discover("ok", 20, null, unbounded);
            unbounded.await();
            assertEquals(BotRepository.Failure.UNKNOWN, unbounded.failure);

            server.enqueue(new MockResponse().setResponseCode(200)
                    .setBody("{\"items\":[" + botJson.replace("EXTERNAL", "UNKNOWN") + "]}"));
            CapturedDiscovery badKind = new CapturedDiscovery();
            repository.discover("ok", 20, null, badKind);
            badKind.await();
            assertEquals(BotRepository.Failure.UNKNOWN, badKind.failure);
        } finally {
            server.shutdown();
        }
    }

    @Test public void retrofitDiscoveryCancellationSuppressesLateCallbacks() {
        FakeBotApi api = new FakeBotApi();
        RetrofitBotRepository repository = new RetrofitBotRepository(api);
        CapturedDiscovery callback = new CapturedDiscovery();
        BotRepository.Cancellable handle = repository.discover("ok", 20, null, callback);
        assertEquals(1, api.discoverCalls);
        FakeCall call = api.last;
        handle.cancel();
        assertTrue(call.cancelled);
        call.respond(Response.success(new BotPageDto(List.of(), null)));
        call.fail(new IOException("late"));
        assertEquals(0, callback.count.get());
        assertNull(callback.page);
        assertNull(callback.failure);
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
    private static BotDto metadataBot(String id, String username, boolean installed, long version,
                                      boolean enabled) {
        return metadataBot(id, username, installed, version, enabled, "Echo");
    }
    private static BotDto metadataBot(String id, String username, boolean installed, long version,
                                      boolean enabled, String description) {
        return new BotDto(id, username, "Bot " + username, "Desc", installed,
                List.of(new BotDto.Command("echo", description, "/echo@" + username + " <text>")),
                username.startsWith("inst_") ? BotDto.KIND_BUILTIN : BotDto.KIND_EXTERNAL,
                enabled, version);
    }
    private static String json(BotDto bot) {
        return "{\"id\":\"" + bot.getId() + "\",\"username\":\"" + bot.getUsername()
                + "\",\"displayName\":\"" + bot.getDisplayName() + "\",\"description\":\""
                + bot.getDescription() + "\",\"installed\":false,\"kind\":\"" + bot.getKind()
                + "\",\"enabled\":true,\"metadataVersion\":" + bot.getMetadataVersion()
                + ",\"commands\":[{\"command\":\"echo\",\"description\":\"Echo\","
                + "\"usage\":\"/echo@" + bot.getUsername() + "\"}]}";
    }
    private static final class Fixture {
        final FakeRepository repo = new FakeRepository();
        final FakeSession session = new FakeSession();
        final FakeScheduler scheduler;
        final BotsViewModel vm;
        Fixture(Executor executor) { this(executor, new FakeScheduler()); }
        Fixture(Executor executor, FakeScheduler scheduler) {
            this.scheduler = scheduler;
            vm = new BotsViewModel(repo, session, executor, scheduler);
        }
        BotsViewModel.State state() { return vm.getUiState().getValue(); }
    }
    private static final class Queue implements Executor {
        final List<Runnable> actions = new ArrayList<>();
        public void execute(Runnable action) { actions.add(action); }
        void drain() { while (!actions.isEmpty()) actions.remove(0).run(); }
    }
    private static final class FakeScheduler implements BotsViewModel.Scheduler {
        final List<Task> tasks = new ArrayList<>();
        long lastDelay = -1;
        public BotRepository.Cancellable schedule(long delayMillis, Runnable task) {
            lastDelay = delayMillis;
            Task scheduled = new Task(delayMillis, task);
            tasks.add(scheduled);
            return () -> scheduled.cancelled = true;
        }
        void runReady() {
            List<Task> current = new ArrayList<>(tasks);
            tasks.clear();
            for (Task task : current) if (!task.cancelled) task.run.run();
        }
        static final class Task {
            final long delay;
            final Runnable run;
            boolean cancelled;
            Task(long delay, Runnable run) { this.delay = delay; this.run = run; }
        }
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
    private static final class DiscoveryRequest implements BotRepository.Cancellable {
        final BotRepository.DiscoveryCallback callback;
        final String query;
        final int limit;
        final String cursor;
        final boolean append;
        boolean cancelled;
        DiscoveryRequest(BotRepository.DiscoveryCallback callback, String query, int limit,
                         String cursor, boolean append) {
            this.callback = callback; this.query = query; this.limit = limit;
            this.cursor = cursor; this.append = append;
        }
        public void cancel() { cancelled = true; }
        void success(BotPageDto page) { callback.onSuccess(page); }
        void fail(BotRepository.Failure failure) { callback.onFailure(failure); }
    }
    private static final class FakeRepository implements BotRepository {
        final List<Request> requests = new ArrayList<>();
        final List<DiscoveryRequest> discoveries = new ArrayList<>();
        public Cancellable catalog(CatalogCallback callback) { throw new AssertionError("Conversation state supplies catalog"); }
        public Cancellable load(String conversationId, Callback callback) { return add(callback, null, false); }
        public Cancellable setInstalled(String conversationId, String username, boolean installed, Callback callback) {
            return add(callback, username, installed);
        }
        public Cancellable discover(String query, int limit, String cursor,
                                    DiscoveryCallback callback) {
            DiscoveryRequest request = new DiscoveryRequest(callback, query, limit, cursor,
                    cursor != null);
            discoveries.add(request);
            return request;
        }
        private Cancellable add(Callback callback, String username, boolean installed) {
            Request request = new Request(callback, username, installed); requests.add(request); return request;
        }
    }
    private static final class FakeBotApi implements BotApi {
        int discoverCalls;
        FakeCall last = new FakeCall();
        public Call<List<BotDto>> catalog() { throw new AssertionError(); }
        public Call<BotPageDto> discover(String query, int limit, String cursor) {
            discoverCalls++;
            last = new FakeCall();
            return last;
        }
        public Call<ConversationBotsDto> list(String conversationId) { throw new AssertionError(); }
        public Call<ConversationBotsDto> install(String conversationId, String username) { throw new AssertionError(); }
        public Call<ConversationBotsDto> remove(String conversationId, String username) { throw new AssertionError(); }
    }
    private static final class FakeCall implements Call<BotPageDto> {
        retrofit2.Callback<BotPageDto> callback;
        boolean cancelled;
        boolean executed;
        public void enqueue(retrofit2.Callback<BotPageDto> callback) {
            this.callback = callback; this.executed = true;
        }
        public Response<BotPageDto> execute() throws IOException { throw new IOException(); }
        public boolean isExecuted() { return executed; }
        public void cancel() { cancelled = true; }
        public boolean isCanceled() { return cancelled; }
        public Call<BotPageDto> clone() { return new FakeCall(); }
        public okhttp3.Request request() {
            return new okhttp3.Request.Builder().url("http://localhost/").build();
        }
        public okio.Timeout timeout() { return new okio.Timeout(); }
        void respond(Response<BotPageDto> response) { callback.onResponse(this, response); }
        void fail(Throwable failure) { callback.onFailure(this, failure); }
    }
    private static final class CapturedDiscovery implements BotRepository.DiscoveryCallback {
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicInteger count = new AtomicInteger();
        BotPageDto page;
        BotRepository.Failure failure;
        public void onSuccess(BotPageDto page) {
            count.incrementAndGet(); this.page = page; latch.countDown();
        }
        public void onFailure(BotRepository.Failure failure) {
            count.incrementAndGet(); this.failure = failure; latch.countDown();
        }
        void await() throws InterruptedException {
            if (!latch.await(5, TimeUnit.SECONDS)) throw new AssertionError("callback timeout");
        }
    }
    private static final class CapturedCatalog implements BotRepository.CatalogCallback {
        final CountDownLatch latch = new CountDownLatch(1);
        List<BotDto> bots;
        BotRepository.Failure failure;
        public void onSuccess(List<BotDto> bots) {
            this.bots = bots; latch.countDown();
        }
        public void onFailure(BotRepository.Failure failure) {
            this.failure = failure; latch.countDown();
        }
        void await() throws InterruptedException {
            if (!latch.await(5, TimeUnit.SECONDS)) throw new AssertionError("callback timeout");
        }
    }
}
