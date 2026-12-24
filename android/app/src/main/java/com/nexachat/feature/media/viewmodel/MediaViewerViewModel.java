package com.nexachat.feature.media.viewmodel;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.SavedStateHandle;
import androidx.lifecycle.ViewModel;
import com.nexachat.core.common.ApiError;
import com.nexachat.core.common.Result;
import com.nexachat.core.network.dto.AttachmentDto;
import com.nexachat.data.repository.AttachmentRepository;
import dagger.hilt.android.lifecycle.HiltViewModel;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.UnaryOperator;
import javax.inject.Inject;
import com.nexachat.feature.media.model.MediaViewerItem;
/**
 * Viewer state derived from navigation arguments ({@code mediaItems} + {@code initialIndex} or
 * legacy single-attachment args) and authenticated cache downloads: images stream through Glide,
 * while non-image media resolves into a cache file map preserved across swipes.
 */
@HiltViewModel
public final class MediaViewerViewModel extends ViewModel {

    private final AttachmentRepository attachmentRepository;
    private final SavedStateHandle savedStateHandle;
    private final CompositeDisposable disposables = new CompositeDisposable();
    private final MutableLiveData<UiState> mutableUiState;
    private final List<MediaViewerItem> pages;
    private final MutableLiveData<List<MediaViewerItem>> pagesLiveData;
    private final Map<String, Result<File>> fileCache = new HashMap<>();
    private final Map<String, Boolean> inFlight = new HashMap<>();
    private int currentIndex;
    private UiState currentState;

    @Inject
    public MediaViewerViewModel(
            SavedStateHandle savedStateHandle,
            AttachmentRepository attachmentRepository) {
        this.attachmentRepository =
                Objects.requireNonNull(attachmentRepository, "attachmentRepository");
        this.savedStateHandle = savedStateHandle;
        ArrayList<MediaViewerItem> argItems = savedStateHandle.get("mediaItems");
        if (argItems != null && !argItems.isEmpty()) {
            this.pages = List.copyOf(argItems);
            Integer savedIndex = savedStateHandle.get("viewerIndex");
            Integer requestedIndex = savedIndex != null
                    ? savedIndex : savedStateHandle.get("initialIndex");
            int idx = requestedIndex == null ? 0 : requestedIndex;
            this.currentIndex = Math.max(0, Math.min(this.pages.size() - 1, idx));
        } else {
            String displayName = nonBlank(savedStateHandle.get("name"));
            String mimeType = nonBlank(savedStateHandle.get("mime"));
            String attachmentId = Objects.requireNonNullElse(
                    savedStateHandle.<String>get("attachmentId"), "");
            String senderName = nonBlank(savedStateHandle.get("sender"));
            Long sentAt = savedStateHandle.get("sentAt");
            this.pages = List.of(new MediaViewerItem(
                    attachmentId, displayName, mimeType, senderName,
                    sentAt == null ? 0L : sentAt));
            this.currentIndex = 0;
        }
        this.pagesLiveData = new MutableLiveData<>(this.pages);
        MediaViewerItem active = this.pages.get(this.currentIndex);
        boolean isImage = isImageMime(active.getMimeType());
        currentState = new UiState(
                active.getAttachmentId(), active.getDisplayName(), active.getMimeType(),
                isImage, !isImage, null, null,
                active.getSenderName(), active.getSentAtEpochMs());
        mutableUiState = new MutableLiveData<>(currentState);
        if (!isImage) {
            downloadItem(active, false);
        }
    }

    public LiveData<UiState> getUiState() {
        return mutableUiState;
    }

    @NonNull
    public LiveData<List<MediaViewerItem>> getPages() {
        return pagesLiveData;
    }

    public synchronized int getCurrentIndex() {
        return currentIndex;
    }

    public void selectPage(int index) {
        MediaViewerItem selected;
        synchronized (this) {
            if (index < 0 || index >= pages.size()) {
                return;
            }
            if (index == currentIndex) {
                return;
            }
            currentIndex = index;
            savedStateHandle.set("viewerIndex", index);
            selected = pages.get(index);
            publishStateForItem(selected);
        }
        if (!isImageMime(selected.getMimeType())) {
            downloadItem(selected, false);
        }
    }

    @Nullable
    public synchronized Result<File> cachedResultFor(@NonNull String attachmentId) {
        return fileCache.get(attachmentId);
    }

    /** Retry hook for the error state — re-runs the same authorized download. */
    public void reload() {
        UiState state = currentState();
        if (state.isImage() || state.isLoading()) {
            return;
        }
        MediaViewerItem active;
        synchronized (this) {
            active = pages.get(currentIndex);
        }
        downloadItem(active, true);
    }

    private void downloadItem(@NonNull MediaViewerItem item, boolean force) {
        String id = item.getAttachmentId();
        synchronized (this) {
            if (!force && fileCache.get(id) instanceof Result.Success<?>) {
                if (id.equals(currentState.getAttachmentId())) {
                    publishStateForItem(item);
                }
                return;
            }
            if (Boolean.TRUE.equals(inFlight.get(id))) {
                return;
            }
            inFlight.put(id, Boolean.TRUE);
            if (id.equals(currentState.getAttachmentId())) {
                updateState(current -> current.withLoading(true).withError(null));
            }
        }
        disposables.add(attachmentRepository.downloadToCache(id, item.getDisplayName())
                .subscribeOn(Schedulers.io())
                .subscribe(
                        result -> onItemDownloaded(item, result),
                        error -> onItemDownloaded(
                                item, Result.failure(new ApiError.Network(error.getMessage())))));
    }

