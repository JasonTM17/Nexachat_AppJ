package com.nexachat.feature.feed.viewmodel;

import android.net.Uri;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;
import dagger.hilt.android.lifecycle.HiltViewModel;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import javax.inject.Inject;
import com.nexachat.feature.feed.model.FeedRules;
import com.nexachat.feature.feed.model.FeedSyncBus;
import com.nexachat.feature.feed.repository.FeedRepository;
/**
 * One post draft (or edit): text, 1-10 photos OR 1 MP4 video, runtime videoUploadsEnabled
 * flag check, and retry-safe media ID caching so retrying after a network error does not
 * re-upload media or duplicate posts.
 */
@HiltViewModel
public final class PostComposeViewModel extends ViewModel {

    public static final int MAX_IMAGES_PER_POST = 10;

    /** What the screen has to tell the user after a submit attempt. */
    public enum Outcome {
        POSTED,
        EDITED,
        FAILED,
        RESTRICTED_FAILED,
        RATE_LIMITED,
        IMAGE_FAILED,
        VIDEO_FAILED,
        VIDEO_DISABLED,
        VIDEO_TOO_LARGE,
        VIDEO_INVALID_TYPE
    }

    /** One immutable snapshot of the draft. */
    public static final class UiState {
        private final String body;
        @Nullable private final Uri image;
        private final List<Uri> images;
        @Nullable private final Uri video;
        private final boolean busy;
        private final boolean canSubmit;
        private final int length;
        private final boolean videoUploadsEnabled;
        private final boolean editMode;
        private final int uploadProgressPercent;

        public UiState(String body, @Nullable Uri image, boolean busy, boolean canSubmit, int length) {
            this(body, image == null ? List.of() : List.of(image), null, busy, canSubmit, length, true, false, -1);
        }

        public UiState(
                String body,
                @Nullable Uri image,
                @Nullable Uri video,
                boolean busy,
                boolean canSubmit,
                int length,
                boolean videoUploadsEnabled,
                boolean editMode) {
            this(body, image == null ? List.of() : List.of(image), video, busy, canSubmit, length,
                    videoUploadsEnabled, editMode, -1);
        }

        public UiState(
                String body,
                @Nullable Uri image,
                @Nullable Uri video,
                boolean busy,
                boolean canSubmit,
                int length,
                boolean videoUploadsEnabled,
                boolean editMode,
                int uploadProgressPercent) {
            this(body, image == null ? List.of() : List.of(image), video, busy, canSubmit, length,
                    videoUploadsEnabled, editMode, uploadProgressPercent);
        }

        public UiState(
                String body,
                @NonNull List<Uri> images,
                @Nullable Uri video,
                boolean busy,
                boolean canSubmit,
                int length,
                boolean videoUploadsEnabled,
                boolean editMode,
                int uploadProgressPercent) {
            this.body = body;
            this.images = List.copyOf(images);
            this.image = this.images.isEmpty() ? null : this.images.get(0);
            this.video = video;
            this.busy = busy;
            this.canSubmit = canSubmit;
            this.length = length;
            this.videoUploadsEnabled = videoUploadsEnabled;
            this.editMode = editMode;
            this.uploadProgressPercent = uploadProgressPercent;
        }

        @NonNull public String getBody() { return body; }

        @Nullable public Uri getImage() { return image; }

        @NonNull public List<Uri> getImages() { return images; }

        @Nullable public Uri getVideo() { return video; }

        public boolean isBusy() { return busy; }

        public boolean canSubmit() { return canSubmit; }

        /** Characters counted against {@link FeedRules#MAX_POST_LENGTH}. */
        public int getLength() { return length; }

        public boolean isVideoUploadsEnabled() { return videoUploadsEnabled; }

        public boolean isEditMode() { return editMode; }

        /** 0..100 while media upload/transcoding is running; -1 otherwise. */
        public int getUploadProgressPercent() { return uploadProgressPercent; }
    }

    private final FeedRepository repository;
    private final FeedSyncBus syncBus;
    private final CompositeDisposable disposables = new CompositeDisposable();
    private final MutableLiveData<UiState> uiState = new MutableLiveData<>(
            new UiState("", List.of(), null, false, false, 0, true, false, -1));
    private final MutableLiveData<Outcome> outcome = new MutableLiveData<>();
    private String clientPostId = UUID.randomUUID().toString();
    private FeedRepository.Audience audience = FeedRepository.Audience.EVERYONE;
    @Nullable private String editPostId;
    @Nullable private String initialEditBody;
    private final Map<Uri, String> uploadedImageIds = new LinkedHashMap<>();
    @Nullable private Uri uploadedVideoUri;
    @Nullable private String uploadedVideoId;

