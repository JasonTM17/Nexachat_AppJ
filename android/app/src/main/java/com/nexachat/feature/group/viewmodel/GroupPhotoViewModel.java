package com.nexachat.feature.group.viewmodel;

import android.content.Context;
import android.os.Build;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.SavedStateHandle;
import androidx.lifecycle.ViewModel;
import com.nexachat.core.common.Result;
import com.nexachat.data.repository.AttachmentRepository;
import com.nexachat.data.support.ChatMessage;
import com.nexachat.data.support.SessionOperationTracker;
import com.nexachat.feature.chat.viewmodel.ChatViewModel;
import com.nexachat.feature.media.service.MediaGalleryExporter;
import dagger.hilt.android.lifecycle.HiltViewModel;
import dagger.hilt.android.qualifiers.ApplicationContext;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.io.File;
import java.io.IOException;
import java.util.List;
import javax.inject.Inject;
import com.nexachat.feature.group.dto.GroupInfoDto;
import com.nexachat.feature.group.model.GroupPhotoPolicy;
import com.nexachat.feature.group.repository.GroupInfoRepository;
/** Never keep a positive save preference across chat opens, permission changes or account switches. */
@HiltViewModel
public final class GroupPhotoViewModel extends ViewModel {
    private final Context context;
    private final String conversationId;
    private final GroupInfoRepository groups;
    private final AttachmentRepository attachments;
    private final SessionOperationTracker operations;
    private final long generation;
    private final CompositeDisposable work = new CompositeDisposable();
    private final MutableLiveData<Boolean> failed = new MutableLiveData<>(false);
    private volatile GroupPhotoPolicy policy;
    private volatile List<ChatMessage> visible = List.of();

    @Inject
    public GroupPhotoViewModel(SavedStateHandle state, @ApplicationContext Context context,
                               GroupInfoRepository groups, AttachmentRepository attachments,
                               SessionOperationTracker operations) {
        this.context = context;
        conversationId = state.get("conversationId");
        this.groups = groups;
        this.attachments = attachments;
        this.operations = operations;
        generation = operations.currentGeneration();
    }

    public LiveData<Boolean> failed() { return failed; }
    public void acknowledgeError() { failed.setValue(false); }

    public void onVisible(ChatViewModel.UiState state) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || conversationId == null
                || !operations.isCurrent(generation) || !state.isGroup()) {
            onHidden();
            return;
        }
        if (state.isLoading()) return;
        boolean restricted = state.isE2eeEnabled() || state.getDisappearingSeconds() != 0;
        if (policy == null) policy = new GroupPhotoPolicy(conversationId, System.currentTimeMillis());
        else if (!restricted && visible == state.getMessages()) return;
        GroupPhotoPolicy active = policy;
        visible = restricted ? List.of() : state.getMessages();
        List<GroupPhotoPolicy.Photo> incoming = active.accept(state.getMessages(), restricted);
        if (incoming.isEmpty()) return;
        Completable save = groups.load(conversationId)
                // Fail closed if the server cannot confirm current membership and opt-in.
                .onErrorReturnItem(new GroupInfoDto())
                .flatMapCompletable(info -> "ALWAYS".equals(info.savePhotos)
                        ? Flowable.fromIterable(incoming)
                                .concatMapCompletable(photo -> save(active, photo))
                        : Completable.complete());
        work.add(operations.trackCancellable(save).subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(() -> {}, error -> {
                    if (policy == active && operations.isCurrent(generation)) failed.setValue(true);
                }));
    }

    private Completable save(GroupPhotoPolicy active, GroupPhotoPolicy.Photo photo) {
        if (!canSave(active, photo)) return Completable.complete();
        return attachments.downloadToCache(photo.id(), photo.name())
                .observeOn(Schedulers.io())
                .flatMapCompletable(result -> Completable.fromAction(() -> {
                    if (!canSave(active, photo)) return;
                    if (!(result instanceof Result.Success<?> ok && ok.getValue() instanceof File file)
                            || !MediaGalleryExporter.saveToGalleryOnIo(context, file, photo.mime(), photo.name())) {
                        throw new IOException("Could not save group photo");
                    }
                }));
    }

    private boolean canSave(GroupPhotoPolicy active, GroupPhotoPolicy.Photo photo) {
        return active == policy && operations.isCurrent(generation) && active.available(photo, visible);
    }

    public void onHidden() {
        policy = null;
        visible = List.of();
        work.clear();
    }

    @Override protected void onCleared() {
        onHidden();
    }
}
