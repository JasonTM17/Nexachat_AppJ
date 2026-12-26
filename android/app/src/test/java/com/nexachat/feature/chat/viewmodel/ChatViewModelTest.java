package com.nexachat.feature.chat.viewmodel;

import android.net.Uri;
import com.nexachat.core.realtime.ephemeral.EphemeralStateRouter;
import androidx.arch.core.executor.testing.InstantTaskExecutorRule;
import androidx.lifecycle.SavedStateHandle;
import androidx.lifecycle.ViewModelStore;
import com.nexachat.core.common.ApiError;
import com.nexachat.core.common.Result;
import com.nexachat.core.common.Unit;
import com.nexachat.core.crypto.KeysetTrustStore;
import com.nexachat.core.media.EncryptedAttachmentStore;
import com.nexachat.core.network.dto.AttachmentDto;
import com.nexachat.core.network.dto.MessageDto;
import com.nexachat.core.network.dto.MessagePageDto;
import com.nexachat.core.network.dto.TranslateResponseDto;
import com.nexachat.core.network.stomp.RealtimeSession;
import com.nexachat.core.storage.RecallWindowConfig;
import com.nexachat.core.storage.TokenStore;
import com.nexachat.data.repository.AttachmentRepository;
import com.nexachat.data.model.AttachmentSendTicket;
import com.nexachat.data.model.AttachmentUploadEvent;
import com.nexachat.data.support.LocalAttachment;
import com.nexachat.data.support.ChatMessage;
import com.nexachat.data.repository.ComposerDraftRepository;
import com.nexachat.data.repository.ConversationRepository;
import com.nexachat.data.model.ConversationSummary;
import com.nexachat.data.model.DeliveryStatus;
import com.nexachat.data.support.GroupDetail;
import com.nexachat.data.support.GroupMember;
import com.nexachat.data.support.MessageJump;
import com.nexachat.data.repository.MessageRepository;
import com.nexachat.data.model.MessageSearchResult;
import com.nexachat.data.support.PeerPresence;
import com.nexachat.data.model.ReadEvent;
import com.nexachat.data.repository.TranslationRepository;
import com.nexachat.data.model.TypingEvent;
import com.nexachat.feature.media.model.PendingAttachment;
import com.nexachat.feature.safety.repository.SafetyRepository;
import io.reactivex.rxjava3.android.plugins.RxAndroidPlugins;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.core.Maybe;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.plugins.RxJavaPlugins;
import io.reactivex.rxjava3.processors.BehaviorProcessor;
import io.reactivex.rxjava3.processors.PublishProcessor;
import io.reactivex.rxjava3.schedulers.TestScheduler;
import io.reactivex.rxjava3.schedulers.Schedulers;
import io.reactivex.rxjava3.subjects.CompletableSubject;
import io.reactivex.rxjava3.subjects.SingleSubject;
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import com.nexachat.core.network.dto.MessageMention;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TestRule;
import org.mockito.ArgumentMatchers;
import org.mockito.Mockito;
import org.mockito.stubbing.Answer;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.feature.chat.model.ChatSearchState;
import com.nexachat.feature.chat.model.MentionDraft;
public final class ChatViewModelTest {

    private static final String CONVERSATION_ID = "c-1";
    private static final String TARGET_CONVERSATION_ID = "c-target";

    @Rule
    public final TestRule instantTaskExecutorRule = new InstantTaskExecutorRule();

    private final TestScheduler timerScheduler = new TestScheduler();
    private final ViewModelStore viewModelStore = new ViewModelStore();
    private int viewModelCount;
    private MessageRepository messageRepository;
    private ConversationRepository conversationRepository;
    private AttachmentRepository attachmentRepository;
    private RealtimeSession session;
    private TokenStore tokenStore;
    private BehaviorProcessor<List<ChatMessage>> messagesFlow;
    private PublishProcessor<Optional<ConversationSummary>> conversationFlow;
    private PublishProcessor<TypingEvent> typingFlow;
    private BehaviorProcessor<Boolean> isOpenFlow;
    private BehaviorProcessor<Boolean> restReachabilityFlow;
    private BehaviorProcessor<List<ChatMessage>> pinsFlow;
    private PublishProcessor<ApiError> interactionFlow;
    private PublishProcessor<ReadEvent> readEventsFlow;
    private PublishProcessor<MessageRepository.SendValidationFailure> sendValidationFailures;
    private ChatViewModel viewModel;
    private Uri uri;

    @Before
    public void setUp() {
        RxJavaPlugins.setIoSchedulerHandler(ignored -> Schedulers.trampoline());
        RxJavaPlugins.setComputationSchedulerHandler(ignored -> timerScheduler);
        RxAndroidPlugins.setInitMainThreadSchedulerHandler(ignored -> Schedulers.trampoline());

        messageRepository = Mockito.mock(MessageRepository.class);
        conversationRepository = Mockito.mock(ConversationRepository.class);
        attachmentRepository = Mockito.mock(AttachmentRepository.class);
        session = Mockito.mock(RealtimeSession.class);
        tokenStore = Mockito.mock(TokenStore.class);
        messagesFlow = BehaviorProcessor.createDefault(List.of());
        conversationFlow = PublishProcessor.create();
        typingFlow = PublishProcessor.create();
        isOpenFlow = BehaviorProcessor.createDefault(true);
        restReachabilityFlow = BehaviorProcessor.createDefault(false);
        pinsFlow = BehaviorProcessor.createDefault(List.of());
        interactionFlow = PublishProcessor.create();
        readEventsFlow = PublishProcessor.create();
        sendValidationFailures = PublishProcessor.create();
        uri = Mockito.mock(Uri.class);

        when(messageRepository.messagesFlow(anyString())).thenReturn(messagesFlow);
        when(messageRepository.getTypingEvents()).thenReturn(typingFlow);
        when(messageRepository.pinsFlow(anyString())).thenReturn(pinsFlow);
        when(messageRepository.getInteractionEvents()).thenReturn(interactionFlow);
        when(messageRepository.getReadEvents()).thenReturn(readEventsFlow);
        when(messageRepository.getSendValidationFailures()).thenReturn(sendValidationFailures);
        when(messageRepository.getRestReachability()).thenReturn(restReachabilityFlow);
        doNothing().when(messageRepository).closeConversation(anyString());
        when(messageRepository.openConversation(anyString())).thenReturn(Completable.complete());
        when(messageRepository.refreshHistory(anyString(), nullable(Long.class)))
                .thenReturn(Single.just(new Result.Success<>(new MessagePageDto())));
        when(messageRepository.refreshHistory(anyString()))
                .thenReturn(Single.just(new Result.Success<>(new MessagePageDto())));
        when(messageRepository.sendRead(anyString(), anyLong())).thenReturn(Completable.complete());
        when(messageRepository.send(anyString(), any(), any(), anyString(), any()))
                .thenReturn(Completable.complete());
        when(messageRepository.send(anyString(), any(), any(), anyString(), any(), any(),
                org.mockito.ArgumentMatchers.anyBoolean())).thenReturn(Completable.complete());
        when(messageRepository.retry(anyString())).thenReturn(Completable.complete());
        when(messageRepository.toggleReaction(anyString(), anyString(), anyString()))
                .thenReturn(Completable.complete());
        when(messageRepository.pinMessage(anyString(), anyString())).thenReturn(Completable.complete());
        when(messageRepository.unpinMessage(anyString(), anyString())).thenReturn(Completable.complete());
        when(messageRepository.isMine(nullable(String.class))).thenAnswer(invocation ->
                Single.just(Objects.equals("me-1", invocation.getArgument(0))));
        when(messageRepository.keysetPauseCode(anyString(), anyString()))
                .thenReturn(Single.just(Optional.empty()));
        when(messageRepository.loadUntilLoaded(anyString(), anyString(), anyInt()))
                .thenReturn(Single.just(MessageJump.NotFound.INSTANCE));
        when(messageRepository.editMessage(anyString(), anyString(), anyString()))
                .thenReturn(Single.just(new Result.Success<>(Unit.INSTANCE)));
        when(messageRepository.editMessage(anyString(), anyString(), anyString(), any(), any()))
                .thenReturn(Single.just(new Result.Success<>(Unit.INSTANCE)));
        when(messageRepository.deleteMessage(anyString(), anyString()))
                .thenReturn(Single.just(new Result.Success<>(Unit.INSTANCE)));
        when(messageRepository.hideMessageForMe(anyString())).thenReturn(Completable.complete());
        when(tokenStore.observeRecallWindowConfig()).thenReturn(Flowable.just(RecallWindowConfig.DEFAULT));
        when(messageRepository.searchMessages(anyString(), anyString(), nullable(Long.class), anyInt()))
                .thenReturn(Single.just(new Result.Success<>(
                        new MessageSearchResult(List.of(), false, null))));
        when(conversationRepository.groupDetail(anyString())).thenReturn(Single.just(
                new Result.Success<>(new GroupDetail("Group", List.of(
                        new GroupMember("me-1", "Me", null, null, GroupMember.ROLE_ADMIN),
                        new GroupMember("u-2", "Lan", null, null, "MEMBER"))))));

        when(uri.getLastPathSegment()).thenReturn("pic.png");
        when(messageRepository.queueAttachment(anyString(), any(), nullable(Long.class),
                nullable(String.class), any())).thenReturn(Completable.complete());
        when(messageRepository.cancelAttachmentStaging(any())).thenReturn(Single.just(true));
        when(attachmentRepository.downloadToCache(anyString(), nullable(String.class)))
                .thenReturn(Single.just(Result.failure(new ApiError.Network("down"))));
        when(conversationRepository.conversationFlow(anyString())).thenReturn(conversationFlow);
        when(session.getIsOpen()).thenReturn(isOpenFlow);
        when(session.sendTyping(anyString())).thenReturn(true);

        viewModel = newViewModel(new SavedStateHandle(Map.of("conversationId", CONVERSATION_ID)));
    }

    @After
    public void tearDown() {
        viewModelStore.clear();
        RxJavaPlugins.reset();
        RxAndroidPlugins.reset();
    }

    private ChatViewModel newViewModel(SavedStateHandle handle) {
        ChatViewModel created = new ChatViewModel(
                handle, messageRepository, conversationRepository, attachmentRepository, session, tokenStore);
        viewModelStore.put("chat-" + (++viewModelCount), created);
        return created;
    }

    private ChatViewModel newKeysetViewModel(KeysetTrustStore trustStore) {
        ChatViewModel created = new ChatViewModel(
                new SavedStateHandle(Map.of("conversationId", CONVERSATION_ID)),
                messageRepository, conversationRepository, attachmentRepository,
                session, tokenStore, trustStore);
        viewModelStore.put("chat-" + (++viewModelCount), created);
        return created;
    }

    private ChatViewModel newTranslationViewModel(TranslationRepository repository) {
        ChatViewModel created = new ChatViewModel(
                new SavedStateHandle(Map.of("conversationId", CONVERSATION_ID)),
                messageRepository, conversationRepository, attachmentRepository,
                session, tokenStore, null, null, null, null, repository, null);
        viewModelStore.put("chat-" + (++viewModelCount), created);
        return created;
    }

    @Test
    public void clearingConversationDisposesSearchAndTranslationWithoutLateUpdates() {
        TranslationRepository repository = Mockito.mock(TranslationRepository.class);
        SingleSubject<Result<TranslateResponseDto>> pendingTranslation = SingleSubject.create();
        SingleSubject<Result<MessageSearchResult>> pendingSearch = SingleSubject.create();
        when(repository.translate(eq("m-1"), anyString())).thenReturn(pendingTranslation);
        when(messageRepository.searchMessages(eq(CONVERSATION_ID), eq("open"), isNull(), anyInt()))
                .thenReturn(pendingSearch);
        ChatViewModel vm = newTranslationViewModel(repository);
        vm.translateMessage(message("m-1", 1, false));
        vm.search("open");
        timerScheduler.advanceTimeBy(ChatViewModel.SEARCH_DEBOUNCE_MS, TimeUnit.MILLISECONDS);
        assertTrue(pendingSearch.hasObservers());
        assertTrue(pendingTranslation.hasObservers());

        viewModelStore.clear();
        assertFalse(pendingSearch.hasObservers());
        assertFalse(pendingTranslation.hasObservers());
        pendingTranslation.onSuccess(new Result.Success<>(
                new TranslateResponseDto("late", "en", "vi", false)));
        pendingSearch.onSuccess(new Result.Success<>(
                new MessageSearchResult(List.of(message("late", 2, false)), false, null)));
        assertTrue(vm.getSearchState().getValue().getResults().isEmpty());
        assertNull(vm.getTranslations().getValue().get("m-1").getText());
    }

    @Test
    public void manualTranslationTimeoutCanBeRetried() {
        TranslationRepository repository = Mockito.mock(TranslationRepository.class);
        when(repository.translate(eq("m-1"), anyString())).thenReturn(
                Single.just(Result.failure(ApiError.Timeout.INSTANCE)),
                Single.just(new Result.Success<>(new TranslateResponseDto("xin chào", "en", "vi", false))));
        ChatViewModel vm = newTranslationViewModel(repository);
        ChatMessage message = message("m-1", 1, false);

        vm.translateMessage(message);
        TranslationUiState timeout = vm.getTranslations().getValue().get("m-1");
        assertEquals(TranslationUiState.Status.ERROR, timeout.getStatus());
        assertEquals("TIMEOUT", timeout.getErrorCode());
        vm.retryTranslation(message);
        assertEquals("xin chào", vm.getTranslations().getValue().get("m-1").getText());
    }

    @Test
    public void manualTranslationPreservesConsentRequired() {
        TranslationRepository repository = Mockito.mock(TranslationRepository.class);
        when(repository.translate(eq("m-1"), anyString())).thenReturn(
                Single.just(Result.failure(ApiError.from(403, "AI_CONSENT_REQUIRED"))));
        ChatViewModel vm = newTranslationViewModel(repository);

        vm.translateMessage(message("m-1", 1, false));

        TranslationUiState denied = vm.getTranslations().getValue().get("m-1");
        assertEquals(TranslationUiState.Status.ERROR, denied.getStatus());
        assertEquals("AI_CONSENT_REQUIRED", denied.getErrorCode());
    }

    @Test
    public void manualTranslationPreservesPermanentRefusalCodes() {
        TranslationRepository repository = Mockito.mock(TranslationRepository.class);
        when(repository.translate(eq("m-opted-out"), anyString())).thenReturn(
                Single.just(Result.failure(ApiError.from(403, "AI_OPTED_OUT"))));
        when(repository.translate(eq("m-e2ee"), anyString())).thenReturn(
                Single.just(Result.failure(ApiError.from(400, "E2EE_AI_UNAVAILABLE"))));
        when(repository.translate(eq("m-unsupported"), anyString())).thenReturn(
                Single.just(Result.failure(ApiError.from(422, "TRANSLATION_UNSUPPORTED"))));
        ChatViewModel vm = newTranslationViewModel(repository);

        vm.translateMessage(message("m-opted-out", 1, false));
        vm.translateMessage(message("m-e2ee", 2, false));
        vm.translateMessage(message("m-unsupported", 3, false));

        assertEquals("AI_OPTED_OUT", vm.getTranslations().getValue().get("m-opted-out").getErrorCode());
        assertEquals("E2EE_AI_UNAVAILABLE", vm.getTranslations().getValue().get("m-e2ee").getErrorCode());
        assertEquals("TRANSLATION_UNSUPPORTED",
                vm.getTranslations().getValue().get("m-unsupported").getErrorCode());
    }

    @Test
    public void staleGetTranslateTargetLangResponseDoesNotOverwriteNewerLoad() {
        TranslationRepository repository = Mockito.mock(TranslationRepository.class);
        com.nexachat.data.repository.SettingsRepository settings =
                Mockito.mock(com.nexachat.data.repository.SettingsRepository.class);
        com.nexachat.core.network.dto.TranslatePrefsDto prefs =
                Mockito.mock(com.nexachat.core.network.dto.TranslatePrefsDto.class);
        when(prefs.isAutoTranslate()).thenReturn(false);
        when(prefs.getTargetLang()).thenReturn(null);
        when(repository.getPrefs(CONVERSATION_ID))
                .thenReturn(Single.just(new Result.Success<>(prefs)));
        when(repository.sweepExpired(anyLong())).thenReturn(Completable.complete());
        when(repository.cachedTranslations(any(), anyString())).thenReturn(Single.just(List.of()));

        when(settings.getShowSeen())
                .thenReturn(io.reactivex.rxjava3.core.Flowable.just(true));
        io.reactivex.rxjava3.processors.PublishProcessor<String> first =
                io.reactivex.rxjava3.processors.PublishProcessor.create();
        io.reactivex.rxjava3.processors.PublishProcessor<String> second =
                io.reactivex.rxjava3.processors.PublishProcessor.create();
        when(settings.getTranslateTargetLang()).thenReturn(first, second);

        ChatViewModel vm = new ChatViewModel(
                new SavedStateHandle(Map.of("conversationId", CONVERSATION_ID)),
                messageRepository, conversationRepository, attachmentRepository,
                session, tokenStore, null, settings, null, null, repository, null);
        viewModelStore.put("chat-" + (++viewModelCount), vm);

        vm.loadTranslatePrefs();
        vm.loadTranslatePrefs();
        second.onNext("fr");
        first.onNext("vi");

        assertEquals("fr", vm.effectiveTargetLang());
    }

