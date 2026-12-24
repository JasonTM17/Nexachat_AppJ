package com.nexachat.feature.safety;

import static org.junit.Assert.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import androidx.arch.core.executor.testing.InstantTaskExecutorRule;
import androidx.lifecycle.SavedStateHandle;
import com.nexachat.core.network.dto.MessageDto;
import io.reactivex.rxjava3.android.plugins.RxAndroidPlugins;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.plugins.RxJavaPlugins;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import com.nexachat.feature.safety.repository.SafetyRepository;
import com.nexachat.feature.safety.viewmodel.StarredMessagesViewModel;
public final class GroupStarsTest {
    @Rule public final InstantTaskExecutorRule instantExecutor = new InstantTaskExecutorRule();

    @Before public void setup() {
        RxJavaPlugins.setIoSchedulerHandler(ignored -> Schedulers.trampoline());
        RxAndroidPlugins.setInitMainThreadSchedulerHandler(ignored -> Schedulers.trampoline());
        RxAndroidPlugins.setMainThreadSchedulerHandler(ignored -> Schedulers.trampoline());
    }

    @After public void reset() {
        RxJavaPlugins.reset();
        RxAndroidPlugins.reset();
    }

    @Test public void scopesEveryPageAndRejectsRowsFromAnotherGroup() {
        SafetyRepository repository = mock(SafetyRepository.class);
        var first = row("one", "group");
        var other = row("two", "other");
        var third = row("three", "group");
        stub(repository, null, "group", List.of(first, other), "next");
        stub(repository, "next", "group", List.of(other, third), null);
        stub(repository, null, null, List.of(first, other), null);
        SavedStateHandle state = new SavedStateHandle();
        state.set("conversationId", "group");
        var scoped = new StarredMessagesViewModel(repository, state);
        scoped.loadMore();
        assertEquals(List.of(first, third), scoped.getUiState().getValue().getItems());
        var global = new StarredMessagesViewModel(repository);
        assertEquals(List.of(first, other), global.getUiState().getValue().getItems());
    }

    private void stub(SafetyRepository repository, String cursor, String group,
                      List<SafetyRepository.StarredMessage> rows, String next) {
        when(repository.listStarred(StarredMessagesViewModel.PAGE_SIZE, cursor, group))
                .thenReturn(Single.just(new SafetyRepository.StarredPage(rows, next)));
    }

    private SafetyRepository.StarredMessage row(String id, String group) {
        MessageDto message = mock(MessageDto.class);
        when(message.getId()).thenReturn(id);
        when(message.getConversationId()).thenReturn(group);
        return new SafetyRepository.StarredMessage("now", message);
    }
}
