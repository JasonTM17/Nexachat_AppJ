package com.nexachat.feature.invite.viewmodel;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;
import dagger.hilt.android.lifecycle.HiltViewModel;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import java.util.ArrayList;
import java.util.Optional;
import javax.inject.Inject;
import com.nexachat.feature.invite.dto.InviteLinkRequest;
import com.nexachat.feature.invite.dto.InviteLinkResponse;
import com.nexachat.feature.invite.dto.JoinRequestResponse;
import com.nexachat.feature.invite.model.InviteApiException;
import com.nexachat.feature.invite.model.InviteFailure;
import com.nexachat.feature.invite.model.InviteLinkParser;
import com.nexachat.feature.invite.repository.InviteRepository;
/** Coordinates administrator link settings and pending join requests. */
@HiltViewModel
public final class InviteManageViewModel extends ViewModel {
    private final InviteRepository repository;
    private final MutableLiveData<InviteManageUiState> mutableState =
            new MutableLiveData<>(InviteManageUiState.initial());
    private final CompositeDisposable disposables = new CompositeDisposable();
    @Nullable private String conversationId;

    @Inject
    public InviteManageViewModel(@NonNull InviteRepository repository) {
        this.repository = repository;
    }

    public LiveData<InviteManageUiState> getState() {
        return mutableState;
    }

    public void load(@NonNull String id) {
        if (id.isBlank()) {
            return;
        }
        InviteManageUiState state = current();
        if (id.equals(conversationId) && (state.isLoading() || state.isLoaded())) {
            return;
        }
        disposables.clear();
        conversationId = id;
        mutableState.setValue(InviteManageUiState.initial());
        loadInviteData(id);
    }

    private void loadInviteData(String id) {
        InviteManageUiState state = current();
        disposables.add(Single.zip(
                        repository.getActiveLink(id).materialize(),
                        repository.listPendingRequests(id).materialize(),
                        (link, requests) -> {
                            Throwable error = link.isOnError() ? link.getError() : requests.getError();
                            if (error != null && !state.isLoaded()) {
                                return state.withFailure(failureOf(error));
                            }
                            // A failed queue read must not restore a link that just expired.
                            InviteManageUiState loaded = state.withLoaded(
                                    link.isOnError() ? Optional.ofNullable(state.getLink()) : link.getValue(),
                                    requests.isOnError() ? state.getRequests() : requests.getValue());
                            return error == null ? loaded : loaded.withFailure(failureOf(error));
                        })
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(mutableState::setValue, this::showFailure));
    }

    public void createOrRotate(
            @Nullable String expiresAt,
            @Nullable Integer maxUses,
            boolean requiresApproval) {
        String id = conversationId;
        if (id == null || !current().isLoaded() || current().isBusy()) {
            return;
        }
        mutableState.setValue(current().withBusy(true));
        disposables.add(repository.createOrRotateLink(
                        id, new InviteLinkRequest(expiresAt, maxUses, requiresApproval))
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(this::onLinkCreated, this::showFailure));
    }

    public void setRequiresApproval(boolean enabled) {
        InviteLinkResponse link = current().getLink();
        String id = conversationId;
        if (id == null || !current().isLoaded() || link == null
                || link.requiresApproval == enabled || current().isBusy()) {
            return;
        }
        mutableState.setValue(current().withBusy(true));
        disposables.add(repository.updateApproval(id, enabled)
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(response -> mutableState.setValue(
                                current().withLink(response, current().getShareUrl())),
                        this::showFailure));
    }

    public void revoke() {
        String id = conversationId;
        if (id == null || !current().isLoaded() || current().getLink() == null || current().isBusy()) {
            return;
        }
        mutableState.setValue(current().withBusy(true));
        disposables.add(repository.revokeLink(id)
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(() -> mutableState.setValue(current().withLink(null, null)),
                        this::showFailure));
    }

    public void approve(@NonNull String requestId) {
        review(requestId, true);
    }

    public void reject(@NonNull String requestId) {
        review(requestId, false);
    }

    public void refreshRequests() {
        String id = conversationId;
        if (id == null || !current().isLoaded() || current().isBusy()) {
            return;
        }
        mutableState.setValue(current().withBusy(true));
        loadInviteData(id);
    }

    public void dismissFailure() {
        mutableState.setValue(current().clearFailure());
    }

    private void review(String requestId, boolean approve) {
        String id = conversationId;
        if (id == null || !current().isLoaded() || current().isBusy()) {
            return;
        }
        mutableState.setValue(current().withBusy(true));
        Completable action = approve
                ? repository.approveRequest(id, requestId)
                : repository.rejectRequest(id, requestId);
        disposables.add(action.observeOn(AndroidSchedulers.mainThread())
                .subscribe(() -> onReviewed(id, requestId, approve), this::showFailure));
    }

    private void onReviewed(String id, String requestId, boolean approved) {
        // The decision succeeded even if the subsequent refresh loses connectivity.
        ArrayList<JoinRequestResponse> remaining = new ArrayList<>(current().getRequests());
        remaining.removeIf(request -> requestId.equals(request.id));
        mutableState.setValue(current().withRequests(remaining).withBusy(true));
        if (approved) {
            loadInviteData(id);
            return;
        }
        disposables.add(repository.listPendingRequests(id)
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(requests -> mutableState.setValue(current().withRequests(requests)),
                        this::showFailure));
    }

    private void onLinkCreated(InviteLinkResponse response) {
        Optional<String> shareUrl = InviteLinkParser.shareUrl(response.token);
        if (shareUrl.isEmpty()) {
            showFailure(new InviteApiException(InviteFailure.UNKNOWN));
            return;
        }
        mutableState.setValue(current().withLink(response, shareUrl.get()));
    }

    private void showFailure(Throwable error) {
        mutableState.setValue(current().withFailure(failureOf(error)));
    }

    private static InviteFailure failureOf(Throwable error) {
        return error instanceof InviteApiException inviteError
                ? inviteError.getFailure()
                : InviteFailure.UNKNOWN;
    }

    private InviteManageUiState current() {
        InviteManageUiState current = mutableState.getValue();
        return current == null ? InviteManageUiState.initial() : current;
    }

    @Override
    protected void onCleared() {
        disposables.clear();
    }
}