    @VisibleForTesting
    public PostComposeViewModel(@NonNull FeedRepository repository) {
        this(repository, new FeedSyncBus());
    }

    @Inject
    public PostComposeViewModel(
            @NonNull FeedRepository repository, @NonNull FeedSyncBus syncBus) {
        this.repository = Objects.requireNonNull(repository, "repository");
        this.syncBus = Objects.requireNonNull(syncBus, "syncBus");
        refreshVideoConfig();
    }

    @NonNull public LiveData<UiState> getUiState() { return uiState; }

    /** One-shot result of the last submit; consume with {@link #onOutcomeShown()}. */
    @NonNull public LiveData<Outcome> getOutcome() { return outcome; }

    /** Switches this draft into editing an existing post's body. */
    public void startEdit(@NonNull String postId, @Nullable String initialBody) {
        if (Objects.equals(editPostId, postId)) {
            return;
        }
        editPostId = postId;
        String safeBody = initialBody == null ? "" : initialBody;
        initialEditBody = safeBody;
        uploadedImageIds.clear();
        uploadedVideoUri = null;
        uploadedVideoId = null;
        UiState current = uiState.getValue();
        boolean videoEnabled = current == null || current.videoUploadsEnabled;
        uiState.setValue(new UiState(
                safeBody,
                List.of(),
                null,
                false,
                FeedRules.canSubmitEditedPost(safeBody),
                FeedRules.length(safeBody),
                videoEnabled,
                true,
                -1));
    }

    public void setBody(@Nullable String body) {
        UiState state = uiState.getValue();
        if (state == null) {
            return;
        }
        String next = body == null ? "" : body;
        boolean canSubmit = state.editMode
                ? FeedRules.canSubmitEditedPost(next)
                : FeedRules.canSubmitPost(next, !state.images.isEmpty(), state.video != null);
        uiState.setValue(new UiState(
                next,
                state.images,
                state.video,
                state.busy,
                !state.busy && canSubmit,
                FeedRules.length(next),
                state.videoUploadsEnabled,
                state.editMode,
                state.uploadProgressPercent));
    }

    public void setImage(@Nullable Uri image) {
        setImages(image == null ? List.of() : List.of(image));
    }

    public void setImages(@Nullable List<Uri> picked) {
        UiState state = uiState.getValue();
        if (state == null || state.editMode || state.busy) {
            return;
        }
        List<Uri> sanitized = new ArrayList<>();
        if (picked != null) {
            for (Uri u : picked) {
                if (u != null && !sanitized.contains(u)) {
                    sanitized.add(u);
                    if (sanitized.size() >= MAX_IMAGES_PER_POST) {
                        break;
                    }
                }
            }
        }
        if (!Objects.equals(state.images, sanitized)) {
            uploadedImageIds.keySet().retainAll(sanitized);
        }
        if (!sanitized.isEmpty()) {
            uploadedVideoUri = null;
            uploadedVideoId = null;
        }
        Uri nextVideo = !sanitized.isEmpty() ? null : state.video;
        boolean canSubmit = FeedRules.canSubmitPost(state.body, !sanitized.isEmpty(), nextVideo != null);
        uiState.setValue(new UiState(
                state.body,
                sanitized,
                nextVideo,
                state.busy,
                !state.busy && canSubmit,
                state.length,
                state.videoUploadsEnabled,
                false,
                -1));
    }

    /** Drops one selected photo by preview position and keeps the remaining selections. */
    public void removeImageAt(int index) {
        UiState state = uiState.getValue();
        if (state == null || state.editMode || state.busy) {
            return;
        }
        if (index < 0 || index >= state.images.size()) {
            return;
        }
        List<Uri> remaining = new ArrayList<>(state.images);
        remaining.remove(index);
        setImages(remaining);
    }

