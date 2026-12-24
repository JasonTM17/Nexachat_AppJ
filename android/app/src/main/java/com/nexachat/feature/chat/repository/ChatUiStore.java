package com.nexachat.feature.chat.repository;

import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import com.nexachat.core.common.ApiError;
import com.nexachat.feature.chat.viewmodel.ChatViewModel.ErrorOperation;
import com.nexachat.feature.chat.viewmodel.ChatViewModel.UiState;
import java.util.function.UnaryOperator;
/** Single main-thread owner of immutable timeline snapshots shared by the chat controllers. */
public final class ChatUiStore {
    private final MutableLiveData<UiState> mutableUiState;

    public ChatUiStore(UiState initial) {
        mutableUiState = new MutableLiveData<>(initial);
    }

    public LiveData<UiState> state() {
        return mutableUiState;
    }

    public UiState current() {
        UiState state = mutableUiState.getValue();
        return state == null ? new UiState() : state;
    }

    public void update(UnaryOperator<UiState> transform) {
        mutableUiState.setValue(transform.apply(current()));
    }

    public void surfaceStreamFailure(Throwable error) {
        update(state -> state.withError(toApiError(error)));
    }

    public void clearError(
            ErrorOperation operation, @Nullable Long oldestSequence, @Nullable String clientMessageId) {
        update(state -> state.withoutErrorIf(operation, oldestSequence, clientMessageId));
    }

    public static ApiError toApiError(Throwable error) {
        return new ApiError.Network(error.getMessage());
    }
}
