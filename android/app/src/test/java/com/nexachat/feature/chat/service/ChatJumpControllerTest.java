package com.nexachat.feature.chat.service;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import androidx.arch.core.executor.testing.InstantTaskExecutorRule;
import com.nexachat.data.support.MessageJump;
import com.nexachat.data.repository.MessageRepository;
import io.reactivex.rxjava3.android.plugins.RxAndroidPlugins;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.plugins.RxJavaPlugins;
import io.reactivex.rxjava3.schedulers.Schedulers;
import io.reactivex.rxjava3.subjects.SingleSubject;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import com.nexachat.feature.chat.repository.ChatUiStore;
import com.nexachat.feature.chat.viewmodel.ChatViewModel;
public final class ChatJumpControllerTest {
    @Rule public final InstantTaskExecutorRule instantTaskExecutorRule = new InstantTaskExecutorRule();

    private final CompositeDisposable lifetime = new CompositeDisposable();
    private final SingleSubject<MessageJump> timeline = SingleSubject.create();
    private final SingleSubject<MessageJump> citation = SingleSubject.create();
    private ChatJumpController jumps;
    private ChatUiStore ui;

    @Before
    public void setUp() {
        RxJavaPlugins.setIoSchedulerHandler(ignored -> Schedulers.trampoline());
        RxAndroidPlugins.setInitMainThreadSchedulerHandler(ignored -> Schedulers.trampoline());
        RxAndroidPlugins.setMainThreadSchedulerHandler(ignored -> Schedulers.trampoline());
        MessageRepository messages = mock(MessageRepository.class);
        when(messages.loadUntilLoaded("chat", "pin", MessageRepository.MAX_JUMP_PAGES))
                .thenReturn(timeline);
        when(messages.loadUntilLoaded("chat", "source", 8L, MessageRepository.MAX_JUMP_PAGES))
                .thenReturn(citation);
        ui = new ChatUiStore(new ChatViewModel.UiState());
        jumps = new ChatJumpController("chat", messages, ui, lifetime);
    }

    @After
    public void tearDown() {
        lifetime.clear();
        RxAndroidPlugins.reset();
        RxJavaPlugins.reset();
    }

    @Test
    public void clearingSharedLifetimeCancelsBothLoadsWithoutPublishing() {
        jumps.jumpToMessage("pin", null);
        jumps.jumpToCitation("source", 8L);
        assertTrue(timeline.hasObservers());
        assertTrue(citation.hasObservers());
        assertEquals(Boolean.TRUE, jumps.getJumpInFlight().getValue());

        lifetime.clear();

        assertFalse(timeline.hasObservers());
        assertFalse(citation.hasObservers());
        assertEquals(Boolean.FALSE, jumps.getJumpInFlight().getValue());
        timeline.onSuccess(MessageJump.NotFound.INSTANCE);
        citation.onSuccess(MessageJump.Found.INSTANCE);
        assertNull(jumps.getJumpTargets().getValue());
        assertNull(jumps.getCitationJumps().getValue());
        assertNull(ui.current().getError());
    }

    @Test
    public void latestJumpKeepsNewDraftAndIgnoresLateCitationFailure() {
        jumps.jumpToCitation("source", 8L);
        jumps.jumpToMessage("pin", null);
        ui.update(state -> state.withInput("new draft"));

        timeline.onSuccess(MessageJump.Found.INSTANCE);
        assertEquals("pin", jumps.getJumpTargets().getValue().consume());
        assertEquals(Boolean.TRUE, jumps.getJumpInFlight().getValue());
        citation.onError(new IllegalStateException("stale"));

        assertEquals(Boolean.FALSE, jumps.getJumpInFlight().getValue());
        assertNull(jumps.getCitationJumps().getValue());
        assertNull(ui.current().getError());
        assertEquals("new draft", ui.current().getInput());
    }
}
