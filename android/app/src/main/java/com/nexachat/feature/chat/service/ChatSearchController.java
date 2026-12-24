package com.nexachat.feature.chat.service;

import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import com.nexachat.core.common.ApiError;
import com.nexachat.core.common.Result;
import com.nexachat.core.network.api.MessageApi;
import com.nexachat.data.support.ChatMessage;
import com.nexachat.data.repository.MessageRepository;
import com.nexachat.data.model.MessageSearchResult;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.disposables.Disposable;
import io.reactivex.rxjava3.disposables.SerialDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.UnaryOperator;
import com.nexachat.feature.chat.model.ChatPages;
import com.nexachat.feature.chat.model.ChatSearchState;
/** Debounces one conversation's queries and retains a pagination cursor only for that query. */
public final class ChatSearchController {
    public static final int MIN_SEARCH_CHARS = 2;
    public static final long SEARCH_DEBOUNCE_MS = 300L;
    public static final int SEARCH_PAGE_SIZE = MessageApi.DEFAULT_SEARCH_LIMIT;

    private final String conversationId;
    private final MessageRepository messageRepository;
    private final MutableLiveData<ChatSearchState> mutableSearchState =
            new MutableLiveData<>(new ChatSearchState());
    private final SerialDisposable searchDisposable = new SerialDisposable();
    private final AtomicLong searchGeneration = new AtomicLong();
    private long searchCursor = -1L;

    public ChatSearchController(String conversationId, MessageRepository repository) {
        this.conversationId = conversationId;
        this.messageRepository = repository;
    }

    public void dispose() {
        searchDisposable.dispose();
    }

    public LiveData<ChatSearchState> state() {
        return mutableSearchState;
    }

    public void search(String query) {
        long generation = searchGeneration.incrementAndGet();
        searchDisposable.set(Disposable.empty());
        searchCursor = -1L;
        String trimmed = query.trim();
        // A debounced query is pending. Only a response can establish an empty result.
        boolean ready = trimmed.length() >= MIN_SEARCH_CHARS;
        mutableSearchState.setValue(new ChatSearchState(query, ready, List.of(), false, null));
        if (!ready) return;
        searchDisposable.set(Flowable.timer(
                        SEARCH_DEBOUNCE_MS, TimeUnit.MILLISECONDS, Schedulers.computation())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(ignored -> performSearch(trimmed, null, false, generation),
                        this::setSearchError));
    }

    public void loadMoreSearch() {
        ChatSearchState state = currentSearchState();
        if (state.isLoading() || !state.getHasMore() || searchCursor < 0L) {
            return;
        }
        String query = state.getQuery().trim();
        if (query.length() < MIN_SEARCH_CHARS) {
            return;
        }
        long generation = searchGeneration.incrementAndGet();
        searchDisposable.set(Disposable.empty());
        performSearch(query, searchCursor, true, generation);
    }

    public void clearSearch() {
        searchGeneration.incrementAndGet();
        searchDisposable.set(Disposable.empty());
        searchCursor = -1L;
        mutableSearchState.setValue(new ChatSearchState());
    }

    private void performSearch(
            String query, @Nullable Long beforeSeq, boolean append, long generation) {
        if (generation != searchGeneration.get()) return;
        if (append) updateSearchState(state -> state.withLoading(true, null));
        Single<Result<MessageSearchResult>> request = messageRepository.searchMessages(
                        conversationId, query, beforeSeq, SEARCH_PAGE_SIZE)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread());
        searchDisposable.set(request.subscribe(
                result -> {
                    if (searchGeneration.get() != generation
                            || !currentSearchState().getQuery().trim().equals(query)) {
                        return;
                    }
                    if (result instanceof Result.Success<?> success
                            && success.getValue() instanceof MessageSearchResult page) {
                        ChatSearchState current = currentSearchState();
                        List<ChatMessage> merged = append
                                ? ChatPages.mergeSearchResults(current.getResults(), page.getItems())
                                : page.getItems();
                        Long next = page.getNextBeforeSeq();
                        if (next == null) {
                            next = ChatPages.minimumSequence(page.getItems());
                        }
                        searchCursor = next == null ? -1L : next;
                        updateSearchState(state -> state.withResults(merged, page.getHasMore()));
                    } else if (result instanceof Result.Failure<?> failure) {
                        updateSearchState(state -> state.withError(failure.getError()));
                    }
                }, error -> {
                    if (searchGeneration.get() == generation) {
                        setSearchError(error);
                    }
                }));
    }

    private void setSearchError(Throwable error) {
        updateSearchState(state -> state.withError(new ApiError.Network(error.getMessage())));
    }

    private ChatSearchState currentSearchState() {
        ChatSearchState state = mutableSearchState.getValue();
        return state == null ? new ChatSearchState() : state;
    }

    private void updateSearchState(UnaryOperator<ChatSearchState> transform) {
        mutableSearchState.setValue(transform.apply(currentSearchState()));
    }
}