    /** True when leaving now would throw away text or media the user has not posted. */
    public boolean hasDraft() {
        UiState state = uiState.getValue();
        if (state == null) {
            return false;
        }
        if (!state.images.isEmpty() || state.video != null) {
            return true;
        }
        return state.editMode
                ? !Objects.equals(FeedRules.normalize(state.body), FeedRules.normalize(initialEditBody))
                : !state.body.isBlank();
    }

    public void setVideo(@Nullable Uri video) {
        UiState state = uiState.getValue();
        if (state == null || state.editMode || state.busy) {
            return;
        }
        if (!Objects.equals(state.video, video)) {
            uploadedVideoUri = null;
            uploadedVideoId = null;
        }
        if (video != null) {
            uploadedImageIds.clear();
        }
        List<Uri> nextImages = video != null ? List.of() : state.images;
        boolean canSubmit = FeedRules.canSubmitPost(state.body, !nextImages.isEmpty(), video != null);
        uiState.setValue(new UiState(
                state.body,
                nextImages,
                video,
                state.busy,
                !state.busy && canSubmit,
                state.length,
                state.videoUploadsEnabled,
                false,
                -1));
    }

    public void submit() {
        submit(audience);
    }

    public void submit(@NonNull FeedRepository.Audience selected) {
        UiState state = uiState.getValue();
        if (state == null || state.busy || !state.canSubmit) {
            return;
        }
        // Capture once before uploads. Retries cannot accidentally reuse a public post.
        if (!state.editMode && audience != selected) {
            audience = Objects.requireNonNull(selected);
            clientPostId = UUID.randomUUID().toString();
        }
        String body = FeedRules.normalize(state.body);
        if (state.editMode && editPostId != null) {
            if (body == null) {
                return;
            }
            setBusy(true);
            disposables.add(repository.editPost(editPostId, body)
                    .subscribeOn(Schedulers.io())
                    .observeOn(AndroidSchedulers.mainThread())
                    .subscribe(updated -> {
                        syncBus.publish(new FeedSyncBus.PostUpdated(updated));
                        finish(Outcome.EDITED);
                    }, error -> finish(FeedRules.isRateLimited(error)
                            ? Outcome.RATE_LIMITED
                            : Outcome.FAILED)));
            return;
        }

        setBusy(true);
        if (!state.images.isEmpty()) {
            List<Uri> targets = List.copyOf(state.images);
            setUploadProgress(0);
            disposables.add(uploadAllImagesSequentially(targets, 0, new ArrayList<>(targets.size()))
                    .observeOn(AndroidSchedulers.mainThread())
                    .subscribe(ids -> {
                        setUploadProgress(-1);
                        createPostWithImages(body, ids);
                    }, error -> finish(Outcome.IMAGE_FAILED)));
            return;
        }

        if (state.video != null) {
            if (!state.videoUploadsEnabled) {
                finish(Outcome.VIDEO_DISABLED);
                return;
            }
            if (Objects.equals(state.video, uploadedVideoUri) && uploadedVideoId != null) {
                createPost(body, null, uploadedVideoId);
                return;
            }
            Uri targetUri = state.video;
            setUploadProgress(0);
            disposables.add(repository.uploadVideo(targetUri,
                            fraction -> postUploadProgress(Math.round(fraction * 100f)))
                    .subscribeOn(Schedulers.io())
                    .observeOn(AndroidSchedulers.mainThread())
                    .subscribe(uploaded -> {
                        uploadedVideoUri = targetUri;
                        uploadedVideoId = uploaded.videoId();
                        setUploadProgress(-1);
                        createPost(body, null, uploaded.videoId());
                    }, error -> finish(mapVideoError(error))));
            return;
        }

        createPost(body, null, null);
    }

    private Single<List<String>> uploadAllImagesSequentially(
            @NonNull List<Uri> targets,
            int index,
            @NonNull List<String> accumulated) {
        if (index >= targets.size()) {
            return Single.just(List.copyOf(accumulated));
        }
        Uri target = targets.get(index);
        String cachedId = uploadedImageIds.get(target);
        if (cachedId != null) {
            accumulated.add(cachedId);
            postUploadProgress(Math.round(((index + 1f) / targets.size()) * 100f));
            return uploadAllImagesSequentially(targets, index + 1, accumulated);
        }
        return repository.uploadImage(target, fraction -> {
                    float total = (index + fraction) / targets.size();
                    postUploadProgress(Math.round(total * 100f));
                })
                .subscribeOn(Schedulers.io())
                .flatMap(uploaded -> {
                    uploadedImageIds.put(target, uploaded.imageId());
                    accumulated.add(uploaded.imageId());
                    return uploadAllImagesSequentially(targets, index + 1, accumulated);
                });
    }