    @Test
    public void dismissedInFlightTranslationCannotReplaceTheNextRequest() {
        TranslationRepository repository = Mockito.mock(TranslationRepository.class);
        SingleSubject<Result<TranslateResponseDto>> first = SingleSubject.create();
        SingleSubject<Result<TranslateResponseDto>> second = SingleSubject.create();
        when(repository.translate(eq("m-1"), anyString())).thenReturn(first, second);
        ChatViewModel vm = newTranslationViewModel(repository);
        ChatMessage message = message("m-1", 1, false);

        vm.translateMessage(message);
        vm.showOriginal(message);
        vm.translateMessage(message);
        first.onSuccess(new Result.Success<>(new TranslateResponseDto("old response", "vi", "en", false)));
        assertEquals(TranslationUiState.Status.LOADING, vm.getTranslations().getValue().get("m-1").getStatus());
        second.onSuccess(new Result.Success<>(new TranslateResponseDto("new response", "vi", "en", false)));
        assertEquals("new response", vm.getTranslations().getValue().get("m-1").getText());
    }

    @Test
    public void staleAutoTranslateResponseDoesNotOverwriteAfterLanguageChange() {
        TranslationRepository repository = Mockito.mock(TranslationRepository.class);
        com.nexachat.core.network.dto.TranslatePrefsDto enPrefs =
                Mockito.mock(com.nexachat.core.network.dto.TranslatePrefsDto.class);
        when(enPrefs.isAutoTranslate()).thenReturn(true);
        when(enPrefs.getTargetLang()).thenReturn("en");
        com.nexachat.core.network.dto.TranslatePrefsDto viPrefs =
                Mockito.mock(com.nexachat.core.network.dto.TranslatePrefsDto.class);
        when(viPrefs.isAutoTranslate()).thenReturn(true);
        when(viPrefs.getTargetLang()).thenReturn("vi");
        when(repository.getPrefs(CONVERSATION_ID))
                .thenReturn(Single.just(new Result.Success<>(enPrefs)));
        when(repository.setPrefs(eq(CONVERSATION_ID), eq(true), eq("vi")))
                .thenReturn(Single.just(new Result.Success<>(viPrefs)));
        when(repository.sweepExpired(anyLong())).thenReturn(Completable.complete());
        when(repository.cachedTranslations(any(), anyString())).thenReturn(Single.just(List.of()));

        SingleSubject<Result<com.nexachat.core.network.dto.TranslateBatchResponse>> enBatch =
                SingleSubject.create();
        SingleSubject<Result<com.nexachat.core.network.dto.TranslateBatchResponse>> viBatch =
                SingleSubject.create();
        when(repository.translateBatch(eq(CONVERSATION_ID), any(), eq("en"))).thenReturn(enBatch);
        when(repository.translateBatch(eq(CONVERSATION_ID), any(), eq("vi"))).thenReturn(viBatch);

        ChatViewModel vm = newTranslationViewModel(repository);
        messagesFlow.onNext(List.of(message("m-1", 1L, false)));
        vm.loadTranslatePrefs();

        vm.setTranslateTargetLang("vi");

        com.nexachat.core.network.dto.TranslateBatchResponse.Item staleItem =
                Mockito.mock(com.nexachat.core.network.dto.TranslateBatchResponse.Item.class);
        when(staleItem.getMessageId()).thenReturn("m-1");
        when(staleItem.getSourceLang()).thenReturn("en");
        when(staleItem.getText()).thenReturn("hello");
        com.nexachat.core.network.dto.TranslateBatchResponse staleResponse =
                Mockito.mock(com.nexachat.core.network.dto.TranslateBatchResponse.class);
        when(staleResponse.getResults()).thenReturn(List.of(staleItem));
        enBatch.onSuccess(new Result.Success<>(staleResponse));

        assertFalse(vm.isTranslated("m-1"));

        com.nexachat.core.network.dto.TranslateBatchResponse.Item freshItem =
                Mockito.mock(com.nexachat.core.network.dto.TranslateBatchResponse.Item.class);
        when(freshItem.getMessageId()).thenReturn("m-1");
        when(freshItem.getSourceLang()).thenReturn("en");
        when(freshItem.getText()).thenReturn("xin chao");
        com.nexachat.core.network.dto.TranslateBatchResponse freshResponse =
                Mockito.mock(com.nexachat.core.network.dto.TranslateBatchResponse.class);
        when(freshResponse.getResults()).thenReturn(List.of(freshItem));
        viBatch.onSuccess(new Result.Success<>(freshResponse));

        TranslationUiState translated = vm.getTranslations().getValue().get("m-1");
        assertEquals("vi", translated.getTargetLang());
        assertEquals("xin chao", translated.getText());
    }

    private static KeysetTrustStore.Record trustRecord(
            KeysetTrustStore.TrustState trustState) {
        return new KeysetTrustStore.Record(trustState, "00", new byte[] {1}, null, 1L);
    }

    private static ConversationSummary e2eeSummary(boolean e2eeEnabled) {
        return new ConversationSummary(
                CONVERSATION_ID, "DIRECT", null, null, null, null,
                0L, 0, 0L, "Peer", null, null, 0L, 0L, null, "peer-1",
                false, null, false, null, false, false, false, null,
                List.of(), e2eeEnabled, false, null);
    }

    private ChatViewModel.UiState state() {
        return viewModel.getUiState().getValue();
    }

    private ChatSearchState searchState() {
        return viewModel.getSearchState().getValue();
    }

    @Test
    public void restSuccessHidesDisconnectedBannerWhileWebSocketIsDown() {
        isOpenFlow.onNext(false);
        assertFalse(state().isConnected());

        restReachabilityFlow.onNext(true);

        assertTrue(state().isConnected());
    }

    @Test
    public void networkFailureShowsDisconnectedBannerAfterRestWasReachable() {
        isOpenFlow.onNext(false);
        restReachabilityFlow.onNext(true);
        assertTrue(state().isConnected());

        restReachabilityFlow.onNext(false);

        assertFalse(state().isConnected());
    }

    @Test
    public void websocketReconnectHidesDisconnectedBannerEvenAfterRestFailure() {
        isOpenFlow.onNext(false);
        restReachabilityFlow.onNext(false);
        assertFalse(state().isConnected());

        isOpenFlow.onNext(true);

        assertTrue(state().isConnected());
    }

    @Test
    public void realtimeConnectedTracksStompOpenStateForCallReconciliation() {
        assertEquals(Boolean.TRUE, viewModel.getRealtimeConnected().getValue());
        isOpenFlow.onNext(false);
        assertEquals(Boolean.FALSE, viewModel.getRealtimeConnected().getValue());
        isOpenFlow.onNext(true);
        assertEquals(Boolean.TRUE, viewModel.getRealtimeConnected().getValue());
    }

    @Test
    public void isRealtimeOpenReadsTheSynchronousStompStateForResumeGating() {
        when(session.isCurrentlyOpen()).thenReturn(true);
        assertTrue(viewModel.isRealtimeOpen());
        when(session.isCurrentlyOpen()).thenReturn(false);
        assertFalse(viewModel.isRealtimeOpen());
    }

    private static ChatMessage message(
            String id, Long seq, boolean mine, DeliveryStatus status, String clientMessageId) {
        return new ChatMessage(
                id,
                CONVERSATION_ID,
                seq,
                mine ? "me-1" : "u-other",
                mine ? "Me" : "Lan",
                MessageDto.TYPE_TEXT,
                "hello " + id,
                null,
                null,
                null,
                1_700_000_000_000L,
                clientMessageId,
                status,
                mine,
                List.of(),
                List.of(),
                null,
                null);
    }

    private static ChatMessage message(String id, long seq, boolean mine) {
        return message(id, seq, mine, DeliveryStatus.SENT, null);
    }

    private static ChatMessage changed(
            ChatMessage source, String type, Long deletedAtEpochMs) {
        return new ChatMessage(
                source.getId(), source.getConversationId(), source.getSeq(), source.getSenderId(),
                source.getSenderDisplayName(), type, source.getContent(), source.getReplyToId(),
                source.getReplyToSenderName(), source.getReplyToSnippet(), source.getCreatedAtEpochMs(),
                source.getClientMessageId(), source.getStatus(), source.getMine(), source.getAttachments(),
                source.getReactions(), source.getEditedAtEpochMs(), deletedAtEpochMs);
    }

    private static ConversationSummary summary(
            String type, String role, String otherUserId, PeerPresence presence) {
        return new ConversationSummary(
                CONVERSATION_ID,
                type,
                "GROUP".equals(type) ? "Group" : null,
                null,
                null,
                null,
                0L,
                0,
                "GROUP".equals(type) ? null : "Peer",
                null,
                null,
                0L,
                role,
                otherUserId,
                false,
                presence);
    }

    private static void verifySend(
            MessageRepository repository,
            String conversationId,
            String content,
            String replyToId,
            String type,
            List<AttachmentDto> attachments,
            int count) {
        verify(repository, times(count)).send(
                eq(conversationId), eq(content), eq(replyToId), eq(type), eq(attachments));
    }

    @Test
    public void composerFlushPersistsLatestDraftImmediately() {
        ComposerDraftRepository drafts = Mockito.mock(ComposerDraftRepository.class);
        when(drafts.load(anyString())).thenReturn(Maybe.empty());
        when(drafts.save(anyString(), any())).thenReturn(Completable.complete());
        ChatViewModel vm = new ChatViewModel(
                new SavedStateHandle(Map.of("conversationId", CONVERSATION_ID)),
                messageRepository, conversationRepository, attachmentRepository,
                session, tokenStore, null, null, null, null, null, drafts);
        viewModelStore.put("chat-" + (++viewModelCount), vm);

        vm.onComposerDraftChange(MentionDraft.empty("latest draft"));
        vm.flushComposerDraft();

        verify(drafts, Mockito.atLeastOnce()).save(eq(CONVERSATION_ID),
                ArgumentMatchers.argThat(d -> "latest draft".equals(d.getContent())));
    }

    @Test
    public void composerFlushDeletesRowWhenDraftIsEmpty() {
        ComposerDraftRepository drafts = Mockito.mock(ComposerDraftRepository.class);
        when(drafts.load(anyString())).thenReturn(Maybe.empty());
        when(drafts.save(anyString(), any())).thenReturn(Completable.complete());
        ChatViewModel vm = new ChatViewModel(
                new SavedStateHandle(Map.of("conversationId", CONVERSATION_ID)),
                messageRepository, conversationRepository, attachmentRepository,
                session, tokenStore, null, null, null, null, null, drafts);
        viewModelStore.put("chat-" + (++viewModelCount), vm);

        vm.onComposerDraftChange(MentionDraft.empty("typed then erased"));
        vm.onComposerDraftChange(MentionDraft.empty(""));
        vm.flushComposerDraft();

        verify(drafts, Mockito.atLeastOnce()).save(eq(CONVERSATION_ID),
                ArgumentMatchers.argThat(d -> d.getContent().isEmpty()));
    }

    @Test
    public void composerFlushSkipsWriteWhenNothingWasEverDrafted() {
        ComposerDraftRepository drafts = Mockito.mock(ComposerDraftRepository.class);
        when(drafts.load(anyString())).thenReturn(Maybe.empty());
        when(drafts.save(anyString(), any())).thenReturn(Completable.complete());
        ChatViewModel vm = new ChatViewModel(
                new SavedStateHandle(Map.of("conversationId", CONVERSATION_ID)),
                messageRepository, conversationRepository, attachmentRepository,
                session, tokenStore, null, null, null, null, null, drafts);
        viewModelStore.put("chat-" + (++viewModelCount), vm);

        vm.flushComposerDraft();

        // No row can exist: nothing was typed and the store emitted none, so
        // the delete is a guaranteed no-op and must not hit Room at all.
        verify(drafts, never()).save(anyString(), any());
    }

    @Test
    public void clearComposerDraftEmptiesInputAndDeletesPersistedRow() {
        ComposerDraftRepository drafts = Mockito.mock(ComposerDraftRepository.class);
        when(drafts.load(anyString())).thenReturn(Maybe.empty());
        when(drafts.save(anyString(), any())).thenReturn(Completable.complete());
        when(drafts.clear(anyString())).thenReturn(Completable.complete());
        ChatViewModel vm = new ChatViewModel(
                new SavedStateHandle(Map.of("conversationId", CONVERSATION_ID)),
                messageRepository, conversationRepository, attachmentRepository,
                session, tokenStore, null, null, null, null, null, drafts);
        viewModelStore.put("chat-" + (++viewModelCount), vm);

        vm.onComposerDraftChange(MentionDraft.empty("scheduled soon"));
        assertEquals("scheduled soon", vm.getUiState().getValue().getInput());

        vm.clearComposerDraft();

        assertEquals("", vm.getUiState().getValue().getInput());
        assertTrue(vm.getMentionDraft().getMentions().isEmpty());
        assertNull(vm.getUiState().getValue().getReplyTarget());
        verify(drafts).clear(CONVERSATION_ID);
    }

