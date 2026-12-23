package com.nexachat.feature.chat;

import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import com.nexachat.core.common.ApiError;
import com.nexachat.feature.chat.ChatViewModel.ErrorOperation;
import com.nexachat.feature.chat.ChatViewModel.UiState;
import java.util.function.UnaryOperator;

/** Single main-thread owner of immutable timeline snapshots shared by the chat controllers. */
final class ChatUiStore {
    private final MutableLiveData<UiState> mutableUiState;

    ChatUiStore(UiState initial) {
        mutableUiState = new MutableLiveData<>(initial);
    }

    LiveData<UiState> state() {
        return mutableUiState;
    }

    UiState current() {
        UiState state = mutableUiState.getValue();
        return state == null ? new UiState() : state;
    }

    void update(UnaryOperator<UiState> transform) {
        mutableUiState.setValue(transform.apply(current()));
    }

    void surfaceStreamFailure(Throwable error) {
        update(state -> state.withError(toApiError(error)));
    }

    void clearError(
            ErrorOperation operation, @Nullable Long oldestSequence, @Nullable String clientMessageId) {
        update(state -> state.withoutErrorIf(operation, oldestSequence, clientMessageId));
    }

    static ApiError toApiError(Throwable error) {
        return new ApiError.Network(error.getMessage());
    }
}