    public void onOutcomeShown() {
        outcome.setValue(null);
    }

    private void refreshVideoConfig() {
        disposables.add(repository.getSocialConfig()
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(config -> {
                    UiState state = uiState.getValue();
                    if (state == null) {
                        return;
                    }
                    uiState.setValue(new UiState(
                            state.body,
                            state.images,
                            state.video,
                            state.busy,
                            state.canSubmit,
                            state.length,
                            config.videoUploadsEnabled(),
                            state.editMode,
                            state.uploadProgressPercent));
                }, ignored -> { }));
    }

    private void createPost(
            @Nullable String body, @Nullable String imageId, @Nullable String videoId) {
        createPostWithImages(body, imageId == null ? null : List.of(imageId), videoId);
    }

    private void createPostWithImages(@Nullable String body, @NonNull List<String> imageIds) {
        createPostWithImages(body, imageIds, null);
    }

    private void createPostWithImages(
            @Nullable String body, @Nullable List<String> imageIds, @Nullable String videoId) {
        String singleImageId = (imageIds != null && imageIds.size() == 1) ? imageIds.get(0) : null;
        disposables.add(repository.publishPost(body, singleImageId, imageIds, videoId, clientPostId, audience)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(post -> {
                    syncBus.publish(new FeedSyncBus.PostCreated(post));
                    finish(Outcome.POSTED);
                }, error -> {
                    if (audience == FeedRepository.Audience.EVERYONE && FeedRules.isSocialFeatureDisabled(error)) {
                        finish(Outcome.VIDEO_DISABLED);
                    } else if (FeedRules.isRateLimited(error)) {
                        finish(Outcome.RATE_LIMITED);
                    } else if (audience != FeedRepository.Audience.EVERYONE) {
                        // A restricted publish is never retried on the public route. Tell the
                        // user plainly instead of inviting an impossible "try again".
                        finish(Outcome.RESTRICTED_FAILED);
                    } else {
                        finish(Outcome.FAILED);
                    }
                }));
    }

    private static Outcome mapVideoError(@NonNull Throwable error) {
        if (FeedRules.isSocialFeatureDisabled(error)) {
            return Outcome.VIDEO_DISABLED;
        }
        if (FeedRules.isFileTooLarge(error)) {
            return Outcome.VIDEO_TOO_LARGE;
        }
        if (FeedRules.isMimeNotAllowed(error)) {
            return Outcome.VIDEO_INVALID_TYPE;
        }
        if (FeedRules.isRateLimited(error)) {
            return Outcome.RATE_LIMITED;
        }
        return Outcome.VIDEO_FAILED;
    }

    private void finish(Outcome result) {
        setBusy(false);
        outcome.setValue(result);
    }

    private void postUploadProgress(int percent) {
        int clamped = Math.max(0, Math.min(100, percent));
        AndroidSchedulers.mainThread().scheduleDirect(() -> {
            UiState current = uiState.getValue();
            if (current == null || !current.busy || current.uploadProgressPercent == clamped) {
                return;
            }
            setUploadProgress(clamped);
        });
    }

    private void setUploadProgress(int percent) {
        UiState current = uiState.getValue();
        if (current == null) {
            return;
        }
        uiState.setValue(new UiState(
                current.body,
                current.images,
                current.video,
                current.busy,
                current.canSubmit,
                current.length,
                current.videoUploadsEnabled,
                current.editMode,
                percent));
    }

    private void setBusy(boolean busy) {
        UiState state = uiState.getValue();
        if (state == null) {
            return;
        }
        boolean canSubmit = state.editMode
                ? FeedRules.canSubmitEditedPost(state.body)
                : FeedRules.canSubmitPost(state.body, !state.images.isEmpty(), state.video != null);
        uiState.setValue(new UiState(
                state.body,
                state.images,
                state.video,
                busy,
                !busy && canSubmit,
                state.length,
                state.videoUploadsEnabled,
                state.editMode,
                busy ? state.uploadProgressPercent : -1));
    }

    @Override
    protected void onCleared() {
        disposables.clear();
    }
}