    @Test
    public void sendClearIsSerializedAfterInFlightDebouncedSave() {
        ComposerDraftRepository drafts = Mockito.mock(ComposerDraftRepository.class);
        when(drafts.load(anyString())).thenReturn(Maybe.empty());
        // The save stays in flight until the test commits it, modelling a slow
        // Room write that cannot be un-committed once it lands.
        CompletableSubject saveGate = CompletableSubject.create();
        List<String> order = Collections.synchronizedList(new ArrayList<>());
        when(drafts.save(anyString(), any()))
                .thenAnswer(inv -> saveGate.doOnComplete(() -> order.add("save")));
        when(drafts.clear(anyString()))
                .thenReturn(Completable.fromAction(() -> order.add("clear")));
        ChatViewModel vm = new ChatViewModel(
                new SavedStateHandle(Map.of("conversationId", CONVERSATION_ID)),
                messageRepository, conversationRepository, attachmentRepository,
                session, tokenStore, null, null, null, null, null, drafts);
        viewModelStore.put("chat-" + (++viewModelCount), vm);

        vm.onComposerDraftChange(MentionDraft.empty("sent text"));
        Assert.assertTrue("debounced save should be in flight", saveGate.hasObservers());
        vm.send();
        saveGate.onComplete();

        // If an in-flight or follow-up save can commit after the clear, the
        // sent text is resurrected as a draft row. send() also flushes a
        // durable copy, so more than one save is expected; the clear must come
        // last and only once.
        long deadline = System.currentTimeMillis() + 2000;
        while (!order.contains("clear") && System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(10);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        assertEquals(1, order.stream().filter("clear"::equals).count());
        assertEquals("clear", order.get(order.size() - 1));
        assertEquals("save", order.get(0));
        assertTrue(order.size() >= 2);
    }

    @Test
    public void sendClearsInputAndDelegatesToOutboxPipeline() {
        viewModel.onInputChange("xin chào");
        assertEquals("xin chào", state().getInput());

        viewModel.send();

        assertEquals("", state().getInput());
        verifySend(messageRepository, CONVERSATION_ID, "xin chào", null,
                MessageDto.TYPE_TEXT, List.of(), 1);
    }

    @Test
    public void mentionDraftPersistsAndSendUsesFinalTrimmedOffsets() {
        String text = "Hi @Lan  ";
        MentionDraft draft = MentionDraft.empty(text).withMention(text, "u-2", 3, 4);
        viewModel.onComposerDraftChange(draft);
        assertEquals(draft.getMentions(), viewModel.getMentionDraft().getMentions());

        viewModel.send();

        verify(messageRepository).send(eq(CONVERSATION_ID), eq("Hi @Lan"), isNull(),
                eq(MessageDto.TYPE_TEXT), org.mockito.ArgumentMatchers.<List<AttachmentDto>>eq(List.of()),
                eq(List.of(new MessageMention("u-2", 3, 4))), eq(false));
        assertEquals(List.of(), viewModel.getMentionDraft().getMentions());
    }

    @Test
    public void groupMentionMembersAndMentionEditMetadataUseRepositoryPaths() {
        viewModel.loadGroupMembers();
        assertEquals(2, viewModel.getGroupMembers().getValue().size());
        MentionDraft draft = MentionDraft.empty("Hi @Lan").withMention("Hi @Lan", "u-2", 3, 4);
        viewModel.editMessage("m-mention", draft);
        verify(messageRepository).editMessage(CONVERSATION_ID, "m-mention", "Hi @Lan",
                List.of(new MessageMention("u-2", 3, 4)), false);
    }

    @Test
    public void blankInputNeverReachesRepository() {
        viewModel.onInputChange("   ");
        viewModel.send();
        verify(messageRepository, never()).send(anyString(), any(), any(), anyString(), any());
    }

    @Test
    public void optimisticPendingRowRendersAsSending() {
        ChatMessage pending = message("cm-1", null, true, DeliveryStatus.SENDING, "cm-1");
        messagesFlow.onNext(List.of(pending));

        assertEquals(1, state().getMessages().size());
        assertEquals(DeliveryStatus.SENDING, state().getMessages().get(0).getStatus());
        assertEquals(1, state().getSending().size());
    }

    @Test
    public void messageCreatedDedupShowsOneSentRowNotDuplicate() {
        ChatMessage pending = message("cm-1", null, true, DeliveryStatus.SENDING, "cm-1");
        ChatMessage acked = message("m-9", 9L, true, DeliveryStatus.SENT, "cm-1");
        messagesFlow.onNext(List.of(pending));
        assertEquals(DeliveryStatus.SENDING, state().getMessages().get(0).getStatus());

        // Repository merged the ack: pending row replaced by the stored one.
        messagesFlow.onNext(List.of(acked));

        assertEquals(1, state().getMessages().size());
        assertEquals("m-9", state().getMessages().get(0).getId());
        assertEquals(DeliveryStatus.SENT, state().getMessages().get(0).getStatus());
        assertTrue(state().getSending().isEmpty());
    }

    @Test
    public void tappingFailedMessageRequeuesIt() {
        viewModel.retryFailed("cm-7");
        verify(messageRepository).retry("cm-7");
    }

    @Test
    public void peerTypingShowsThenExpiresAfterTtl() {
        typingFlow.onNext(new TypingEvent(CONVERSATION_ID, "u-other", "Lan"));
        assertTrue(state().isPeerTyping());
        timerScheduler.advanceTimeBy(ChatViewModel.PEER_TYPING_TTL_MS + 1, TimeUnit.MILLISECONDS);
        assertFalse(state().isPeerTyping());
    }

    @Test
    public void inactiveTypingEventClearsIndicatorImmediately() {
        typingFlow.onNext(new TypingEvent(CONVERSATION_ID, "u-other", "Lan"));
        assertTrue(state().isPeerTyping());

        typingFlow.onNext(new TypingEvent(CONVERSATION_ID, "u-other", null, false, null));

        assertFalse(state().isPeerTyping());
    }

    @Test
    public void oneGroupMemberStoppingDoesNotHideAnotherActiveTyper() {
        typingFlow.onNext(new TypingEvent(CONVERSATION_ID, "u-other", "Lan"));
        typingFlow.onNext(new TypingEvent(CONVERSATION_ID, "u-third", "Minh"));
        assertEquals(List.of("Lan", "Minh"), viewModel.typingNames());

        typingFlow.onNext(new TypingEvent(CONVERSATION_ID, "u-other", null, false, null));

        assertTrue(state().isPeerTyping());
        assertEquals(List.of("Minh"), viewModel.typingNames());
        timerScheduler.advanceTimeBy(ChatViewModel.PEER_TYPING_TTL_MS + 1, TimeUnit.MILLISECONDS);
        assertFalse(state().isPeerTyping());
        assertTrue(viewModel.typingNames().isEmpty());
    }

    @Test
    public void typingEventForAnotherConversationIsIgnored() {
        typingFlow.onNext(new TypingEvent("other-conv", "u-other", "Lan"));
        assertFalse(state().isPeerTyping());
    }

    @Test
    public void ownTypingEchoDoesNotLightIndicator() {
        typingFlow.onNext(new TypingEvent(CONVERSATION_ID, "me-1", "Me"));
        assertFalse(state().isPeerTyping());
    }

    @Test
    public void inputChangesThrottleTypingSendsToOnePerInterval() {
        viewModel.onInputChange("a");
        viewModel.onInputChange("ab");
        viewModel.onInputChange("abc");
        verify(session, times(1)).sendTyping(CONVERSATION_ID);
    }

    @Test
    public void draftInputIsRestoredFromSavedStateHandle() {
        ChatViewModel restored = newViewModel(new SavedStateHandle(Map.of(
                "conversationId", CONVERSATION_ID, "chat_input", "nháp tay")));
        assertEquals("nháp tay", restored.getUiState().getValue().getInput());
    }

    @Test
    public void incomingMessageWhileOpenMarksItRead() {
        messagesFlow.onNext(List.of(message("m-1", 9L, false)));
        verify(messageRepository, times(1)).sendRead(CONVERSATION_ID, 9L);
    }

    @Test
    public void incomingMessageWhileHostStoppedStaysUnreadUntilResumed() {
        viewModel.onHostStopped();
        Mockito.clearInvocations(messageRepository);

        messagesFlow.onNext(List.of(message("m-bg", 11L, false)));
        verify(messageRepository, never()).sendRead(CONVERSATION_ID, 11L);

        viewModel.onHostResumed();
        verify(messageRepository).resumeConversation(CONVERSATION_ID);
        verify(messageRepository).sendRead(CONVERSATION_ID, 11L);
    }

    @Test
    public void observesMappedMessageHistoryOnlyOnceForUiAndReadMarking() {
        verify(messageRepository, times(1)).messagesFlow(CONVERSATION_ID);
    }

    @Test
    public void ownMessageDoesNotTriggerReadCall() {
        messagesFlow.onNext(List.of(message("m-2", 10L, true)));
        verify(messageRepository, never()).sendRead(CONVERSATION_ID, 10L);
    }

    @Test
    public void selectedAttachmentIsPassedToTheDurableQueue() {
        viewModel.sendAttachments(List.of(uri));

        verify(messageRepository).queueAttachment(eq(CONVERSATION_ID), eq(uri),
                eq(null), eq(null), any(AttachmentSendTicket.class));
        assertTrue(state().getPendingAttachments().isEmpty());
    }

    @Test
    public void recordedVoiceDurationIsPassedThroughTheDurableQueue() {
        long durationMs = 3_200L;
        viewModel.sendAttachments(List.of(uri), durationMs);

        verify(messageRepository).queueAttachment(eq(CONVERSATION_ID), eq(uri),
                eq(durationMs), eq(null), any(AttachmentSendTicket.class));
    }

    @Test
    public void unidentifiedPickerFileIsPassedToTheQueue() {
        when(uri.getLastPathSegment()).thenReturn(null);
        viewModel.sendAttachments(List.of(uri));

        verify(messageRepository).queueAttachment(eq(CONVERSATION_ID), eq(uri),
                eq(null), eq(null), any(AttachmentSendTicket.class));
    }

    @Test
    public void preparingFileShowsPendingRowUntilAcceptance() {
        var staged = io.reactivex.rxjava3.subjects.CompletableSubject.create();
        when(messageRepository.queueAttachment(anyString(), any(), nullable(Long.class),
                nullable(String.class), any())).thenReturn(staged);

        viewModel.sendAttachments(List.of(uri));

        PendingAttachment row = state().getPendingAttachments().get(0);
        assertEquals(PendingAttachment.PendingState.UPLOADING, row.getState());
        assertEquals("pic.png", row.getDisplayName());
        verify(messageRepository, never()).send(anyString(), any(), any(), anyString(), any());
        staged.onComplete();
        assertTrue(state().getPendingAttachments().isEmpty());
    }

    @Test
    public void failedUploadMarksRowFailedAndNeverSends() {
        when(messageRepository.queueAttachment(anyString(), any(), nullable(Long.class),
                nullable(String.class), any()))
                .thenReturn(Completable.error(new java.io.IOException("unreadable fixture")));

        viewModel.sendAttachments(List.of(uri));

        assertEquals(PendingAttachment.PendingState.FAILED,
                state().getPendingAttachments().get(0).getState());
        verify(messageRepository, never()).send(anyString(), any(), any(), anyString(), any());
    }

    @Test
    public void oversizedAttachmentCannotRestageTheSameFileAndCanBeRemoved() {
        when(messageRepository.queueAttachment(anyString(), any(), nullable(Long.class),
                nullable(String.class), any()))
                .thenReturn(Completable.error(new EncryptedAttachmentStore.OversizeException()));

        viewModel.onInputChange("Keep this draft");
        viewModel.sendAttachments(List.of(uri));
        String localId = state().getPendingAttachments().get(0).getLocalId();
        viewModel.retryPendingAttachment(localId);

        verify(messageRepository, times(1)).queueAttachment(eq(CONVERSATION_ID), eq(uri),
                eq(null), eq(null), any(AttachmentSendTicket.class));
        PendingAttachment row = state().getPendingAttachments().get(0);
        assertEquals(localId, row.getLocalId());
        assertEquals(new ApiError.Unknown(AttachmentRepository.ERROR_TOO_LARGE), row.getError());
        viewModel.removePendingAttachment(localId);
        assertTrue(state().getPendingAttachments().isEmpty());
        assertEquals("Keep this draft", state().getInput());
    }

    @Test
    public void aTemporaryAttachmentFailureCanRetryTheSameFileWithItsOriginalReply() {
        when(messageRepository.queueAttachment(anyString(), any(), nullable(Long.class),
                nullable(String.class), any()))
                .thenReturn(Completable.error(new java.io.IOException("temporarily unreadable")))
                .thenReturn(Completable.complete());
        viewModel.setReplyTarget(message("m-5", 5L, false));
        viewModel.onInputChange("Keep this draft");
        Long durationMs = 3_200L;

        viewModel.sendAttachments(List.of(uri), durationMs);
        PendingAttachment row = state().getPendingAttachments().get(0);
        assertTrue(row.getError() instanceof ApiError.Network);
        viewModel.retryPendingAttachment(row.getLocalId());

        verify(messageRepository, times(2)).queueAttachment(eq(CONVERSATION_ID), eq(uri),
                eq(durationMs), eq("m-5"), any(AttachmentSendTicket.class));
        assertTrue(state().getPendingAttachments().isEmpty());
        assertEquals("Keep this draft", state().getInput());
    }

    @Test
    public void removeXDropsPendingRowAndCancelsUpload() {
        var staged = io.reactivex.rxjava3.subjects.CompletableSubject.create();
        when(messageRepository.queueAttachment(anyString(), any(), nullable(Long.class),
                nullable(String.class), any())).thenReturn(staged);
        viewModel.sendAttachments(List.of(uri));
        String localId = state().getPendingAttachments().get(0).getLocalId();

        viewModel.removePendingAttachment(localId);

        assertTrue(state().getPendingAttachments().isEmpty());
        assertFalse(staged.hasObservers());
        var ticket = org.mockito.ArgumentCaptor.forClass(AttachmentSendTicket.class);
        verify(messageRepository).cancelAttachmentStaging(ticket.capture());
        assertEquals(localId, ticket.getValue().id());
    }

    @Test
    public void cancelRefusalKeepsThePendingFileVisible() {
        var staged = io.reactivex.rxjava3.subjects.CompletableSubject.create();
        when(messageRepository.queueAttachment(anyString(), any(), nullable(Long.class),
                nullable(String.class), any())).thenReturn(staged);
        when(messageRepository.cancelAttachmentStaging(any())).thenReturn(Single.just(false));
        viewModel.sendAttachments(List.of(uri));
        String localId = state().getPendingAttachments().get(0).getLocalId();

        viewModel.removePendingAttachment(localId);

        assertTrue(staged.hasObservers());
        assertEquals(localId, state().getPendingAttachments().get(0).getLocalId());
    }

    @Test
    public void multiplePickedImagesUploadIntoSingleAlbumMessage() {
        Uri uri1 = Mockito.mock(Uri.class);
        Uri uri2 = Mockito.mock(Uri.class);
        when(uri1.getLastPathSegment()).thenReturn("a.jpg");
        when(uri2.getLastPathSegment()).thenReturn("b.png");
        when(attachmentRepository.describe(uri1)).thenReturn(Single.just(
                new LocalAttachment(uri1, "a.jpg", "image/jpeg", 100L, MessageDto.TYPE_IMAGE)));
        when(attachmentRepository.describe(uri2)).thenReturn(Single.just(
                new LocalAttachment(uri2, "b.png", "image/png", 200L, MessageDto.TYPE_IMAGE)));

        AttachmentDto att1 = new AttachmentDto("att-1", "a.jpg", "image/jpeg");
        AttachmentDto att2 = new AttachmentDto("att-2", "b.png", "image/png");
        when(attachmentRepository.upload(uri1))
                .thenReturn(Flowable.just(new AttachmentUploadEvent.Uploaded(att1)));
        when(attachmentRepository.upload(uri2))
                .thenReturn(Flowable.just(new AttachmentUploadEvent.Uploaded(att2)));

        viewModel.setReplyTarget(message("m-5", 5L, false));
        viewModel.sendAttachments(List.of(uri1, uri2));

        verify(messageRepository).send(
                eq(CONVERSATION_ID),
                isNull(),
                eq("m-5"),
                eq(MessageDto.TYPE_IMAGE),
                eq(List.of(att1, att2)));
        verify(messageRepository, never()).queueAttachment(
                anyString(), any(), nullable(Long.class), nullable(String.class), any());
        assertTrue(state().getPendingAttachments().isEmpty());
        assertNull(state().getReplyTarget());
    }

    @Test
    public void mixedAttachmentBatchFallsBackToIndividualDurableQueue() {
        Uri uri1 = Mockito.mock(Uri.class);
        Uri uri2 = Mockito.mock(Uri.class);
        when(attachmentRepository.describe(uri1)).thenReturn(Single.just(
                new LocalAttachment(uri1, "a.jpg", "image/jpeg", 100L, MessageDto.TYPE_IMAGE)));
        when(attachmentRepository.describe(uri2)).thenReturn(Single.just(
                new LocalAttachment(uri2, "clip.mp4", "video/mp4", 400L, MessageDto.TYPE_VIDEO)));

        viewModel.sendAttachments(List.of(uri1, uri2));

        verify(messageRepository).queueAttachment(eq(CONVERSATION_ID), eq(uri1),
                eq(null), eq(null), any(AttachmentSendTicket.class));
        verify(messageRepository).queueAttachment(eq(CONVERSATION_ID), eq(uri2),
                eq(null), eq(null), any(AttachmentSendTicket.class));
        verify(messageRepository, never()).send(anyString(), any(), any(), anyString(), any());
    }

    @Test
    public void queuedAlbumSendClearsPendingRowInsteadOfAllowingDuplicateRetry() {
        Uri uri1 = Mockito.mock(Uri.class);
        Uri uri2 = Mockito.mock(Uri.class);
        when(attachmentRepository.describe(uri1)).thenReturn(Single.just(
                new LocalAttachment(uri1, "a.jpg", "image/jpeg", 100L, MessageDto.TYPE_IMAGE)));
        when(attachmentRepository.describe(uri2)).thenReturn(Single.just(
                new LocalAttachment(uri2, "b.jpg", "image/jpeg", 200L, MessageDto.TYPE_IMAGE)));
        AttachmentDto att1 = new AttachmentDto("att-1", "a.jpg", "image/jpeg");
        AttachmentDto att2 = new AttachmentDto("att-2", "b.jpg", "image/jpeg");
        when(attachmentRepository.upload(uri1))
                .thenReturn(Flowable.just(new AttachmentUploadEvent.Uploaded(att1)));
        when(attachmentRepository.upload(uri2))
                .thenReturn(Flowable.just(new AttachmentUploadEvent.Uploaded(att2)));
        when(messageRepository.send(
                eq(CONVERSATION_ID), isNull(), isNull(), eq(MessageDto.TYPE_IMAGE), eq(List.of(att1, att2))))
                .thenReturn(Completable.error(new MessageRepository.QueuedForDeliveryException(
                        new java.io.IOException("offline"))));

        viewModel.sendAttachments(List.of(uri1, uri2));

        assertTrue(state().getPendingAttachments().isEmpty());
        assertTrue(state().getError() != null);
    }

    @Test
    public void replyDraftPassesReplyToIdIntoSendThenClears() {
        viewModel.setReplyTarget(message("m-5", 5L, false));
        assertEquals("m-5", state().getReplyTarget().getMessageId());
        viewModel.onInputChange("đồng ý");
        viewModel.send();

        verifySend(messageRepository, CONVERSATION_ID, "đồng ý", "m-5",
                MessageDto.TYPE_TEXT, List.of(), 1);
        assertNull(state().getReplyTarget());
    }

    @Test
    public void acknowledgedMessagesKeepTheirExistingActions() {
        for (DeliveryStatus status : List.of(DeliveryStatus.DELIVERED, DeliveryStatus.READ)) {
            ChatMessage target = message("acked-" + status, 8L, true, status, null);
            viewModel.setReplyTarget(target);
            assertEquals(target.getId(), state().getReplyTarget().getMessageId());
            assertTrue(viewModel.canEdit(target));
            assertTrue(viewModel.canDelete(target));
            viewModel.toggleReaction(target, "👍");
            verify(messageRepository).toggleReaction(target.getId(), CONVERSATION_ID, "👍");
            viewModel.togglePin(target);
            verify(messageRepository).pinMessage(CONVERSATION_ID, target.getId());
        }
    }

    @Test
    public void pendingMessagesCannotBecomeReplyTarget() {
        viewModel.setReplyTarget(message("cm-1", null, true, DeliveryStatus.SENDING, null));
        assertNull(state().getReplyTarget());
    }

    @Test
    public void cancelClearsReplyDraftWithoutSending() {
        viewModel.setReplyTarget(message("m-5", 5L, false));
        viewModel.clearReplyTarget();
        assertNull(state().getReplyTarget());
        verify(messageRepository, never()).send(anyString(), any(), any(), anyString(), any());
    }

    @Test
    public void togglePinPinsWhenUnpinnedAndUnpinsWhenPinned() {
        ChatMessage target = message("m-1", 1L, false);
        viewModel.togglePin(target);
        verify(messageRepository).pinMessage(CONVERSATION_ID, "m-1");

        pinsFlow.onNext(List.of(target));
        viewModel.togglePin(target);
        verify(messageRepository).unpinMessage(CONVERSATION_ID, "m-1");
    }

    @Test
    public void toggleReactionDelegatesEmojiToggleToRepository() {
        viewModel.toggleReaction(message("m-3", 3L, false), "👍");
        verify(messageRepository).toggleReaction("m-3", CONVERSATION_ID, "👍");
    }

    @Test
    public void pinFailuresSurfaceInUiErrorState() {
        interactionFlow.onNext(new ApiError.Unknown("PIN_LIMIT"));
        assertEquals(new ApiError.Unknown("PIN_LIMIT"), state().getError());
    }

    @Test
    public void jumpToMessageEmitsScrollTargetOnceLoaded() {
        when(messageRepository.loadUntilLoaded(CONVERSATION_ID, "m-old", MessageRepository.MAX_JUMP_PAGES))
                .thenReturn(Single.just(MessageJump.Found.INSTANCE));
        AtomicReference<ChatSingleLiveEvent.Event<String>> event = new AtomicReference<>();
        androidx.lifecycle.Observer<ChatSingleLiveEvent.Event<String>> observer = event::set;
        viewModel.getJumpTargets().observeForever(observer);

        viewModel.jumpToMessage("m-old");

        assertEquals("m-old", event.get().consume());
        viewModel.getJumpTargets().removeObserver(observer);
    }

    @Test
    public void jumpToMessageWithSeqDelegatesToTargetedLoader() {
        when(messageRepository.loadUntilLoaded(CONVERSATION_ID, "m-15", 15L, MessageRepository.MAX_JUMP_PAGES))
                .thenReturn(Single.just(MessageJump.Found.INSTANCE));
        AtomicReference<ChatSingleLiveEvent.Event<String>> event = new AtomicReference<>();
        androidx.lifecycle.Observer<ChatSingleLiveEvent.Event<String>> observer = event::set;
        viewModel.getJumpTargets().observeForever(observer);

        viewModel.jumpToMessage("m-15", 15L);

        assertEquals("m-15", event.get().consume());
        verify(messageRepository).loadUntilLoaded(CONVERSATION_ID, "m-15", 15L, MessageRepository.MAX_JUMP_PAGES);
        viewModel.getJumpTargets().removeObserver(observer);
    }

    @Test
    public void jumpToMessageReportsGoneTarget() {
        when(messageRepository.loadUntilLoaded(anyString(), anyString(), anyInt()))
                .thenReturn(Single.just(MessageJump.NotFound.INSTANCE));
        viewModel.jumpToMessage("m-gone");
        assertEquals(new ApiError.Unknown(ChatViewModel.ERROR_MESSAGE_GONE), state().getError());
    }

    @Test
    public void jumpToMessageSurfacesHistoryPageFailure() {
        when(messageRepository.loadUntilLoaded(anyString(), anyString(), anyInt()))
                .thenReturn(Single.just(new MessageJump.Failed(new ApiError.Network("down"))));
        viewModel.jumpToMessage("m-old");
        assertEquals(new ApiError.Network("down"), state().getError());
    }

    @Test
    public void citationOutcomesAreSeparateFromTimelineAndPreserveTheComposerDraft() {
        MessageJump missing = MessageJump.NotFound.INSTANCE;
        MessageJump failure = new MessageJump.Failed(new ApiError.Network("offline"));
        when(messageRepository.loadUntilLoaded(CONVERSATION_ID, "m-source", 15L,
                MessageRepository.MAX_JUMP_PAGES))
                .thenReturn(Single.just(missing), Single.just(failure),
                        Single.just(MessageJump.Found.INSTANCE));
        List<ChatViewModel.CitationJumpResult> results = new ArrayList<>();
        androidx.lifecycle.Observer<ChatSingleLiveEvent.Event<ChatViewModel.CitationJumpResult>>
                observer = event -> results.add(event.consume());
        viewModel.getCitationJumps().observeForever(observer);
        viewModel.onInputChange("A composer draft");
        ApiError originalError = state().getError();

        viewModel.jumpToCitation("m-source", 15L);
        viewModel.jumpToCitation("m-source", 15L);
        viewModel.jumpToCitation("m-source", 15L);

        assertEquals(List.of(
                new ChatViewModel.CitationJumpResult("m-source", 15L, missing),
                new ChatViewModel.CitationJumpResult("m-source", 15L, failure),
                new ChatViewModel.CitationJumpResult("m-source", 15L, MessageJump.Found.INSTANCE)),
                results);
        assertEquals(originalError, state().getError());
        assertEquals("A composer draft", state().getInput());
        assertEquals(Boolean.FALSE, viewModel.getJumpInFlight().getValue());
        verify(messageRepository, times(3)).loadUntilLoaded(
                CONVERSATION_ID, "m-source", 15L, MessageRepository.MAX_JUMP_PAGES);
        viewModel.getCitationJumps().removeObserver(observer);
    }

    @Test
    public void lateCitationResultDoesNotReplaceTheNewerSource() {
        SingleSubject<MessageJump> oldSource = SingleSubject.create();
        when(messageRepository.loadUntilLoaded(CONVERSATION_ID, "old", 3L,
                MessageRepository.MAX_JUMP_PAGES)).thenReturn(oldSource);
        when(messageRepository.loadUntilLoaded(CONVERSATION_ID, "new", 4L,
                MessageRepository.MAX_JUMP_PAGES))
                .thenReturn(Single.just(MessageJump.Found.INSTANCE));
        List<ChatViewModel.CitationJumpResult> results = new ArrayList<>();
        androidx.lifecycle.Observer<ChatSingleLiveEvent.Event<ChatViewModel.CitationJumpResult>>
                observer = event -> results.add(event.consume());
        viewModel.getCitationJumps().observeForever(observer);

        viewModel.jumpToCitation("old", 3L);
        assertEquals(Boolean.TRUE, viewModel.getJumpInFlight().getValue());
        viewModel.jumpToCitation("new", 4L);
        oldSource.onSuccess(MessageJump.NotFound.INSTANCE);

        assertEquals(List.of(new ChatViewModel.CitationJumpResult(
                "new", 4L, MessageJump.Found.INSTANCE)), results);
        assertEquals(Boolean.FALSE, viewModel.getJumpInFlight().getValue());
        viewModel.getCitationJumps().removeObserver(observer);
    }

    @Test
    public void lateTimelineJumpCannotReplaceANewerAskSource() {
        SingleSubject<MessageJump> timeline = SingleSubject.create();
        when(messageRepository.loadUntilLoaded(CONVERSATION_ID, "old-pin",
                MessageRepository.MAX_JUMP_PAGES)).thenReturn(timeline);
        when(messageRepository.loadUntilLoaded(CONVERSATION_ID, "source", 4L,
                MessageRepository.MAX_JUMP_PAGES))
                .thenReturn(Single.just(MessageJump.Found.INSTANCE));
        AtomicInteger timelineResults = new AtomicInteger();
        AtomicReference<ChatViewModel.CitationJumpResult> opened = new AtomicReference<>();
        androidx.lifecycle.Observer<ChatSingleLiveEvent.Event<String>> timelineObserver =
                event -> timelineResults.incrementAndGet();
        androidx.lifecycle.Observer<ChatSingleLiveEvent.Event<ChatViewModel.CitationJumpResult>>
                sourceObserver = event -> opened.set(event.consume());
        viewModel.getJumpTargets().observeForever(timelineObserver);
        viewModel.getCitationJumps().observeForever(sourceObserver);

        viewModel.jumpToMessage("old-pin");
        viewModel.jumpToCitation("source", 4L);
        timeline.onSuccess(MessageJump.Found.INSTANCE);

        assertEquals(0, timelineResults.get());
        assertEquals(new ChatViewModel.CitationJumpResult(
                "source", 4L, MessageJump.Found.INSTANCE), opened.get());
        viewModel.getJumpTargets().removeObserver(timelineObserver);
        viewModel.getCitationJumps().removeObserver(sourceObserver);
    }

    @Test
    public void canEditAllowsOnlyOwnLiveDeliveredTextMessages() {
        assertTrue(viewModel.canEdit(message("m-1", 1L, true)));
        assertFalse(viewModel.canEdit(message("m-2", 2L, false)));
        assertFalse(viewModel.canEdit(message("m-3", 3L, true, DeliveryStatus.SENDING, null)));
        assertFalse(viewModel.canEdit(changed(message("m-4", 4L, true), "TEXT", 1L)));
        assertFalse(viewModel.canEdit(changed(message("m-5", 5L, true), "IMAGE", null)));
    }

    @Test
    public void canDeleteAllowsOwnLiveMessagesOfAnyType() {
        assertTrue(viewModel.canDelete(message("m-1", 1L, true)));
        assertTrue(viewModel.canDelete(changed(message("m-2", 2L, true), "IMAGE", null)));
        assertFalse(viewModel.canDelete(message("m-3", 3L, false)));
        assertFalse(viewModel.canDelete(changed(message("m-4", 4L, true), "TEXT", 1L)));
    }

    @Test
    public void editMessageTrimsAndDelegates() {
        viewModel.editMessage("m-1", "  new text  ");
        verify(messageRepository).editMessage(CONVERSATION_ID, "m-1", "new text");
    }

    @Test
    public void editMessageWithBlankInputNeverCallsRepository() {
        viewModel.editMessage("m-1", "   ");
        verify(messageRepository, never()).editMessage(anyString(), anyString(), anyString());
    }

    @Test
    public void editFailureSurfacesInUiErrorState() {
        when(messageRepository.editMessage(anyString(), anyString(), anyString()))
                .thenReturn(Single.just(Result.failure(new ApiError.Unknown("MESSAGE_DELETED"))));
        viewModel.editMessage("m-1", "new");
        assertEquals(new ApiError.Unknown("MESSAGE_DELETED"), state().getError());
    }

    @Test
    public void editSuccessEmitsMessageEditedAndFailureDoesNot() {
        AtomicReference<ChatSingleLiveEvent.Event<ChatActionEvent>> event = new AtomicReference<>();
        AtomicInteger eventCount = new AtomicInteger();
        androidx.lifecycle.Observer<ChatSingleLiveEvent.Event<ChatActionEvent>> observer = value -> {
            event.set(value);
            eventCount.incrementAndGet();
        };
        viewModel.getActionEvents().observeForever(observer);
        viewModel.editMessage("m-1", "updated");
        assertEquals(new ChatActionEvent.MessageEdited("m-1"), event.get().consume());

        when(messageRepository.editMessage(anyString(), anyString(), anyString()))
                .thenReturn(Single.just(Result.failure(new ApiError.Unknown("NETWORK"))));
        viewModel.editMessage("m-1", "again");
        assertEquals(1, eventCount.get());
        viewModel.getActionEvents().removeObserver(observer);
    }

    @Test
    public void deleteMessageDelegatesAndSurfacesFailures() {
        viewModel.deleteMessage("m-1");
        verify(messageRepository).deleteMessage(CONVERSATION_ID, "m-1");
        when(messageRepository.deleteMessage(anyString(), anyString()))
                .thenReturn(Single.just(Result.failure(new ApiError.Unknown("NOT_MESSAGE_AUTHOR"))));
        viewModel.deleteMessage("m-2");
        assertEquals(new ApiError.Unknown("NOT_MESSAGE_AUTHOR"), state().getError());
    }

    @Test
    public void expiredRecallShowsLocalizedErrorAndRefreshesHistory() {
        when(messageRepository.deleteMessage(anyString(), anyString()))
                .thenReturn(Single.just(Result.failure(new ApiError.Unknown("RECALL_WINDOW_EXPIRED"))));

        viewModel.deleteMessage("m-expired");

        assertEquals(new ApiError.Unknown(ChatViewModel.ERROR_RECALL_WINDOW_EXPIRED), state().getError());
        verify(messageRepository).refreshHistory(CONVERSATION_ID);
    }

    @Test
    public void deleteForMePersistsLocallyWithoutCallingServer() {
        viewModel.deleteMessageForMe("m-expired");

        verify(messageRepository).hideMessageForMe("m-expired");
        verify(messageRepository, Mockito.never()).deleteMessage(anyString(), anyString());
    }

    @Test
    public void forwardResendsContentAsNewTextAndEmitsEvent() {
        messagesFlow.onNext(List.of(message("m-1", 1L, true)));
        AtomicReference<ChatSingleLiveEvent.Event<ChatActionEvent>> event = new AtomicReference<>();
        androidx.lifecycle.Observer<ChatSingleLiveEvent.Event<ChatActionEvent>> observer = event::set;
        viewModel.getActionEvents().observeForever(observer);

        viewModel.forwardMessage("m-1", TARGET_CONVERSATION_ID);

        assertEquals(new ChatActionEvent.MessageForwarded(TARGET_CONVERSATION_ID), event.get().consume());
        verifySend(messageRepository, TARGET_CONVERSATION_ID, "hello m-1", null,
                MessageDto.TYPE_TEXT, List.of(), 1);
        viewModel.getActionEvents().removeObserver(observer);
    }

    @Test
    public void forwardSkipsDeletedPendingAndEmptyMediaMessages() {
        messagesFlow.onNext(List.of(
                changed(message("m-del", 1L, true), MessageDto.TYPE_TEXT, 1L),
                message("cm-1", null, true, DeliveryStatus.SENDING, "cm-1"),
                changed(message("m-image", 2L, true), MessageDto.TYPE_IMAGE, null),
                changed(message("m-audio", 3L, true), MessageDto.TYPE_AUDIO, null),
                changed(message("m-video", 4L, true), MessageDto.TYPE_VIDEO, null),
                changed(message("m-file", 5L, true), MessageDto.TYPE_FILE, null)));
        viewModel.forwardMessage("m-del", TARGET_CONVERSATION_ID);
        viewModel.forwardMessage("cm-1", TARGET_CONVERSATION_ID);
        viewModel.forwardMessage("m-image", TARGET_CONVERSATION_ID);
        viewModel.forwardMessage("m-audio", TARGET_CONVERSATION_ID);
        viewModel.forwardMessage("m-video", TARGET_CONVERSATION_ID);
        viewModel.forwardMessage("m-file", TARGET_CONVERSATION_ID);
        viewModel.forwardMessage("m-not-loaded", TARGET_CONVERSATION_ID);
        verify(messageRepository, never()).send(anyString(), any(), any(), anyString(), any());
        verify(attachmentRepository, never()).copyAttachmentForForward(anyString());
    }

    @Test
    public void forwardClonesAndSendsMediaMessages() {
        AttachmentDto sourceAtt = new AttachmentDto("att-src", "clip.mp4", "video/mp4", 2048L);
        AttachmentDto clonedAtt = new AttachmentDto("att-copy", "clip.mp4", "video/mp4", 2048L);
        ChatMessage videoMsg = new ChatMessage(
                "m-vid", CONVERSATION_ID, 2L, "me-1", "Me",
                MessageDto.TYPE_VIDEO, "watch this", null, null, null,
                1_700_000_000_000L, null, DeliveryStatus.SENT, true,
                List.of(sourceAtt), List.of(), null, null);
        when(attachmentRepository.copyAttachmentForForward("att-src"))
                .thenReturn(Single.just(new Result.Success<>(clonedAtt)));
        messagesFlow.onNext(List.of(videoMsg));
        AtomicReference<ChatSingleLiveEvent.Event<ChatActionEvent>> event = new AtomicReference<>();
        androidx.lifecycle.Observer<ChatSingleLiveEvent.Event<ChatActionEvent>> observer = event::set;
        viewModel.getActionEvents().observeForever(observer);

        viewModel.forwardMessage("m-vid", TARGET_CONVERSATION_ID);

        verify(attachmentRepository).copyAttachmentForForward("att-src");
        verifySend(messageRepository, TARGET_CONVERSATION_ID, "watch this", null,
                MessageDto.TYPE_VIDEO, List.of(clonedAtt), 1);
        assertEquals(new ChatActionEvent.MessageForwarded(TARGET_CONVERSATION_ID),
                event.get().consume());
        viewModel.getActionEvents().removeObserver(observer);
    }

    @Test
    public void forwardSkipsEncryptedMediaMessages() {
        AttachmentDto sourceAtt = new AttachmentDto("att-enc", "secret.bin", "application/octet-stream", 512L);
        ChatMessage encryptedMedia = new ChatMessage(
                "m-e2ee", CONVERSATION_ID, 3L, "me-1", "Me",
                MessageDto.TYPE_IMAGE, null, null, null, null,
                1_700_000_000_000L, null, DeliveryStatus.SENT, true,
                List.of(sourceAtt), List.of(), null, null,
                List.of(), false, true, false, false);
        messagesFlow.onNext(List.of(encryptedMedia));

        viewModel.forwardMessage("m-e2ee", TARGET_CONVERSATION_ID);

        verify(attachmentRepository, never()).copyAttachmentForForward(anyString());
        verify(messageRepository, never()).send(anyString(), any(), any(), anyString(), any());
    }

    @Test
    public void uploadProgressFlowUpdatesPendingAttachmentProgress() {
        PublishProcessor<MessageRepository.UploadProgress> progressFlow = PublishProcessor.create();
        when(messageRepository.uploadProgressFlow()).thenReturn(progressFlow);
        CompletableSubject staged = CompletableSubject.create();
        when(messageRepository.queueAttachment(anyString(), any(), nullable(Long.class),
                nullable(String.class), any())).thenReturn(staged);

        ChatViewModel vm = newViewModel(new SavedStateHandle(Map.of("conversationId", CONVERSATION_ID)));
        vm.sendAttachments(List.of(uri));
        String localId = vm.getUiState().getValue().getPendingAttachments().get(0).getLocalId();

        progressFlow.onNext(new MessageRepository.UploadProgress(localId, 0.64f));

        assertEquals(0.64f, vm.getUiState().getValue().getPendingAttachments().get(0).getProgress(), 0.001f);
        staged.onComplete();
    }

    @Test
    public void debounceNeverFlashesAnEmptyResultBeforeTheRequest() {
        viewModel.search("hi");
        assertTrue(searchState().isLoading());
        timerScheduler.advanceTimeBy(ChatViewModel.SEARCH_DEBOUNCE_MS - 1, TimeUnit.MILLISECONDS);
        assertTrue(searchState().isLoading());
        viewModel.search("new query");
        assertTrue(searchState().isLoading());
        timerScheduler.advanceTimeBy(ChatViewModel.SEARCH_DEBOUNCE_MS, TimeUnit.MILLISECONDS);
        assertFalse(searchState().isLoading());
        assertTrue(searchState().getResults().isEmpty());
        assertEquals("new query", searchState().getQuery());
    }

    @Test
    public void searchDebouncesKeystrokesAndQueriesFinalTermAfter300Ms() {
        viewModel.search("h");
        viewModel.search("hi");
        timerScheduler.advanceTimeBy(ChatViewModel.SEARCH_DEBOUNCE_MS - 1, TimeUnit.MILLISECONDS);
        verify(messageRepository, never()).searchMessages(
                anyString(), anyString(), nullable(Long.class), anyInt());

        timerScheduler.advanceTimeBy(1, TimeUnit.MILLISECONDS);

        verify(messageRepository).searchMessages(
                CONVERSATION_ID, "hi", null, ChatViewModel.SEARCH_PAGE_SIZE);
    }

    @Test
    public void searchBelowTwoCharactersClearsResultsWithoutCall() {
        when(messageRepository.searchMessages(anyString(), anyString(), nullable(Long.class), anyInt()))
                .thenReturn(Single.just(new Result.Success<>(
                        new MessageSearchResult(List.of(), false, null))));
        viewModel.search("hello");
        timerScheduler.advanceTimeBy(ChatViewModel.SEARCH_DEBOUNCE_MS + 1, TimeUnit.MILLISECONDS);
        viewModel.search("h");
        timerScheduler.advanceTimeBy(ChatViewModel.SEARCH_DEBOUNCE_MS + 1, TimeUnit.MILLISECONDS);

        assertEquals("h", searchState().getQuery());
        assertTrue(searchState().getResults().isEmpty());
        assertFalse(searchState().isLoading());
        verify(messageRepository, times(1)).searchMessages(
                anyString(), anyString(), nullable(Long.class), anyInt());
    }

    @Test
    public void searchExposesResultsAndPagesWithServerCursor() {
        List<ChatMessage> first = List.of(message("m-9", 9L, true), message("m-8", 8L, false));
        List<ChatMessage> second = List.of(message("m-7", 7L, true));
        when(messageRepository.searchMessages(CONVERSATION_ID, "hi", null,
                ChatViewModel.SEARCH_PAGE_SIZE))
                .thenReturn(Single.just(new Result.Success<>(
                        new MessageSearchResult(first, true, 8L))));
        when(messageRepository.searchMessages(CONVERSATION_ID, "hi", 8L,
                ChatViewModel.SEARCH_PAGE_SIZE))
                .thenReturn(Single.just(new Result.Success<>(
                        new MessageSearchResult(second, false, null))));

        viewModel.search("hi");
        timerScheduler.advanceTimeBy(ChatViewModel.SEARCH_DEBOUNCE_MS + 1, TimeUnit.MILLISECONDS);
        assertEquals(List.of("m-9", "m-8"), ids(searchState().getResults()));
        assertTrue(searchState().getHasMore());

        viewModel.loadMoreSearch();

        assertEquals(List.of("m-9", "m-8", "m-7"), ids(searchState().getResults()));
        assertFalse(searchState().getHasMore());
    }

    private static List<String> ids(List<ChatMessage> messages) {
        List<String> ids = new ArrayList<>();
        for (ChatMessage message : messages) {
            ids.add(message.getId());
        }
        return ids;
    }

    @Test
    public void clearSearchDropsQueryAndResults() {
        when(messageRepository.searchMessages(anyString(), anyString(), nullable(Long.class), anyInt()))
                .thenReturn(Single.just(new Result.Success<>(new MessageSearchResult(
                        List.of(message("m-1", 1L, true)), false, null))));
        viewModel.search("hi");
        timerScheduler.advanceTimeBy(ChatViewModel.SEARCH_DEBOUNCE_MS + 1, TimeUnit.MILLISECONDS);
        assertFalse(searchState().getResults().isEmpty());

        viewModel.clearSearch();

        assertEquals(new ChatSearchState(), searchState());
    }

    @Test
    public void searchFailureSurfacesOnSearchStateOnly() {
        when(messageRepository.searchMessages(anyString(), anyString(), nullable(Long.class), anyInt()))
                .thenReturn(Single.just(Result.failure(new ApiError.Network("down"))));
        viewModel.search("hi");
        timerScheduler.advanceTimeBy(ChatViewModel.SEARCH_DEBOUNCE_MS + 1, TimeUnit.MILLISECONDS);

        assertEquals(new ApiError.Network("down"), searchState().getError());
        assertFalse(searchState().isLoading());
        assertNull(state().getError());
    }

    @Test
    public void searchSetsLoadingWhileFirstPageIsInFlight() {
        when(messageRepository.searchMessages(anyString(), anyString(), nullable(Long.class), anyInt()))
                .thenReturn(Single.never());
        viewModel.search("hi");
        timerScheduler.advanceTimeBy(ChatViewModel.SEARCH_DEBOUNCE_MS + 1, TimeUnit.MILLISECONDS);

        assertTrue(searchState().isLoading());
        assertTrue(searchState().getResults().isEmpty());
        assertNull(searchState().getError());
    }

    @Test
    public void reloadInitialHistoryRetriesRefreshWhenMessagesAreEmpty() {
        when(messageRepository.refreshHistory(CONVERSATION_ID, null))
                .thenReturn(Single.just(Result.failure(new ApiError.Network("down"))));
        ChatViewModel failedVm = newViewModel(new SavedStateHandle(Map.of("conversationId", CONVERSATION_ID)));
        assertEquals(new ApiError.Network("down"), failedVm.getUiState().getValue().getError());

        Mockito.clearInvocations(messageRepository);
        when(messageRepository.refreshHistory(CONVERSATION_ID, null))
                .thenReturn(Single.just(new Result.Success<>(new MessagePageDto())));
        failedVm.reloadInitialHistory();

        assertNull(failedVm.getUiState().getValue().getError());
        assertFalse(failedVm.getUiState().getValue().isLoading());
        verify(messageRepository, times(1)).refreshHistory(CONVERSATION_ID, null);
    }

    @Test
    public void reloadInitialHistoryIsNoOpWhenCachedMessagesExist() {
        messagesFlow.onNext(List.of(message("m-1", 1L, true)));
        when(messageRepository.refreshHistory(CONVERSATION_ID, null))
                .thenReturn(Single.just(Result.failure(new ApiError.Network("down"))));
        ChatViewModel failedVm = newViewModel(new SavedStateHandle(Map.of("conversationId", CONVERSATION_ID)));
        assertFalse(failedVm.getUiState().getValue().getMessages().isEmpty());

        Mockito.clearInvocations(messageRepository);
        failedVm.reloadInitialHistory();

        verify(messageRepository, never()).refreshHistory(CONVERSATION_ID, null);
    }

    @Test
    public void reloadInitialHistoryIgnoresConcurrentRetries() {
        Mockito.clearInvocations(messageRepository);
        when(messageRepository.refreshHistory(CONVERSATION_ID, null)).thenReturn(Single.never());
        viewModel.reloadInitialHistory();
        viewModel.reloadInitialHistory();

        verify(messageRepository, times(1)).refreshHistory(CONVERSATION_ID, null);
    }

    @Test
    public void initialHistoryRetryabilityTreatsMembershipErrorsAsTerminal() {
        assertFalse(ChatViewModel.isInitialHistoryErrorRetryable(
                new ApiError.Unknown(com.nexachat.data.repository.MessageRepository.ERROR_NOT_MEMBER)));
        assertFalse(ChatViewModel.isInitialHistoryErrorRetryable(
                new ApiError.Unknown(com.nexachat.data.repository.MessageRepository.ERROR_CONVERSATION_NOT_FOUND)));
        assertFalse(ChatViewModel.isInitialHistoryErrorRetryable(ApiError.InvalidCredentials.INSTANCE));
        assertTrue(ChatViewModel.isInitialHistoryErrorRetryable(new ApiError.Network("down")));
    }

    @Test
    public void initialHistoryInlineRetryKeepsItsKindAndReloadsTheTopPage() {
        when(messageRepository.refreshHistory(CONVERSATION_ID, null))
                .thenReturn(Single.just(Result.failure(new ApiError.Network("down"))),
                        Single.just(new Result.Success<>(new MessagePageDto())));
        messagesFlow.onNext(List.of(message("m-1", 1L, true)));
        Mockito.clearInvocations(messageRepository);
        ChatViewModel failedVm = newViewModel(
                new SavedStateHandle(Map.of("conversationId", CONVERSATION_ID)));

        assertEquals(ChatViewModel.ErrorOperation.INITIAL_HISTORY,
                failedVm.getUiState().getValue().getChatError().getOperation());
        assertTrue(failedVm.getUiState().getValue().getChatError().canRetry());

        failedVm.retryChatError();

        verify(messageRepository, times(2)).refreshHistory(CONVERSATION_ID, null);
        assertNull(failedVm.getUiState().getValue().getError());
    }

    @Test
    public void reconnectRetriesFailedInitialHistoryOnceWithCachedMessagesVisible() {
        isOpenFlow.onNext(false);
        messagesFlow.onNext(List.of(message("cached", 1L, true)));
        when(messageRepository.refreshHistory(CONVERSATION_ID, null))
                .thenReturn(Single.just(Result.failure(new ApiError.Network("down"))),
                        Single.just(new Result.Success<>(new MessagePageDto())));
        Mockito.clearInvocations(messageRepository);
        ChatViewModel failedVm = newViewModel(
                new SavedStateHandle(Map.of("conversationId", CONVERSATION_ID)));
        assertEquals(ChatViewModel.ErrorOperation.INITIAL_HISTORY,
                failedVm.getUiState().getValue().getChatError().getOperation());

        restReachabilityFlow.onNext(true);
        isOpenFlow.onNext(true);

        verify(messageRepository, times(2)).refreshHistory(CONVERSATION_ID, null);
        assertTrue(failedVm.getUiState().getValue().isConnected());
        assertNull(failedVm.getUiState().getValue().getError());
    }

    @Test
    public void olderPageInlineRetryReusesTheFailedSequenceWhenMessagesChange() {
        isOpenFlow.onNext(false);
        messagesFlow.onNext(List.of(message("m-8", 8L, true)));
        when(messageRepository.refreshHistory(CONVERSATION_ID, 8L))
                .thenReturn(Single.just(Result.failure(new ApiError.Network("down"))),
                        Single.just(new Result.Success<>(new MessagePageDto())));

        viewModel.loadOlder();
        restReachabilityFlow.onNext(true);

        assertEquals(ChatViewModel.ErrorOperation.OLDER_PAGE,
                state().getChatError().getOperation());
        assertEquals(Long.valueOf(8L), state().getChatError().getOldestSequence());
        assertTrue(state().canRetryError());
        messagesFlow.onNext(List.of(message("m-10", 10L, true)));
        viewModel.retryChatError();

        verify(messageRepository, times(2)).refreshHistory(CONVERSATION_ID, 8L);
        assertNull(state().getError());
    }

    @Test
    public void failedMessageRetryReplacesOtherErrorAndKeepsItsClientId() {
        ApiError priorError = new ApiError.Unknown("PIN_LIMIT");
        interactionFlow.onNext(priorError);
        messagesFlow.onNext(List.of(message("m-7", 7L, true, DeliveryStatus.FAILED, "cm-7")));
        when(messageRepository.retry("cm-7"))
                .thenReturn(Completable.error(new IllegalStateException("offline")),
                        Completable.complete());

        viewModel.retryFailed("cm-7");

        assertEquals(ChatViewModel.ErrorOperation.SEND, state().getChatError().getOperation());
        assertEquals("cm-7", state().getChatError().getClientMessageId());
        assertTrue(state().getChatError().canRetry());
        assertTrue(state().canRetryError());

        viewModel.retryChatError();

        verify(messageRepository, times(2)).retry("cm-7");
        assertNull(state().getError());
        assertNull(state().getChatError());
    }

    @Test
    public void sendValidationNoticeIsScopedAndClearsWithTheMatchingAcknowledgement() {
        String clientId = "cm-7";
        var failure = new MessageRepository.SendValidationFailure(CONVERSATION_ID, clientId);
        sendValidationFailures.onNext(new MessageRepository.SendValidationFailure(
                TARGET_CONVERSATION_ID, clientId));
        assertNull(state().getChatError());

        ChatMessage failed = message("failed", null, true, DeliveryStatus.FAILED, clientId);
        messagesFlow.onNext(List.of(failed));
        sendValidationFailures.onNext(failure);
        assertEquals(clientId, state().getChatError().getClientMessageId());
        assertTrue(state().canRetryError());

        messagesFlow.onNext(List.of(failed, message("other", 8L, true, DeliveryStatus.SENT, "cm-8")));
        assertEquals(clientId, state().getChatError().getClientMessageId());
        messagesFlow.onNext(List.of(message("sent", 7L, true, DeliveryStatus.SENT, clientId)));
        assertNull(state().getChatError());
        sendValidationFailures.onNext(failure);
        assertNull(state().getChatError());
    }

    @Test
    public void repeatValidationFailureDuringRetrySurvivesDispatchCompletion() {
        String clientId = "cm-7";
        var failure = new MessageRepository.SendValidationFailure(CONVERSATION_ID, clientId);
        messagesFlow.onNext(List.of(message("failed", null, true, DeliveryStatus.FAILED, clientId)));
        sendValidationFailures.onNext(failure);
        when(messageRepository.retry(clientId)).thenReturn(
                Completable.fromAction(() -> sendValidationFailures.onNext(failure)));

        viewModel.retryFailed(clientId);

        assertEquals(clientId, state().getChatError().getClientMessageId());
        assertTrue(state().canRetryError());
    }

    @Test
    public void failedMessageRetryIsHiddenWhenItsMessageIsNoLongerFailed() {
        messagesFlow.onNext(List.of(message("m-7", 7L, true, DeliveryStatus.SENT, "cm-7")));
        when(messageRepository.retry("cm-7"))
                .thenReturn(Completable.error(new IllegalStateException("offline")));

        viewModel.retryFailed("cm-7");

        assertEquals("cm-7", state().getChatError().getClientMessageId());
        assertFalse(state().canRetryError());
        Mockito.clearInvocations(messageRepository);

        viewModel.retryChatError();

        verify(messageRepository, never()).retry(anyString());
    }

    @Test
    public void sendFailureWithoutMessageIdDoesNotOfferUnsafeInlineRetry() {
        when(messageRepository.send(anyString(), any(), any(), anyString(), any()))
                .thenReturn(Completable.error(new IllegalStateException("offline")));
        viewModel.onInputChange("hello");

        viewModel.send();

        assertEquals(ChatViewModel.ErrorOperation.SEND, state().getChatError().getOperation());
        assertNull(state().getChatError().getClientMessageId());
        assertFalse(state().getChatError().canRetry());
        assertFalse(state().canRetryError());
    }

    @Test
    public void sendKeepsThePersistedDraftUntilTheSendCompletes() {
        ComposerDraftRepository drafts = Mockito.mock(ComposerDraftRepository.class);
        when(drafts.load(anyString())).thenReturn(Maybe.empty());
        when(drafts.save(anyString(), any())).thenReturn(Completable.complete());
        when(drafts.clear(anyString())).thenReturn(Completable.complete());
        CompletableSubject sendResult = CompletableSubject.create();
        when(messageRepository.send(anyString(), any(), any(), anyString(), any()))
                .thenReturn(sendResult);
        ChatViewModel vm = new ChatViewModel(
                new SavedStateHandle(Map.of("conversationId", CONVERSATION_ID)),
                messageRepository, conversationRepository, attachmentRepository,
                session, tokenStore, null, null, null, null, null, drafts);
        viewModelStore.put("chat-" + (++viewModelCount), vm);

        vm.onInputChange("durable text");
        vm.send();

        verify(drafts).save(eq(CONVERSATION_ID),
                ArgumentMatchers.argThat(d -> "durable text".equals(d.getContent())));
        Mockito.verify(drafts, Mockito.never()).clear(CONVERSATION_ID);

        sendResult.onComplete();

        verify(drafts).clear(CONVERSATION_ID);
    }

    @Test
    public void queuedTextSendClearsThePersistedDraftAfterOutboxPersists() {
        ComposerDraftRepository drafts = Mockito.mock(ComposerDraftRepository.class);
        when(drafts.load(anyString())).thenReturn(Maybe.empty());
        List<String> order = Collections.synchronizedList(new ArrayList<>());
        when(drafts.save(anyString(), any())).thenAnswer(invocation ->
                Completable.fromAction(() -> order.add("save")));
        when(drafts.clear(anyString())).thenAnswer(invocation ->
                Completable.fromAction(() -> order.add("clear")));
        when(messageRepository.send(anyString(), any(), any(), anyString(), any()))
                .thenReturn(Completable.error(new MessageRepository.QueuedForDeliveryException(
                        new java.io.IOException("offline"))));
        ChatViewModel vm = new ChatViewModel(
                new SavedStateHandle(Map.of("conversationId", CONVERSATION_ID)),
                messageRepository, conversationRepository, attachmentRepository,
                session, tokenStore, null, null, null, null, null, drafts);
        viewModelStore.put("chat-" + (++viewModelCount), vm);

        vm.onInputChange("see you at 8");
        vm.send();

        verify(drafts).clear(CONVERSATION_ID);
        assertEquals("", vm.getUiState().getValue().getInput());
        assertEquals(ChatViewModel.ErrorOperation.SEND,
                vm.getUiState().getValue().getChatError().getOperation());
        assertTrue("draft was flushed before the queued clear", order.contains("save"));
        assertEquals("clear must run after the send-time save", "clear", order.get(order.size() - 1));
    }

    @Test
    public void queuedSendDoesNotClearPersistedDraftWhenUserTypedNewText() {
        ComposerDraftRepository drafts = Mockito.mock(ComposerDraftRepository.class);
        when(drafts.load(anyString())).thenReturn(Maybe.empty());
        when(drafts.save(anyString(), any())).thenReturn(Completable.complete());
        when(drafts.clear(anyString())).thenReturn(Completable.complete());
        CompletableSubject sendGate = CompletableSubject.create();
        when(messageRepository.send(anyString(), eq("first message"), any(), anyString(), any()))
                .thenReturn(sendGate);
        ChatViewModel vm = new ChatViewModel(
                new SavedStateHandle(Map.of("conversationId", CONVERSATION_ID)),
                messageRepository, conversationRepository, attachmentRepository,
                session, tokenStore, null, null, null, null, null, drafts);
        viewModelStore.put("chat-" + (++viewModelCount), vm);

        vm.onComposerDraftChange(MentionDraft.empty("first message"));
        vm.send();
        vm.onComposerDraftChange(MentionDraft.empty("next draft"));
        sendGate.onError(new MessageRepository.QueuedForDeliveryException(
                new java.io.IOException("offline")));

        verify(drafts, never()).clear(CONVERSATION_ID);
        assertEquals("next draft", vm.getUiState().getValue().getInput());
    }

    @Test
    public void refusedSendRestoresTheComposerText() {
        when(messageRepository.send(anyString(), any(), any(), anyString(), any()))
                .thenReturn(Completable.error(new IllegalStateException("offline")));
        viewModel.onInputChange("keep me");

        viewModel.send();

        assertEquals("keep me", state().getInput());
        assertEquals(ChatViewModel.ErrorOperation.SEND, state().getChatError().getOperation());
    }

    @Test
    public void otherErrorKindCannotBeRetried() {
        interactionFlow.onNext(new ApiError.Unknown("PIN_LIMIT"));

        assertEquals(ChatViewModel.ErrorOperation.OTHER, state().getChatError().getOperation());
        assertFalse(state().getChatError().canRetry());
        assertFalse(state().canRetryError());
        Mockito.clearInvocations(messageRepository);

        viewModel.retryChatError();

        verify(messageRepository, never()).retry(anyString());
        verify(messageRepository, never()).refreshHistory(anyString(), nullable(Long.class));
    }

    @Test
    public void processRecreationDoesNotRestoreRetryTarget() {
        SavedStateHandle handle = new SavedStateHandle(Map.of("conversationId", CONVERSATION_ID));
        when(messageRepository.retry("cm-process"))
                .thenReturn(Completable.error(new IllegalStateException("offline")));
        ChatViewModel failedVm = newViewModel(handle);
        failedVm.retryFailed("cm-process");

        assertEquals(ChatViewModel.ErrorOperation.SEND,
                failedVm.getUiState().getValue().getChatError().getOperation());

        ChatViewModel recreated = newViewModel(handle);

        assertNull(recreated.getUiState().getValue().getError());
        assertNull(recreated.getUiState().getValue().getChatError());
    }

    @Test
    public void peerPresenceComesFromDirectConversationSummary() {
        PeerPresence presence = new PeerPresence(true, 1_700_000_000_000L);
        conversationFlow.onNext(Optional.of(summary("DIRECT", null, null, presence)));
        assertEquals(true, state().getPeerPresence().isOnline());
    }

    @Test
    public void directPeerIdIsExposedBeforeFirstMessage() {
        conversationFlow.onNext(Optional.of(summary("DIRECT", null, "u-peer", null)));
        assertTrue(messagesFlow.getValue().isEmpty());
        assertEquals("u-peer", state().getOtherUserId());
    }

    @Test
    public void blockConfirmationRunsOnlyAfterTheServerConfirms() {
        SafetyRepository safety = Mockito.mock(SafetyRepository.class);
        CompletableSubject blockResult = CompletableSubject.create();
        when(safety.blockUser("u-peer")).thenReturn(blockResult);
        when(safety.blockStatus("u-peer")).thenReturn(Single.just(false));
        when(safety.starredIds(anyString())).thenReturn(Flowable.<Set<String>>empty());
        ComposerDraftRepository drafts = Mockito.mock(ComposerDraftRepository.class);
        when(drafts.load(anyString())).thenReturn(Maybe.empty());
        when(drafts.save(anyString(), any())).thenReturn(Completable.complete());
        when(drafts.clear(anyString())).thenReturn(Completable.complete());
        ChatViewModel vm = new ChatViewModel(
                new SavedStateHandle(Map.of("conversationId", CONVERSATION_ID)),
                messageRepository, conversationRepository, attachmentRepository,
                session, tokenStore, null, null, null, safety, null, drafts);
        viewModelStore.put("chat-" + (++viewModelCount), vm);
        conversationFlow.onNext(Optional.of(summary("DIRECT", null, "u-peer", null)));

        AtomicInteger confirmed = new AtomicInteger();
        vm.blockPeer(confirmed::incrementAndGet);
        assertEquals("no confirmation before the server answers", 0, confirmed.get());

        blockResult.onComplete();
        assertEquals("confirmation once the block committed", 1, confirmed.get());
    }

    // --- A4: chat-open redundant HTTP (translate prefs cache + block probe dedupe) ----

    @Test
    public void warmTranslatePrefsCacheHitSkipsRestAndStillAutoTranslates() {
        TranslationRepository repository = Mockito.mock(TranslationRepository.class);
        when(repository.cachedTranslatePrefs(CONVERSATION_ID)).thenReturn(
                new TranslationRepository.CachedTranslatePrefs(true, "vi", true));
        when(repository.sweepExpired(anyLong())).thenReturn(Completable.complete());
        when(repository.cachedTranslations(any(), anyString())).thenReturn(Single.just(List.of()));
        when(repository.translateBatch(eq(CONVERSATION_ID), any(), eq("vi")))
                .thenReturn(Single.just(new Result.Success<>(
                        new com.nexachat.core.network.dto.TranslateBatchResponse(List.of()))));
        ChatViewModel vm = newTranslationViewModel(repository);
        messagesFlow.onNext(List.of(message("m-1", 1L, false)));

        vm.loadTranslatePrefs();

        verify(repository, never()).getPrefs(anyString());
        ChatViewModel.TranslatePrefsState prefs = vm.getTranslatePrefsState().getValue();
        assertTrue(prefs.getAutoTranslate());
        assertEquals("vi", prefs.getTargetLang());
        assertFalse(prefs.isLoading());
        // Auto-translate still runs immediately from the cached preference.
        verify(repository).translateBatch(eq(CONVERSATION_ID), any(), eq("vi"));
    }

    @Test
    public void staleTranslatePrefsCacheHitAppliesImmediatelyAndRefreshesInBackground() {
        TranslationRepository repository = Mockito.mock(TranslationRepository.class);
        when(repository.cachedTranslatePrefs(CONVERSATION_ID)).thenReturn(
                new TranslationRepository.CachedTranslatePrefs(false, "en", false));
        SingleSubject<Result<com.nexachat.core.network.dto.TranslatePrefsDto>> refresh =
                SingleSubject.create();
        when(repository.getPrefs(CONVERSATION_ID)).thenReturn(refresh);
        when(repository.sweepExpired(anyLong())).thenReturn(Completable.complete());
        when(repository.cachedTranslations(any(), anyString())).thenReturn(Single.just(List.of()));
        ChatViewModel vm = newTranslationViewModel(repository);

        vm.loadTranslatePrefs();

        ChatViewModel.TranslatePrefsState cached = vm.getTranslatePrefsState().getValue();
        assertFalse(cached.getAutoTranslate());
        assertEquals("en", cached.getTargetLang());
        assertFalse("cached values stay usable while the refresh is in flight", cached.isLoading());
        verify(repository, times(1)).getPrefs(CONVERSATION_ID);
        // A second open while the refresh is in flight must not start a duplicate REST call.
        vm.loadTranslatePrefs();
        verify(repository, times(1)).getPrefs(CONVERSATION_ID);

        com.nexachat.core.network.dto.TranslatePrefsDto fresh =
                Mockito.mock(com.nexachat.core.network.dto.TranslatePrefsDto.class);
        when(fresh.isAutoTranslate()).thenReturn(true);
        when(fresh.getTargetLang()).thenReturn("vi");
        refresh.onSuccess(new Result.Success<>(fresh));

        ChatViewModel.TranslatePrefsState updated = vm.getTranslatePrefsState().getValue();
        assertTrue(updated.getAutoTranslate());
        assertEquals("vi", updated.getTargetLang());
        verify(repository).rememberTranslatePrefs(CONVERSATION_ID, true, "vi");
    }

    @Test
    public void missingTranslatePrefsFetchesOnceAndRemembersTheResult() {
        TranslationRepository repository = Mockito.mock(TranslationRepository.class);
        com.nexachat.core.network.dto.TranslatePrefsDto dto =
                Mockito.mock(com.nexachat.core.network.dto.TranslatePrefsDto.class);
        when(dto.isAutoTranslate()).thenReturn(true);
        when(dto.getTargetLang()).thenReturn("en");
        when(repository.getPrefs(CONVERSATION_ID)).thenReturn(Single.just(new Result.Success<>(dto)));
        when(repository.sweepExpired(anyLong())).thenReturn(Completable.complete());
        when(repository.cachedTranslations(any(), anyString())).thenReturn(Single.just(List.of()));
        ChatViewModel vm = newTranslationViewModel(repository);

        vm.loadTranslatePrefs();

        verify(repository, times(1)).getPrefs(CONVERSATION_ID);
        verify(repository).rememberTranslatePrefs(CONVERSATION_ID, true, "en");
        ChatViewModel.TranslatePrefsState prefs = vm.getTranslatePrefsState().getValue();
        assertTrue(prefs.getAutoTranslate());
        assertEquals("en", prefs.getTargetLang());
        assertFalse(prefs.isLoading());
    }

    @Test
    public void peerBlockProbeIsDeduplicatedWithinTheCacheTtl() {
        java.util.concurrent.atomic.AtomicLong clock =
                new java.util.concurrent.atomic.AtomicLong(5_000_000L);
        SafetyRepository safety = Mockito.mock(SafetyRepository.class);
        when(safety.starredIds(anyString())).thenReturn(Flowable.<Set<String>>empty());
        when(safety.blockStatus("u-peer")).thenReturn(Single.just(true));
        ChatViewModel vm = newChatWithSafety(safety);
        vm.setPeerBlockClockForTest(clock::get);
        conversationFlow.onNext(Optional.of(summary("DIRECT", null, "u-peer", null)));

        // render() + onResume back-to-back share one probe.
        vm.refreshPeerBlocked();
        vm.refreshPeerBlocked();
        verify(safety, times(1)).blockStatus("u-peer");
        assertEquals(Boolean.TRUE, vm.getPeerBlocked().getValue());

        clock.addAndGet(ChatViewModel.PEER_BLOCK_CACHE_TTL_MS - 1L);
        vm.refreshPeerBlocked();
        verify(safety, times(1)).blockStatus("u-peer");

        clock.addAndGet(1L);
        vm.refreshPeerBlocked();
        verify(safety, times(2)).blockStatus("u-peer");
    }

    @Test
    public void blockAndUnblockForceAFreshPeerBlockProbe() {
        SafetyRepository safety = Mockito.mock(SafetyRepository.class);
        when(safety.starredIds(anyString())).thenReturn(Flowable.<Set<String>>empty());
        when(safety.blockStatus("u-peer"))
                .thenReturn(Single.just(false), Single.just(true), Single.just(false));
        when(safety.blockUser("u-peer")).thenReturn(Completable.complete());
        when(safety.unblockUser("u-peer")).thenReturn(Completable.complete());
        ChatViewModel vm = newChatWithSafety(safety);
        conversationFlow.onNext(Optional.of(summary("DIRECT", null, "u-peer", null)));

        vm.refreshPeerBlocked();
        verify(safety, times(1)).blockStatus("u-peer");
        assertEquals(Boolean.FALSE, vm.getPeerBlocked().getValue());

        vm.blockPeer(null);
        verify(safety, times(2)).blockStatus("u-peer");
        assertEquals(Boolean.TRUE, vm.getPeerBlocked().getValue());

        vm.unblockPeer();
        verify(safety, times(3)).blockStatus("u-peer");
        assertEquals(Boolean.FALSE, vm.getPeerBlocked().getValue());
    }

    @Test
    public void switchingDirectPeerNeverReusesAnotherPeersBlockVerdict() {
        SafetyRepository safety = Mockito.mock(SafetyRepository.class);
        when(safety.starredIds(anyString())).thenReturn(Flowable.<Set<String>>empty());
        when(safety.blockStatus("u-peer")).thenReturn(Single.just(true));
        when(safety.blockStatus("u-other")).thenReturn(Single.just(false));
        ChatViewModel vm = newChatWithSafety(safety);
        conversationFlow.onNext(Optional.of(summary("DIRECT", null, "u-peer", null)));
        vm.refreshPeerBlocked();
        assertEquals(Boolean.TRUE, vm.getPeerBlocked().getValue());

        conversationFlow.onNext(Optional.of(summary("DIRECT", null, "u-other", null)));
        vm.refreshPeerBlocked();
        verify(safety, times(1)).blockStatus("u-other");
        assertEquals(Boolean.FALSE, vm.getPeerBlocked().getValue());

        conversationFlow.onNext(Optional.of(summary("DIRECT", null, "u-peer", null)));
        vm.refreshPeerBlocked();
        verify(safety, times(2)).blockStatus("u-peer");
        assertEquals(Boolean.TRUE, vm.getPeerBlocked().getValue());
    }

    @Test
    public void groupChatsNeverProbeTheBlockEdge() {
        SafetyRepository safety = Mockito.mock(SafetyRepository.class);
        when(safety.starredIds(anyString())).thenReturn(Flowable.<Set<String>>empty());
        ChatViewModel vm = newChatWithSafety(safety);
        conversationFlow.onNext(Optional.of(summary("GROUP", "MEMBER", null, null)));

        vm.refreshPeerBlocked();

        verify(safety, never()).blockStatus(anyString());
        assertEquals(Boolean.FALSE, vm.getPeerBlocked().getValue());
    }

    private ChatViewModel newChatWithSafety(SafetyRepository safety) {
        ChatViewModel vm = new ChatViewModel(
                new SavedStateHandle(Map.of("conversationId", CONVERSATION_ID)),
                messageRepository, conversationRepository, attachmentRepository,
                session, tokenStore, null, null, null, safety, null, null);
        viewModelStore.put("chat-" + (++viewModelCount), vm);
        return vm;
    }

    @Test
    public void groupAvatarPickerOnlyWritesForAnAdmin() {
        when(conversationRepository.setGroupAvatar(CONVERSATION_ID, uri))
                .thenReturn(Single.just(new Result.Success<>(null)));
        conversationFlow.onNext(Optional.of(summary("DIRECT", null, null, null)));
        viewModel.updateGroupAvatar(uri);
        conversationFlow.onNext(Optional.of(summary("GROUP", "MEMBER", null, null)));
        viewModel.updateGroupAvatar(uri);
        verify(conversationRepository, never()).setGroupAvatar(CONVERSATION_ID, uri);
        conversationFlow.onNext(Optional.of(summary("GROUP", "ADMIN", null, null)));
        viewModel.updateGroupAvatar(uri);
        verify(conversationRepository).setGroupAvatar(CONVERSATION_ID, uri);
    }

    @Test
    public void refreshingGroupSummaryRetainsTheLoadedTypingRoster() {
        EphemeralStateRouter router = Mockito.mock(EphemeralStateRouter.class);
        when(router.selectionChanges()).thenReturn(Flowable.never());
        ChatViewModel chat = new ChatViewModel(
                new SavedStateHandle(Map.of("conversationId", CONVERSATION_ID)),
                messageRepository, conversationRepository, attachmentRepository,
                session, tokenStore, router, null, null, null, null, null);
        viewModelStore.put("chat-" + (++viewModelCount), chat);
        conversationFlow.onNext(Optional.of(summary("GROUP", "ADMIN", null, null)));
        chat.loadGroupMembers();
        verify(router).setTypingScope(CONVERSATION_ID, java.util.Set.of("me-1", "u-2"));
        Mockito.clearInvocations(router);
        conversationFlow.onNext(Optional.of(summary("GROUP", "ADMIN", null, null)));
        verify(router, never()).setTypingScope(CONVERSATION_ID, java.util.Set.of());
        verify(router).setTypingScope(CONVERSATION_ID, java.util.Set.of("me-1", "u-2"));
        conversationFlow.onNext(Optional.of(summary("DIRECT", null, "peer", null)));
        verify(router).setTypingScope(CONVERSATION_ID, java.util.Set.of("peer"));
    }

    @Test
    public void typingResolvesNamelessEventsFromTheRosterWithoutLeakingIdentifiers() {
        conversationFlow.onNext(Optional.of(summary("GROUP", "MEMBER", null, null)));
        typingFlow.onNext(new TypingEvent(CONVERSATION_ID, "u-2", null));
        typingFlow.onNext(new TypingEvent(CONVERSATION_ID, "unknown", null));
        assertTrue(viewModel.typingNames().isEmpty());
        viewModel.loadGroupMembers();
        assertEquals(List.of("Lan"), viewModel.typingNames());
    }

    @Test
    public void groupReadEventsAdvanceVisibleMembersMonotonicallyAndIgnoreHiddenOrForeign() {
        when(messageRepository.currentUserId()).thenReturn(Maybe.just("me-1"));
        when(conversationRepository.groupDetail(anyString())).thenReturn(Single.just(
                new Result.Success<>(new GroupDetail("Group", List.of(
                        new GroupMember("me-1", "Me", null, null, GroupMember.ROLE_ADMIN, 99L, null),
                        new GroupMember("u-2", "Lan", null, null, "MEMBER", 5L, 5L),
                        new GroupMember("u-3", "Minh", null, null, "MEMBER", null, null))))));
        ChatViewModel chat = newViewModel(new SavedStateHandle(Map.of("conversationId", CONVERSATION_ID)));
        chat.loadGroupMembers();
        assertEquals(Long.valueOf(5L), groupMember(chat, "u-2").getLastReadSeq());

        readEventsFlow.onNext(new ReadEvent(CONVERSATION_ID, "u-2", 9L));
        assertEquals(Long.valueOf(9L), groupMember(chat, "u-2").getLastReadSeq());
        assertEquals(Long.valueOf(5L), groupMember(chat, "u-2").getLastDeliveredSeq());

        readEventsFlow.onNext(new ReadEvent(CONVERSATION_ID, "u-2", 7L));
        assertEquals("stale events never move a watermark backwards",
                Long.valueOf(9L), groupMember(chat, "u-2").getLastReadSeq());

        readEventsFlow.onNext(new ReadEvent(CONVERSATION_ID, "u-3", 9L));
        assertNull("hidden members stay hidden", groupMember(chat, "u-3").getLastReadSeq());

        readEventsFlow.onNext(new ReadEvent(CONVERSATION_ID, "me-1", 100L));
        assertEquals("self events are ignored",
                Long.valueOf(99L), groupMember(chat, "me-1").getLastReadSeq());

        readEventsFlow.onNext(new ReadEvent(CONVERSATION_ID, "ghost", 9L));
        readEventsFlow.onNext(new ReadEvent("c-other", "u-2", 50L));
        assertEquals("other-conversation events are ignored",
                Long.valueOf(9L), groupMember(chat, "u-2").getLastReadSeq());

        when(conversationRepository.groupDetail(anyString())).thenReturn(Single.just(
                new Result.Success<>(new GroupDetail("Group", List.of(
                        new GroupMember("u-2", "Lan", null, null, "MEMBER", 6L, 5L),
                        new GroupMember("u-3", "Minh", null, null, "MEMBER", null, null))))));
        chat.loadGroupMembers();
        assertEquals("refetch merges visible watermarks monotonically",
                Long.valueOf(9L), groupMember(chat, "u-2").getLastReadSeq());

        when(conversationRepository.groupDetail(anyString())).thenReturn(Single.just(
                new Result.Success<>(new GroupDetail("Group", List.of(
                        new GroupMember("u-2", "Lan", null, null, "MEMBER", null, null))))));
        chat.loadGroupMembers();
        assertNull("a hidden refetch clears the visible watermark",
                groupMember(chat, "u-2").getLastReadSeq());
    }

    private static GroupMember groupMember(ChatViewModel vm, String userId) {
        List<GroupMember> members = vm.getGroupMembers().getValue();
        assertTrue("expected loaded members", members != null);
        for (GroupMember member : members) {
            if (userId.equals(member.getUserId())) return member;
        }
        throw new AssertionError("missing member " + userId);
    }

    @Test
    public void canPinGatesPinAffordanceToGroupAdminsAndDirectMembers() {
        // A non-admin member must not be offered a doomed pin (server 403s it).
        conversationFlow.onNext(Optional.of(summary("GROUP", "MEMBER", null, null)));
        assertEquals(false, state().isCanPin());

        conversationFlow.onNext(Optional.of(summary("GROUP", "ADMIN", null, null)));
        assertEquals(true, state().isCanPin());

        // Unknown role (legacy payload without members[]) stays hidden.
        conversationFlow.onNext(Optional.of(summary("GROUP", null, null, null)));
        assertEquals(false, state().isCanPin());

        // DIRECT members always pin.
        conversationFlow.onNext(Optional.of(summary("DIRECT", null, null, null)));
        assertEquals(true, state().isCanPin());
    }

    @Test
    public void consumedActionEventDoesNotReplayAfterObserverReattaches() {
        when(messageRepository.editMessage(anyString(), anyString(), anyString()))
                .thenReturn(Single.just(new Result.Success<>(Unit.INSTANCE)));
        AtomicReference<ChatSingleLiveEvent.Event<ChatActionEvent>> first = new AtomicReference<>();
        androidx.lifecycle.Observer<ChatSingleLiveEvent.Event<ChatActionEvent>> firstObserver = first::set;
        viewModel.getActionEvents().observeForever(firstObserver);
        viewModel.editMessage("m-1", "updated");
        assertEquals(new ChatActionEvent.MessageEdited("m-1"), first.get().consume());
        viewModel.getActionEvents().removeObserver(firstObserver);

        AtomicReference<ChatSingleLiveEvent.Event<ChatActionEvent>> afterRotation = new AtomicReference<>();
        androidx.lifecycle.Observer<ChatSingleLiveEvent.Event<ChatActionEvent>> secondObserver = afterRotation::set;
        viewModel.getActionEvents().observeForever(secondObserver);
        assertNull(afterRotation.get().consume());
        viewModel.getActionEvents().removeObserver(secondObserver);
    }

    @Test
    public void setConversationPinnedDelegatesToRepositoryAndSurfacesCapError() {
        ApiError capError = new ApiError.Unknown("CONVERSATION_PIN_LIMIT");
        when(conversationRepository.setConversationPinned(CONVERSATION_ID, true))
                .thenReturn(Single.just(Result.failure(capError)));

        viewModel.setConversationPinned(true);

        verify(conversationRepository, times(1)).setConversationPinned(CONVERSATION_ID, true);
        assertEquals(capError, state().getError());
    }

    @Test
    public void setConversationPinnedAppliesTheRequestedTarget() {
        when(conversationRepository.setConversationPinned(CONVERSATION_ID, false))
                .thenReturn(Single.just(new Result.Success<Void>(null)));

        viewModel.setConversationPinned(false);

        verify(conversationRepository, times(1)).setConversationPinned(CONVERSATION_ID, false);
    }

    @Test
    public void aiOptOutLoadFailureShowsAnInlineError() {
        ApiError failure = new ApiError.Network("down");
        when(conversationRepository.getAiOptOut(CONVERSATION_ID))
                .thenReturn(Single.just(Result.failure(failure)));

        viewModel.loadAiOptOut();

        ChatViewModel.AiOptOutState state = viewModel.getAiOptOutState().getValue();
        assertFalse(state.isLoading());
        assertEquals(failure, state.getError());
    }

    @Test
    public void aiOptOutSaveFailureRevertsTheOptimisticSwitch() {
        ApiError failure = new ApiError.Network("down");
        when(conversationRepository.setAiOptOut(CONVERSATION_ID, true))
                .thenReturn(Single.just(Result.failure(failure)));

        viewModel.setAiOptOut(true);

        ChatViewModel.AiOptOutState state = viewModel.getAiOptOutState().getValue();
        assertFalse("failed save must revert the switch", state.getOptOut());
        assertFalse(state.isSaving());
        assertEquals(failure, state.getError());
    }

    @Test
    public void aiOptOutSaveSuccessTakesTheServerState() {
        when(conversationRepository.setAiOptOut(CONVERSATION_ID, true))
                .thenReturn(Single.just(new Result.Success<>(Boolean.TRUE)));

        viewModel.setAiOptOut(true);

        ChatViewModel.AiOptOutState state = viewModel.getAiOptOutState().getValue();
        assertTrue(state.getOptOut());
        assertFalse(state.isSaving());
        assertNull(state.getError());
    }

    @Test
    public void archiveUndoRestoresTheConversation() {
        when(conversationRepository.setConversationArchived(CONVERSATION_ID, true))
                .thenReturn(Single.just(new Result.Success<Void>(null)));
        when(conversationRepository.setConversationArchived(CONVERSATION_ID, false))
                .thenReturn(Single.just(new Result.Success<Void>(null)));

        viewModel.setConversationArchived(true);

        ChatActionEvent.PreferenceChanged event = (ChatActionEvent.PreferenceChanged)
                viewModel.getActionEvents().getValue().consume();
        assertEquals(ChatActionEvent.PreferenceChanged.Kind.ARCHIVED, event.getKind());

        event.getUndo().run();

        verify(conversationRepository, times(1))
                .setConversationArchived(CONVERSATION_ID, false);
    }

    @Test
    public void successfulMuteEmitsAOneShotConfirmation() {
        when(conversationRepository.muteConversationForever(CONVERSATION_ID))
                .thenReturn(Single.just(new Result.Success<Void>(null)));

        viewModel.muteConversation(null);

        ChatSingleLiveEvent.Event<ChatActionEvent> event = viewModel.getActionEvents().getValue();
        assertEquals(new ChatActionEvent.PreferenceChanged(
                        ChatActionEvent.PreferenceChanged.Kind.MUTED),
                event.consume());
    }

    @Test
    public void changedKeysetPauseFollowsTheDurableVerdict() {
        KeysetTrustStore trustStore = Mockito.mock(KeysetTrustStore.class);
        when(messageRepository.currentUserId()).thenReturn(Maybe.just("me-1"));
        when(trustStore.state("me-1", CONVERSATION_ID)).thenReturn(
                Single.just(Optional.of(trustRecord(KeysetTrustStore.TrustState.CHANGED))));
        ChatViewModel vm = newKeysetViewModel(trustStore);
        conversationFlow.onNext(Optional.of(e2eeSummary(true)));

        ChatViewModel.UiState ui = vm.getUiState().getValue();
        assertEquals(ChatViewModel.KeysetTrust.CHANGED, ui.getKeysetTrust());
        assertEquals(ChatViewModel.KeysetPause.CHANGED, ui.getKeysetPause());
        assertTrue(ui.isSendingPaused());
    }

    @Test
    public void verifiedKeysetWithEncryptionOffIsDowngradeBlocked() {
        // Mirroring the send gate's order: the flag-off refusal lands first,
        // so a trusted-but-off conversation is downgrade-blocked.
        KeysetTrustStore trustStore = Mockito.mock(KeysetTrustStore.class);
        when(messageRepository.currentUserId()).thenReturn(Maybe.just("me-1"));
        when(trustStore.state("me-1", CONVERSATION_ID)).thenReturn(
                Single.just(Optional.of(trustRecord(KeysetTrustStore.TrustState.VERIFIED))));
        ChatViewModel vm = newKeysetViewModel(trustStore);
        conversationFlow.onNext(Optional.of(e2eeSummary(false)));

        ChatViewModel.UiState ui = vm.getUiState().getValue();
        assertEquals(ChatViewModel.KeysetTrust.VERIFIED, ui.getKeysetTrust());
        assertEquals(ChatViewModel.KeysetPause.DOWNGRADE_BLOCKED, ui.getKeysetPause());
        assertTrue(ui.isSendingPaused());
    }

    @Test
    public void noTrustRecordLeavesSendsUnpaused() {
        KeysetTrustStore trustStore = Mockito.mock(KeysetTrustStore.class);
        when(messageRepository.currentUserId()).thenReturn(Maybe.just("me-1"));
        when(trustStore.state("me-1", CONVERSATION_ID))
                .thenReturn(Single.just(Optional.empty()));
        ChatViewModel vm = newKeysetViewModel(trustStore);
        conversationFlow.onNext(Optional.of(e2eeSummary(true)));

        ChatViewModel.UiState ui = vm.getUiState().getValue();
        assertEquals(ChatViewModel.KeysetTrust.NONE, ui.getKeysetTrust());
        assertEquals(ChatViewModel.KeysetPause.NONE, ui.getKeysetPause());
        assertFalse(ui.isSendingPaused());
    }

    @Test
    public void keysetChangedInteractionEventRefreshesTheVerdict() {
        KeysetTrustStore trustStore = Mockito.mock(KeysetTrustStore.class);
        when(messageRepository.currentUserId()).thenReturn(Maybe.just("me-1"));
        when(trustStore.state("me-1", CONVERSATION_ID))
                .thenReturn(Single.just(Optional.empty()))
                .thenReturn(Single.just(Optional.of(
                        trustRecord(KeysetTrustStore.TrustState.CHANGED))));
        ChatViewModel vm = newKeysetViewModel(trustStore);
        conversationFlow.onNext(Optional.of(e2eeSummary(true)));
        assertEquals(ChatViewModel.KeysetTrust.NONE,
                vm.getUiState().getValue().getKeysetTrust());

        interactionFlow.onNext(new ApiError.Unknown(
                MessageRepository.ERROR_E2EE_KEYSET_CHANGED));

        ChatViewModel.UiState ui = vm.getUiState().getValue();
        assertEquals(ChatViewModel.KeysetTrust.CHANGED, ui.getKeysetTrust());
        assertTrue(ui.isSendingPaused());
    }

    @Test
    public void terminalE2eeInteractionEventsRefreshTheVerdict() {
        // Every terminal refusal the repository surfaces — a changed keyset,
        // a downgrade block, an unusable roster — re-reads the durable verdict.
        for (String code : List.of(
                MessageRepository.ERROR_E2EE_KEYSET_CHANGED,
                MessageRepository.ERROR_E2EE_DOWNGRADE_BLOCKED,
                MessageRepository.ERROR_E2EE_KEYSET_INVALID)) {
            KeysetTrustStore trustStore = Mockito.mock(KeysetTrustStore.class);
            when(messageRepository.currentUserId()).thenReturn(Maybe.just("me-1"));
            when(trustStore.state("me-1", CONVERSATION_ID))
                    .thenReturn(Single.just(Optional.empty()))
                    .thenReturn(Single.just(Optional.of(
                            trustRecord(KeysetTrustStore.TrustState.CHANGED))));
            ChatViewModel vm = newKeysetViewModel(trustStore);
            conversationFlow.onNext(Optional.of(e2eeSummary(true)));
            assertEquals(code, ChatViewModel.KeysetTrust.NONE,
                    vm.getUiState().getValue().getKeysetTrust());

            interactionFlow.onNext(new ApiError.Unknown(code));

            assertEquals(code, ChatViewModel.KeysetTrust.CHANGED,
                    vm.getUiState().getValue().getKeysetTrust());
        }
    }

    @Test
    public void sendWhilePausedKeepsTheDraftAndSkipsTheRepository() {
        KeysetTrustStore trustStore = Mockito.mock(KeysetTrustStore.class);
        when(messageRepository.currentUserId()).thenReturn(Maybe.just("me-1"));
        when(trustStore.state("me-1", CONVERSATION_ID)).thenReturn(
                Single.just(Optional.of(trustRecord(KeysetTrustStore.TrustState.CHANGED))));
        ChatViewModel vm = newKeysetViewModel(trustStore);
        conversationFlow.onNext(Optional.of(e2eeSummary(true)));

        vm.onInputChange("hello");
        vm.send();

        verify(messageRepository, never()).send(
                anyString(), any(), any(), anyString(), any());
        ChatViewModel.UiState ui = vm.getUiState().getValue();
        assertEquals("hello", ui.getInput());
        assertTrue(ui.getError() instanceof ApiError.Unknown);
    }

    @Test
    public void retryFailedWhilePausedSkipsTheRepository() {
        KeysetTrustStore trustStore = Mockito.mock(KeysetTrustStore.class);
        when(messageRepository.currentUserId()).thenReturn(Maybe.just("me-1"));
        when(trustStore.state("me-1", CONVERSATION_ID)).thenReturn(
                Single.just(Optional.of(trustRecord(KeysetTrustStore.TrustState.CHANGED))));
        ChatViewModel vm = newKeysetViewModel(trustStore);
        conversationFlow.onNext(Optional.of(e2eeSummary(true)));

        vm.retryFailed("cmid-1");

        verify(messageRepository, never()).retry(anyString());
    }

    @Test
    public void resumeRefreshReReadsTheVerdict() {
        KeysetTrustStore trustStore = Mockito.mock(KeysetTrustStore.class);
        when(messageRepository.currentUserId()).thenReturn(Maybe.just("me-1"));
        when(trustStore.state("me-1", CONVERSATION_ID))
                .thenReturn(Single.just(Optional.of(
                        trustRecord(KeysetTrustStore.TrustState.CHANGED))))
                .thenReturn(Single.just(Optional.of(
                        trustRecord(KeysetTrustStore.TrustState.VERIFIED))));
        ChatViewModel vm = newKeysetViewModel(trustStore);
        conversationFlow.onNext(Optional.of(e2eeSummary(true)));
        assertTrue(vm.getUiState().getValue().isSendingPaused());

        vm.refreshKeysetNotice();

        ChatViewModel.UiState ui = vm.getUiState().getValue();
        assertEquals(ChatViewModel.KeysetTrust.VERIFIED, ui.getKeysetTrust());
        assertFalse(ui.isSendingPaused());
    }

    @Test
    public void everyTerminalE2eeRefusalPausesSendAndRetry() {
        // Each terminal refusal the repository can pause on maps to its pause
        // state; send() and retryFailed() are gated for all of them.
        record Row(String code, KeysetTrustStore.TrustState durable,
                boolean e2eeEnabled, ChatViewModel.KeysetPause expected) { }
        List<Row> rows = List.of(
                new Row(MessageRepository.ERROR_E2EE_KEYSET_CHANGED,
                        KeysetTrustStore.TrustState.CHANGED, true,
                        ChatViewModel.KeysetPause.CHANGED),
                new Row(MessageRepository.ERROR_E2EE_DOWNGRADE_BLOCKED,
                        KeysetTrustStore.TrustState.VERIFIED, false,
                        ChatViewModel.KeysetPause.DOWNGRADE_BLOCKED),
                new Row(MessageRepository.ERROR_E2EE_KEYSET_INVALID,
                        null, true, ChatViewModel.KeysetPause.INVALID));
        for (Row row : rows) {
            KeysetTrustStore trustStore = Mockito.mock(KeysetTrustStore.class);
            when(messageRepository.currentUserId()).thenReturn(Maybe.just("me-1"));
            when(trustStore.state("me-1", CONVERSATION_ID)).thenReturn(Single.just(
                    row.durable() == null ? Optional.empty()
                            : Optional.of(trustRecord(row.durable()))));
            when(messageRepository.keysetPauseCode("me-1", CONVERSATION_ID))
                    .thenReturn(Single.just(Optional.of(row.code())));
            ChatViewModel vm = newKeysetViewModel(trustStore);
            conversationFlow.onNext(Optional.of(e2eeSummary(row.e2eeEnabled())));

            assertEquals(row.code(), row.expected(),
                    vm.getUiState().getValue().getKeysetPause());

            vm.onInputChange("hello");
            vm.send();

            verify(messageRepository, never()).send(
                    anyString(), any(), any(), anyString(), any());
            ChatViewModel.UiState ui = vm.getUiState().getValue();
            assertEquals("hello", ui.getInput());
            assertTrue(ui.getError() instanceof ApiError.Unknown);
            assertEquals(row.code(), ((ApiError.Unknown) ui.getError()).getCode());
            vm.retryFailed("cmid-1");
            verify(messageRepository, never()).retry(anyString());
        }
    }

    @Test
    public void invalidPauseLiftsWhenTheEpisodeMarkerClears() {
        // The marker is read again on every refresh: once a successful
        // encrypted send clears it, the pause follows.
        KeysetTrustStore trustStore = Mockito.mock(KeysetTrustStore.class);
        when(messageRepository.currentUserId()).thenReturn(Maybe.just("me-1"));
        when(trustStore.state("me-1", CONVERSATION_ID))
                .thenReturn(Single.just(Optional.empty()));
        when(messageRepository.keysetPauseCode("me-1", CONVERSATION_ID))
                .thenReturn(Single.just(Optional.of(
                        MessageRepository.ERROR_E2EE_KEYSET_INVALID)))
                .thenReturn(Single.just(Optional.empty()));
        ChatViewModel vm = newKeysetViewModel(trustStore);
        conversationFlow.onNext(Optional.of(e2eeSummary(true)));
        assertEquals(ChatViewModel.KeysetPause.INVALID,
                vm.getUiState().getValue().getKeysetPause());

        vm.refreshKeysetNotice();

        ChatViewModel.UiState ui = vm.getUiState().getValue();
        assertEquals(ChatViewModel.KeysetPause.NONE, ui.getKeysetPause());
        assertFalse(ui.isSendingPaused());
    }

    @Test
    public void recoveryClearsThePauseErrorCard() {
        // The keyset notice follows the durable verdict, but the refusal's
        // inline error card was left behind: once the verdict re-permits
        // sends, the pause's own error must retire with it.
        KeysetTrustStore trustStore = Mockito.mock(KeysetTrustStore.class);
        when(messageRepository.currentUserId()).thenReturn(Maybe.just("me-1"));
        when(trustStore.state("me-1", CONVERSATION_ID))
                .thenReturn(Single.just(Optional.of(
                        trustRecord(KeysetTrustStore.TrustState.CHANGED))))
                .thenReturn(Single.just(Optional.of(
                        trustRecord(KeysetTrustStore.TrustState.CHANGED))))
                .thenReturn(Single.just(Optional.of(
                        trustRecord(KeysetTrustStore.TrustState.VERIFIED))));
        ChatViewModel vm = newKeysetViewModel(trustStore);
        conversationFlow.onNext(Optional.of(e2eeSummary(true)));

        interactionFlow.onNext(new ApiError.Unknown(
                MessageRepository.ERROR_E2EE_KEYSET_CHANGED));
        assertTrue(vm.getUiState().getValue().isSendingPaused());
        assertTrue(vm.getUiState().getValue().getError() instanceof ApiError.Unknown);
        assertEquals(MessageRepository.ERROR_E2EE_KEYSET_CHANGED,
                ((ApiError.Unknown) vm.getUiState().getValue().getError()).getCode());

        vm.refreshKeysetNotice();

        ChatViewModel.UiState ui = vm.getUiState().getValue();
        assertEquals(ChatViewModel.KeysetTrust.VERIFIED, ui.getKeysetTrust());
        assertFalse(ui.isSendingPaused());
        assertNull(ui.getError());
    }

    @Test
    public void recoveryKeepsAnUnrelatedErrorCard() {
        // Only the pause's own error retires on a re-permitting verdict; an
        // unrelated card must survive the same transition.
        KeysetTrustStore trustStore = Mockito.mock(KeysetTrustStore.class);
        when(messageRepository.currentUserId()).thenReturn(Maybe.just("me-1"));
        when(trustStore.state("me-1", CONVERSATION_ID))
                .thenReturn(Single.just(Optional.of(
                        trustRecord(KeysetTrustStore.TrustState.CHANGED))))
                .thenReturn(Single.just(Optional.of(
                        trustRecord(KeysetTrustStore.TrustState.VERIFIED))));
        ChatViewModel vm = newKeysetViewModel(trustStore);
        conversationFlow.onNext(Optional.of(e2eeSummary(true)));
        assertTrue(vm.getUiState().getValue().isSendingPaused());

        interactionFlow.onNext(new ApiError.Unknown(MessageRepository.ERROR_NOT_MEMBER));
        assertEquals(MessageRepository.ERROR_NOT_MEMBER,
                ((ApiError.Unknown) vm.getUiState().getValue().getError()).getCode());

        vm.refreshKeysetNotice();

        ChatViewModel.UiState ui = vm.getUiState().getValue();
        assertFalse(ui.isSendingPaused());
        assertTrue(ui.getError() instanceof ApiError.Unknown);
        assertEquals(MessageRepository.ERROR_NOT_MEMBER,
                ((ApiError.Unknown) ui.getError()).getCode());
    }

    @Test
    public void pauseCodeProbeResolvesBeforeTheDurableTrustRead() {
        // An INVALID probe can itself rewrite the record (a detected rotation
        // flips it to CHANGED); the verdict read must run after the probe,
        // never on a pre-flip snapshot.
        KeysetTrustStore trustStore = Mockito.mock(KeysetTrustStore.class);
        when(messageRepository.currentUserId()).thenReturn(Maybe.just("me-1"));
        when(messageRepository.keysetPauseCode("me-1", CONVERSATION_ID))
                .thenReturn(Single.just(Optional.empty()));
        when(trustStore.state("me-1", CONVERSATION_ID)).thenReturn(
                Single.just(Optional.of(trustRecord(KeysetTrustStore.TrustState.CHANGED))));
        ChatViewModel vm = newKeysetViewModel(trustStore);
        conversationFlow.onNext(Optional.of(e2eeSummary(true)));

        org.mockito.InOrder order = Mockito.inOrder(messageRepository, trustStore);
        order.verify(messageRepository).keysetPauseCode("me-1", CONVERSATION_ID);
        order.verify(trustStore).state("me-1", CONVERSATION_ID);
        assertEquals(ChatViewModel.KeysetPause.CHANGED,
                vm.getUiState().getValue().getKeysetPause());
    }

    @Test
    public void sendCompletionDoesNotClearPersistedDraftWhenUserTypedNewText() {
        ComposerDraftRepository drafts = Mockito.mock(ComposerDraftRepository.class);
        when(drafts.load(anyString())).thenReturn(Maybe.empty());
        when(drafts.save(anyString(), any())).thenReturn(Completable.complete());
        when(drafts.clear(anyString())).thenReturn(Completable.complete());
        CompletableSubject sendGate = CompletableSubject.create();
        when(messageRepository.send(anyString(), eq("first message"), any(), anyString(), any()))
                .thenReturn(sendGate);
        ChatViewModel vm = new ChatViewModel(
                new SavedStateHandle(Map.of("conversationId", CONVERSATION_ID)),
                messageRepository, conversationRepository, attachmentRepository,
                session, tokenStore, null, null, null, null, null, drafts);
        viewModelStore.put("chat-" + (++viewModelCount), vm);

        vm.onComposerDraftChange(MentionDraft.empty("first message"));
        vm.send();
        vm.onComposerDraftChange(MentionDraft.empty("next draft"));
        sendGate.onComplete();

        verify(drafts, never()).clear(CONVERSATION_ID);
        assertEquals("next draft", vm.getUiState().getValue().getInput());
    }

    @Test
    public void staleAiOptOutLoadDoesNotOverwriteInFlightOrCompletedSave() {
        SingleSubject<Result<Boolean>> getSubject = SingleSubject.create();
        SingleSubject<Result<Boolean>> setSubject = SingleSubject.create();
        when(conversationRepository.getAiOptOut(CONVERSATION_ID)).thenReturn(getSubject);
        when(conversationRepository.setAiOptOut(CONVERSATION_ID, true)).thenReturn(setSubject);

        viewModel.loadAiOptOut();
        viewModel.setAiOptOut(true);

        // Even if the stale GET completes before or after save, it must not overwrite optOut/error.
        getSubject.onSuccess(new Result.Success<>(Boolean.FALSE));
        ChatViewModel.AiOptOutState saving = viewModel.getAiOptOutState().getValue();
        assertTrue(saving.isSaving());
        assertFalse(saving.isLoading());
        assertTrue(saving.getOptOut());

        setSubject.onSuccess(new Result.Success<>(Boolean.TRUE));
        ChatViewModel.AiOptOutState done = viewModel.getAiOptOutState().getValue();
        assertFalse(done.isSaving());
        assertTrue(done.getOptOut());
        assertNull(done.getError());
    }

    @Test
    public void withMessagesIncludesOnlySendingAndFailedInPendingList() {
        ChatMessage sending = messageWithStatus("m-sending", DeliveryStatus.SENDING);
        ChatMessage failed = messageWithStatus("m-failed", DeliveryStatus.FAILED);
        ChatMessage sent = messageWithStatus("m-sent", DeliveryStatus.SENT);
        ChatMessage delivered = messageWithStatus("m-delivered", DeliveryStatus.DELIVERED);
        ChatMessage read = messageWithStatus("m-read", DeliveryStatus.READ);

        messagesFlow.onNext(List.of(sending, failed, sent, delivered, read));

        List<ChatMessage> pending = viewModel.getUiState().getValue().getSending();
        assertEquals(List.of("m-sending", "m-failed"),
                pending.stream().map(ChatMessage::getId).toList());
    }

    @Test
    public void backgroundedChatClosesConversationAndResumeReopensIt() {
        Mockito.clearInvocations(messageRepository);

        viewModel.onHostStopped();
        verify(messageRepository).closeConversation(CONVERSATION_ID);

        viewModel.onHostResumed();
        verify(messageRepository).resumeConversation(CONVERSATION_ID);
        verify(messageRepository, times(1)).openConversation(CONVERSATION_ID);

        viewModel.onHostResumed();
        verify(messageRepository, times(1)).resumeConversation(CONVERSATION_ID);
        verify(messageRepository, times(1)).openConversation(CONVERSATION_ID);
    }

    private static ChatMessage messageWithStatus(String id, DeliveryStatus status) {
        return new ChatMessage(
                id, CONVERSATION_ID, 1L, "me-1", "Me", MessageDto.TYPE_TEXT, "hi",
                null, null, null, 1_700_000_000_000L, null, status, true,
                List.of(), List.of(), null, null);
    }
}
