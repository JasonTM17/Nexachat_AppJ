package com.nexachat.feature.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import androidx.arch.core.executor.testing.InstantTaskExecutorRule;
import androidx.lifecycle.SavedStateHandle;
import com.nexachat.core.common.ApiError;
import com.nexachat.core.common.Result;
import com.nexachat.core.common.Unit;
import com.nexachat.core.network.dto.MessageDto;
import com.nexachat.core.network.dto.MessagePageDto;
import com.nexachat.core.network.stomp.RealtimeSession;
import com.nexachat.data.repository.AttachmentRepository;
import com.nexachat.data.support.ChatMessage;
import com.nexachat.data.repository.ConversationRepository;
import com.nexachat.data.model.DeliveryStatus;
import com.nexachat.data.repository.MessageRepository;
import io.reactivex.rxjava3.android.plugins.RxAndroidPlugins;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.plugins.RxJavaPlugins;
import io.reactivex.rxjava3.schedulers.Schedulers;
import io.reactivex.rxjava3.subjects.SingleSubject;
import java.util.List;
import java.util.Map;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TestRule;
import org.mockito.Mockito;
import com.nexachat.feature.chat.model.ChatEditSession;
import com.nexachat.feature.chat.model.MentionDraft;
import com.nexachat.feature.chat.viewmodel.ChatViewModel;
public final class ChatEditRecoveryTest {

    private static final String CONVERSATION_ID = "c-1";

    @Rule
    public final TestRule instantTaskExecutorRule = new InstantTaskExecutorRule();

    private MessageRepository messageRepository;
    private ConversationRepository conversationRepository;
    private AttachmentRepository attachmentRepository;
    private RealtimeSession session;
    private SavedStateHandle handle;
    private ChatViewModel viewModel;
    private SingleSubject<Result<Unit>> editResult;

    @Before
    public void setUp() {
        RxJavaPlugins.setIoSchedulerHandler(ignored -> Schedulers.trampoline());
        RxAndroidPlugins.setInitMainThreadSchedulerHandler(ignored -> Schedulers.trampoline());
        messageRepository = Mockito.mock(MessageRepository.class);
        conversationRepository = Mockito.mock(ConversationRepository.class);
        attachmentRepository = Mockito.mock(AttachmentRepository.class);
        session = Mockito.mock(RealtimeSession.class);
        editResult = SingleSubject.create();
        handle = new SavedStateHandle(Map.of("conversationId", CONVERSATION_ID));

        when(messageRepository.messagesFlow(anyString())).thenReturn(Flowable.never());
        when(messageRepository.getTypingEvents()).thenReturn(Flowable.never());
        when(messageRepository.pinsFlow(anyString())).thenReturn(Flowable.never());
        when(messageRepository.getInteractionEvents()).thenReturn(Flowable.never());
        when(messageRepository.getSendValidationFailures()).thenReturn(Flowable.never());
        when(messageRepository.getRestReachability()).thenReturn(Flowable.never());
        when(messageRepository.openConversation(anyString())).thenReturn(Completable.complete());
        when(messageRepository.refreshHistory(anyString(), nullable(Long.class)))
                .thenReturn(Single.just(new Result.Success<>(new MessagePageDto())));
        when(messageRepository.refreshHistory(anyString()))
                .thenReturn(Single.just(new Result.Success<>(new MessagePageDto())));
        when(messageRepository.editMessage(anyString(), anyString(), anyString(), any(), anyBoolean()))
                .thenReturn(editResult);
        when(conversationRepository.conversationFlow(anyString())).thenReturn(Flowable.never());
        when(session.getIsOpen()).thenReturn(Flowable.never());

        viewModel = newModel();
    }

    @After
    public void tearDown() {
        RxJavaPlugins.reset();
        RxAndroidPlugins.reset();
    }

    @Test
    public void heldEditSurvivesRotationAndFailureUntilSuccessClearsOnce() {
        viewModel.onInputChange("ordinary draft");
        viewModel.beginEdit(ownText("m-edit", "hello original"));
        viewModel.onEditDraftChange(MentionDraft.empty("rewritten body"));
        viewModel.submitEdit();

        assertEdit("m-edit", "hello original", "rewritten body", viewModel);
        assertEquals("ordinary draft", viewModel.getUiState().getValue().getInput());

        ChatViewModel rotated = newModel();
        assertEdit("m-edit", "hello original", "rewritten body", rotated);
        assertEquals("ordinary draft", rotated.getUiState().getValue().getInput());

        editResult.onSuccess(Result.failure(new ApiError.Unknown("EDIT_FAILED")));
        assertEdit("m-edit", "hello original", "rewritten body", viewModel);
        assertEquals(new ApiError.Unknown("EDIT_FAILED"), viewModel.getUiState().getValue().getError());
        assertEdit("m-edit", "hello original", "rewritten body", rotated);

        when(messageRepository.editMessage(anyString(), anyString(), anyString(), any(), anyBoolean()))
                .thenReturn(Single.just(new Result.Success<>(Unit.INSTANCE)));
        rotated.submitEdit();
        assertNull(rotated.currentEditSession());
        assertEquals("ordinary draft", rotated.getUiState().getValue().getInput());

        rotated.submitEdit();
        assertNull(rotated.currentEditSession());
        assertEquals("ordinary draft", rotated.getUiState().getValue().getInput());
        verify(messageRepository, times(2)).editMessage(
                eq(CONVERSATION_ID), eq("m-edit"), eq("rewritten body"), eq(List.of()), eq(false));
    }