    private synchronized void onItemDownloaded(
            @NonNull MediaViewerItem item, @NonNull Result<File> result) {
        String id = item.getAttachmentId();
        inFlight.remove(id);
        fileCache.put(id, result);
        if (id.equals(currentState.getAttachmentId())) {
            if (result instanceof Result.Success<?> success) {
                updateState(current -> current.withLoading(false)
                        .withFile((File) success.getValue())
                        .withError(null));
            } else {
                updateState(current -> current.withLoading(false)
                        .withError(((Result.Failure<?>) result).getError()));
            }
        }
    }

    private synchronized void publishStateForItem(@NonNull MediaViewerItem item) {
        boolean isImage = isImageMime(item.getMimeType());
        Result<File> cached = fileCache.get(item.getAttachmentId());
        File file = cached instanceof Result.Success<?> ok ? (File) ok.getValue() : null;
        ApiError err = cached instanceof Result.Failure<?> fail ? fail.getError() : null;
        boolean loading = !isImage && file == null && err == null;
        currentState = new UiState(
                item.getAttachmentId(),
                item.getDisplayName(),
                item.getMimeType(),
                isImage,
                loading,
                file,
                err,
                item.getSenderName(),
                item.getSentAtEpochMs());
        mutableUiState.postValue(currentState);
    }

    private static boolean isImageMime(@Nullable String mimeType) {
        return mimeType != null && mimeType.startsWith(AttachmentDto.MIME_PREFIX_IMAGE);
    }

    private synchronized UiState currentState() {
        return currentState;
    }

    private synchronized void updateState(UnaryOperator<UiState> reducer) {
        currentState = Objects.requireNonNull(reducer.apply(currentState), "state");
        mutableUiState.postValue(currentState);
    }

    private static String nonBlank(@Nullable String value) {
        if (value == null) {
            return null;
        }
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            if (!Character.isWhitespace(character) && !Character.isSpaceChar(character)) {
                return value;
            }
        }
        return null;
    }

    @Override
    protected void onCleared() {
        disposables.clear();
    }

    /** Immutable render state for the active page of the media viewer. */
    public static final class UiState {

        private final String attachmentId;
        @Nullable private final String displayName;
        @Nullable private final String mimeType;
        private final boolean image;
        private final boolean loading;
        @Nullable private final File file;
        @Nullable private final ApiError error;
        @Nullable private final String senderName;
        private final long sentAtEpochMs;

        public UiState() {
            this("", null, null, false, true, null, null, null, 0L);
        }

        private UiState(
                String attachmentId,
                @Nullable String displayName,
                @Nullable String mimeType,
                boolean image,
                boolean loading,
                @Nullable File file,
                @Nullable ApiError error,
                @Nullable String senderName,
                long sentAtEpochMs) {
            this.attachmentId = Objects.requireNonNull(attachmentId, "attachmentId");
            this.displayName = displayName;
            this.mimeType = mimeType;
            this.image = image;
            this.loading = loading;
            this.file = file;
            this.error = error;
            this.senderName = senderName;
            this.sentAtEpochMs = sentAtEpochMs;
        }

        public String getAttachmentId() { return attachmentId; }
        @Nullable public String getDisplayName() { return displayName; }
        @Nullable public String getMimeType() { return mimeType; }
        public boolean isImage() { return image; }
        public boolean isLoading() { return loading; }
        public boolean getLoading() { return loading; }
        @Nullable public File getFile() { return file; }
        @Nullable public ApiError getError() { return error; }
        @Nullable public String getSenderName() { return senderName; }
        public long getSentAtEpochMs() { return sentAtEpochMs; }

        /** True for image/video attachments that present sender/time chrome. */
        public boolean isVisualMedia() {
            return image || (mimeType != null
                    && mimeType.startsWith(AttachmentDto.MIME_PREFIX_VIDEO));
        }

        public UiState withLoading(boolean value) {
            return new UiState(attachmentId, displayName, mimeType, image, value, file, error,
                    senderName, sentAtEpochMs);
        }

        public UiState withFile(@Nullable File value) {
            return new UiState(attachmentId, displayName, mimeType, image, loading, value, error,
                    senderName, sentAtEpochMs);
        }

        public UiState withError(@Nullable ApiError value) {
            return new UiState(attachmentId, displayName, mimeType, image, loading, file, value,
                    senderName, sentAtEpochMs);
        }

        @Override
        public boolean equals(Object other) {
            if (!(other instanceof UiState that)) {
                return false;
            }
            return image == that.image
                    && loading == that.loading
                    && sentAtEpochMs == that.sentAtEpochMs
                    && attachmentId.equals(that.attachmentId)
                    && Objects.equals(displayName, that.displayName)
                    && Objects.equals(mimeType, that.mimeType)
                    && Objects.equals(file, that.file)
                    && Objects.equals(error, that.error)
                    && Objects.equals(senderName, that.senderName);
        }

        @Override
        public int hashCode() {
            return Objects.hash(attachmentId, displayName, mimeType, image, loading, file, error,
                    senderName, sentAtEpochMs);
        }

        @Override
        public String toString() {
            return "UiState(attachmentId=" + attachmentId
                    + ", displayName=" + displayName
                    + ", mimeType=" + mimeType
                    + ", isImage=" + image
                    + ", loading=" + loading
                    + ", file=" + file
                    + ", error=" + error
                    + ", senderName=" + senderName
                    + ", sentAtEpochMs=" + sentAtEpochMs + ")";
        }
    }
}