    @Test
    public void cancelEditRestoresTheOrdinaryDraft() {
        viewModel.onInputChange("ordinary draft");
        viewModel.beginEdit(ownText("m-edit", "hello original"));
        viewModel.onEditDraftChange(MentionDraft.empty("temporary"));

        viewModel.cancelEdit();

        assertNull(viewModel.currentEditSession());
        assertEquals("ordinary draft", viewModel.getUiState().getValue().getInput());
        verify(messageRepository, never()).editMessage(
                anyString(), anyString(), anyString(), any(), anyBoolean());
    }

    @Test
    public void staleEditACannotAffectEditBInFlightOrEventsOrErrors() {
        SingleSubject<Result<Unit>> editA = SingleSubject.create();
        SingleSubject<Result<Unit>> editB = SingleSubject.create();
        when(messageRepository.editMessage(
                eq(CONVERSATION_ID), eq("m-a"), anyString(), any(), anyBoolean()))
                .thenReturn(editA);
        when(messageRepository.editMessage(
                eq(CONVERSATION_ID), eq("m-b"), anyString(), any(), anyBoolean()))
                .thenReturn(editB);

        viewModel.beginEdit(ownText("m-a", "first original"));
        viewModel.onEditDraftChange(MentionDraft.empty("first edited"));
        viewModel.submitEdit();

        viewModel.cancelEdit();
        viewModel.beginEdit(ownText("m-b", "second original"));
        viewModel.onEditDraftChange(MentionDraft.empty("second edited"));
        viewModel.submitEdit();

        // Even if editA emits after cancel/switch (e.g. raced before dispose), B must be untouched.
        editA.onSuccess(Result.failure(new ApiError.Unknown("STALE_A_ERROR")));
        assertNull(viewModel.getUiState().getValue().getError());
        assertEdit("m-b", "second original", "second edited", viewModel);

        // Duplicate submit while B is still in flight must stay blocked.
        viewModel.submitEdit();
        verify(messageRepository, times(1)).editMessage(
                eq(CONVERSATION_ID), eq("m-b"), eq("second edited"), any(), anyBoolean());

        // B completes normally and clears its own session.
        editB.onSuccess(new Result.Success<>(Unit.INSTANCE));
        assertNull(viewModel.currentEditSession());
    }

    @Test
    public void clearEditIfMatchesComparesTrimmedMentionsAndMentionAll() {
        String raw = "  @all hello  ";
        com.nexachat.core.network.dto.MessageMention mention =
                new com.nexachat.core.network.dto.MessageMention("u-1", 7, 5);
        MentionDraft draft = MentionDraft.restore(raw, List.of(mention), 2, 4);
        when(messageRepository.editMessage(
                eq(CONVERSATION_ID), eq("m-mention"), eq("@all hello"), any(), eq(true)))
                .thenReturn(Single.just(new Result.Success<>(Unit.INSTANCE)));

        viewModel.beginEdit(ownText("m-mention", "@all hello"));
        viewModel.onEditDraftChange(draft);
        viewModel.submitEdit();

        assertNull("trimmed mention offsets and @all flag must match to clear session",
                viewModel.currentEditSession());
    }

    private ChatViewModel newModel() {
        return new ChatViewModel(
                handle, messageRepository, conversationRepository, attachmentRepository, session);
    }

    private static void assertEdit(
            String messageId, String original, String draft, ChatViewModel model) {
        ChatEditSession session = model.currentEditSession();
        assertNotNull(session);
        assertEquals(messageId, session.getMessageId());
        assertEquals(original, session.getOriginalContent());
        assertEquals(draft, session.getDraft().getContent());
    }

    private static ChatMessage ownText(String id, String content) {
        return new ChatMessage(
                id,
                CONVERSATION_ID,
                4L,
                "me-1",
                "Me",
                MessageDto.TYPE_TEXT,
                content,
                null,
                null,
                null,
                1_700_000_000_000L,
                null,
                DeliveryStatus.SENT,
                true,
                List.of(),
                List.of(),
                null,
                null);
    }
}
