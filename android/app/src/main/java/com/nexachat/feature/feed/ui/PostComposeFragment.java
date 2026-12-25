package com.nexachat.feature.feed.ui;

import android.content.Context;
import android.net.Uri;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.ViewGroup;
import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.PickVisualMediaRequest;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.navigation.fragment.NavHostFragment;
import com.bumptech.glide.Glide;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.snackbar.Snackbar;
import com.nexachat.R;
import com.nexachat.databinding.FragmentPostComposeBinding;
import com.nexachat.feature.ui.model.FormDialogs;
import dagger.hilt.android.AndroidEntryPoint;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.disposables.Disposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import com.nexachat.feature.feed.model.ComposePreviewSizing;
import com.nexachat.feature.feed.model.FeedRules;
import com.nexachat.feature.feed.repository.ComposePreviewImageSource;
import com.nexachat.feature.feed.repository.FeedRepository;
import com.nexachat.feature.feed.viewmodel.PostComposeViewModel;
/**
 * Writes or edits one public post: text up to the server limit plus one optional photo
 * or MP4 video (when {@code videoUploadsEnabled} is true).
 */
@AndroidEntryPoint
public final class PostComposeFragment extends Fragment {

    public static final String ARG_EDIT_POST_ID = "editPostId";
    public static final String ARG_EDIT_BODY = "editBody";

    private FragmentPostComposeBinding binding;
    private PostComposeViewModel viewModel;
    private boolean syncingBody;
    private OnBackPressedCallback backCallback;
    @Nullable private AlertDialog discardDialog;
    private int imagePreviewIndex;
    private final Map<Uri, ComposePreviewSizing.SourceSize> previewSizes = new HashMap<>();
    @Nullable private Uri previewUri;
    @Nullable private ComposePreviewSizing.SourceSize previewSource;
    @Nullable private Disposable previewSizeRead;
    private int previewGeneration;
    private int previewWidth;
    private final androidx.activity.result.ActivityResultLauncher<PickVisualMediaRequest> imagePicker =
            registerForActivityResult(
                    new ActivityResultContracts.PickMultipleVisualMedia(PostComposeViewModel.MAX_IMAGES_PER_POST),
                    uris -> {
                        if (uris != null && !uris.isEmpty() && viewModel != null) {
                            imagePreviewIndex = 0;
                            viewModel.setImages(uris);
                        }
                    });
    private final androidx.activity.result.ActivityResultLauncher<PickVisualMediaRequest> videoPicker =
            registerForActivityResult(
                    new ActivityResultContracts.PickVisualMedia(),
                    uri -> {
                        if (uri != null && viewModel != null) {
                            viewModel.setVideo(uri);
                        }
                    });

    public PostComposeFragment() {
        super(R.layout.fragment_post_compose);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        binding = FragmentPostComposeBinding.bind(view);
        viewModel = new ViewModelProvider(this).get(PostComposeViewModel.class);

        Bundle args = getArguments();
        String editPostId = args == null ? null : args.getString(ARG_EDIT_POST_ID);
        String editBody = args == null ? null : args.getString(ARG_EDIT_BODY);
        if (editPostId != null && !editPostId.isBlank()) {
            boolean firstInit = !Boolean.TRUE.equals(viewModel.getUiState().getValue() != null
                    && viewModel.getUiState().getValue().isEditMode());
            viewModel.startEdit(editPostId, editBody);
            if (firstInit && savedInstanceState == null && editBody != null) {
                syncingBody = true;
                binding.composeInput.setText(editBody);
                binding.composeInput.setSelection(editBody.length());
                syncingBody = false;
            }
        }

        binding.composeToolbar.setNavigationOnClickListener(ignored -> requestClose());
        backCallback = new OnBackPressedCallback(false) {
            @Override public void handleOnBackPressed() {
                requestClose();
            }
        };
        requireActivity().getOnBackPressedDispatcher().addCallback(
                getViewLifecycleOwner(), backCallback);
        FeedRepository.Audience[] choices = FeedRepository.Audience.values();
        String[] names = new String[choices.length];
        for (int i = 0; i < choices.length; i++) {
            names[i] = getString(switch (choices[i]) {
                case EVERYONE -> R.string.notes_audience_everyone;
                case FRIENDS -> R.string.notes_audience_friends;
                case ONLY_ME -> R.string.feed_only_me;
            });
        }
        android.widget.ArrayAdapter<String> audiences = new android.widget.ArrayAdapter<>(
                requireContext(), android.R.layout.simple_spinner_item, names);
        audiences.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        binding.composeAudience.setAdapter(audiences);
        binding.composeSubmit.setOnClickListener(ignored -> {
            int index = binding.composeAudience.getSelectedItemPosition();
            if (index >= 0 && index < choices.length) viewModel.submit(choices[index]);
        });
        binding.composeAddImage.setOnClickListener(ignored -> launchVisualPicker(
                imagePicker, ActivityResultContracts.PickVisualMedia.ImageOnly.INSTANCE));
        binding.composeAddVideo.setOnClickListener(ignored -> launchVisualPicker(
                videoPicker, ActivityResultContracts.PickVisualMedia.VideoOnly.INSTANCE));
        binding.composeAddCamera.setOnClickListener(ignored -> {
            PostComposeViewModel.UiState current = viewModel.getUiState().getValue();
            Bundle cameraArgs = new Bundle();
            cameraArgs.putString(com.nexachat.feature.camera.ui.CameraCaptureFragment.ARG_RESULT_KEY,
                    "feed_camera_result");
            cameraArgs.putBoolean(com.nexachat.feature.camera.ui.CameraCaptureFragment.ARG_ALLOW_VIDEO,
                    current == null || current.isVideoUploadsEnabled());
            com.nexachat.core.common.SafeNavigation.navigateIfAt(
                    this, R.id.postComposeFragment, R.id.cameraCaptureFragment, cameraArgs);
        });
        getParentFragmentManager().setFragmentResultListener(
                "feed_camera_result",
                getViewLifecycleOwner(),
                (key, result) -> {
                    String uriStr = result.getString(
                            com.nexachat.feature.camera.ui.CameraCaptureFragment.EXTRA_MEDIA_URI);
                    boolean isVideo = result.getBoolean(
                            com.nexachat.feature.camera.ui.CameraCaptureFragment.EXTRA_IS_VIDEO);
                    if (uriStr != null && viewModel != null) {
                        Uri captured = Uri.parse(uriStr);
                        if (isVideo) {
                            viewModel.setVideo(captured);
                        } else {
                            imagePreviewIndex = 0;
                            viewModel.setImage(captured);
                        }
                    }
                });
        binding.composeImageFrame.addOnLayoutChangeListener(
                (v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
                    int width = right - left;
                    if (width > 0 && width != previewWidth) {
                        applyPreviewTarget();
                    }
                });
        binding.composeImage.setOnClickListener(ignored -> advanceImagePreview());
        binding.composeImageRemove.setOnClickListener(ignored -> removePreviewedImage());
        binding.composeVideoRemove.setOnClickListener(ignored -> viewModel.setVideo(null));
        binding.composeInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }

            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }

            @Override public void afterTextChanged(Editable editable) {
                if (syncingBody) {
                    return;
                }
                viewModel.setBody(editable == null ? "" : editable.toString());
            }
        });
        viewModel.getUiState().observe(getViewLifecycleOwner(), this::render);
        viewModel.getOutcome().observe(getViewLifecycleOwner(), this::handleOutcome);
    }

    private void render(@NonNull PostComposeViewModel.UiState state) {
        if (binding == null) {
            return;
        }
        if (backCallback != null) {
            backCallback.setEnabled(viewModel != null
                    && (viewModel.hasDraft() || state.isBusy()));
        }
        binding.composeToolbar.setTitle(
                state.isEditMode() ? R.string.feed_edit_post_title : R.string.feed_compose_title);
        binding.composeSubmit.setText(
                state.isEditMode() ? R.string.feed_compose_save : R.string.feed_compose_submit);
        binding.composeCounter.setText(getString(
                R.string.feed_compose_counter, state.getLength(), FeedRules.MAX_POST_LENGTH));
        binding.composeSubmit.setEnabled(state.canSubmit() && !state.isBusy());
        binding.composeAudience.setEnabled(!state.isBusy());
        binding.composeAudience.setVisibility(state.isEditMode() ? View.GONE : View.VISIBLE);
        binding.composeAudienceLabel.setVisibility(state.isEditMode() ? View.GONE : View.VISIBLE);
        int pct = state.getUploadProgressPercent();
        boolean showDeterminate = state.isBusy() && pct >= 0;
        binding.composeUploadProgress.setVisibility(showDeterminate ? View.VISIBLE : View.GONE);
        binding.composeUploadPercent.setVisibility(showDeterminate ? View.VISIBLE : View.GONE);
        if (showDeterminate) {
            binding.composeUploadProgress.setProgressCompat(pct, true);
            binding.composeUploadPercent.setText(getString(R.string.attachment_upload_progress_pct, pct));
        }
        binding.composeProgress.setVisibility(state.isBusy() && !showDeterminate ? View.VISIBLE : View.GONE);

        if (state.isEditMode()) {
            binding.composeMediaActions.setVisibility(View.GONE);
            binding.composeImageFrame.setVisibility(View.GONE);
            binding.composeVideoFrame.setVisibility(View.GONE);
            binding.composeVideoDisabledNote.setVisibility(View.GONE);
            binding.composeVideoCaptionNote.setVisibility(View.GONE);
            return;
        }

        binding.composeMediaActions.setVisibility(View.VISIBLE);
        binding.composeAddImage.setEnabled(!state.isBusy());
        binding.composeAddVideo.setEnabled(!state.isBusy() && state.isVideoUploadsEnabled());
        binding.composeAddCamera.setEnabled(!state.isBusy());
        binding.composeImageRemove.setEnabled(!state.isBusy());
        binding.composeVideoRemove.setEnabled(!state.isBusy());
        binding.composeVideoDisabledNote.setVisibility(
                state.isVideoUploadsEnabled() ? View.GONE : View.VISIBLE);

        List<Uri> images = state.getImages();
        if (images.isEmpty()) {
            imagePreviewIndex = 0;
            binding.composeImageFrame.setVisibility(View.GONE);
            clearPreviewImage();
            binding.composeImageCount.setVisibility(View.GONE);
        } else {
            previewSizes.keySet().retainAll(images);
            imagePreviewIndex = Math.min(imagePreviewIndex, images.size() - 1);
            Uri image = images.get(imagePreviewIndex);
            binding.composeImageFrame.setVisibility(View.VISIBLE);
            binding.composeImage.setClipToOutline(true);
            showPreviewImage(image);
            boolean multiple = images.size() > 1;
            binding.composeImage.setClickable(multiple);
            if (multiple) {
                binding.composeImageCount.setVisibility(View.VISIBLE);
                binding.composeImageCount.setText(getString(
                        R.string.feed_carousel_counter, imagePreviewIndex + 1, images.size()));
                binding.composeImage.setContentDescription(getString(
                        R.string.feed_compose_photo_position,
                        imagePreviewIndex + 1, images.size()));
                binding.composeImageRemove.setContentDescription(getString(
                        R.string.feed_compose_remove_photo_position,
                        imagePreviewIndex + 1, images.size()));
            } else {
                binding.composeImageCount.setVisibility(View.GONE);
                binding.composeImage.setContentDescription(getString(R.string.feed_post_image_cd));
                binding.composeImageRemove.setContentDescription(
                        getString(R.string.feed_compose_remove_image));
            }
        }

        Uri video = state.getVideo();
        binding.composeVideoFrame.setVisibility(video == null ? View.GONE : View.VISIBLE);
        if (video == null) {
            Glide.with(binding.composeVideoThumb).clear(binding.composeVideoThumb);
            binding.composeVideoCaptionNote.setVisibility(View.GONE);
        } else {
            binding.composeVideoFrame.setClipToOutline(true);
            Glide.with(binding.composeVideoThumb)
                    .load(video)
                    .centerCrop()
                    .into(binding.composeVideoThumb);
            boolean missingCaption = FeedRules.normalize(state.getBody()) == null;
            binding.composeVideoCaptionNote.setVisibility(
                    missingCaption ? View.VISIBLE : View.GONE);
        }
    }

    /**
     * Shows one picked photo with a bounded decode: header dimensions are read off the main
     * thread, the view height follows the upright aspect ratio (capped at 320dp), and Glide is
     * pinned to the computed pixel bounds so it never falls back to the display-length target
     * of a {@code wrap_content} ImageView. Re-rendering the same photo (typing, upload
     * progress) does not restart the load.
     */
    private void showPreviewImage(@NonNull Uri image) {
        if (image.equals(previewUri)) {
            return;
        }
        cancelPreviewWork();
        previewUri = image;
        previewSource = previewSizes.get(image);
        Glide.with(binding.composeImage).clear(binding.composeImage);
        if (previewSource != null) {
            applyPreviewTarget();
            return;
        }
        readPreviewSource(image, previewGeneration);
    }

    private void readPreviewSource(@NonNull Uri image, int generation) {
        Context appContext = requireContext().getApplicationContext();
        previewSizeRead = Single.fromCallable(
                        () -> ComposePreviewImageSource.read(appContext, image))
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(size -> onPreviewSourceRead(image, generation, size),
                        error -> onPreviewSourceRead(
                                image, generation, ComposePreviewSizing.SourceSize.UNKNOWN));
    }

    private void onPreviewSourceRead(
            @NonNull Uri image,
            int generation,
            @NonNull ComposePreviewSizing.SourceSize size) {
        if (!isCurrentPreview(image, generation)) {
            return;
        }
        previewSizeRead = null;
        if (size.isValid()) {
            previewSizes.put(image, size);
        }
        previewSource = size;
        applyPreviewTarget();
    }

    private boolean isCurrentPreview(@NonNull Uri image, int generation) {
        return binding != null && generation == previewGeneration && image.equals(previewUri);
    }

    private void applyPreviewTarget() {
        if (binding == null || previewUri == null || previewSource == null) {
            return;
        }
        int width = availablePreviewWidthPx();
        if (width <= 0) {
            // First layout after a restore: the frame layout listener re-enters once sized.
            return;
        }
        int maxHeight = ComposePreviewSizing.maxPreviewHeightPx(
                binding.composeImage.getResources().getDisplayMetrics().density);
        ComposePreviewSizing.Target target =
                ComposePreviewSizing.forImage(width, maxHeight, previewSource);
        ViewGroup.LayoutParams params = binding.composeImage.getLayoutParams();
        params.height = target.viewHeight();
        binding.composeImage.setLayoutParams(params);
        previewWidth = width;
        Glide.with(binding.composeImage)
                .load(previewUri)
                .override(target.decodeWidth(), target.decodeHeight())
                .centerCrop()
                .downsample(ComposePreviewSizing.downsampleStrategy())
                .into(binding.composeImage);
    }

    private int availablePreviewWidthPx() {
        View image = binding.composeImage;
        int width = image.getWidth() - image.getPaddingLeft() - image.getPaddingRight();
        if (width > 0) {
            return width;
        }
        View frame = binding.composeImageFrame;
        width = frame.getWidth() - frame.getPaddingLeft() - frame.getPaddingRight();
        if (width > 0) {
            return width;
        }
        if (frame.getParent() instanceof View parent) {
            width = parent.getWidth() - parent.getPaddingLeft() - parent.getPaddingRight();
            if (width > 0) {
                return width;
            }
        }
        return 0;
    }

    private void clearPreviewImage() {
        cancelPreviewWork();
        previewSizes.clear();
        Glide.with(binding.composeImage).clear(binding.composeImage);
        ViewGroup.LayoutParams params = binding.composeImage.getLayoutParams();
        if (params.height != ViewGroup.LayoutParams.WRAP_CONTENT) {
            params.height = ViewGroup.LayoutParams.WRAP_CONTENT;
            binding.composeImage.setLayoutParams(params);
        }
    }

    private void cancelPreviewWork() {
        previewGeneration++;
        previewUri = null;
        previewSource = null;
        previewWidth = 0;
        if (previewSizeRead != null) {
            previewSizeRead.dispose();
            previewSizeRead = null;
        }
    }

    private void handleOutcome(@Nullable PostComposeViewModel.Outcome outcome) {
        if (outcome == null || binding == null) {
            return;
        }
        viewModel.onOutcomeShown();
        switch (outcome) {
            case POSTED -> {
                getParentFragmentManager().setFragmentResult(
                        PublicFeedFragment.RESULT_POST_CREATED, new Bundle());
                NavHostFragment.findNavController(this).navigateUp();
            }
            case EDITED -> {
                getParentFragmentManager().setFragmentResult(
                        PublicFeedFragment.RESULT_POST_EDITED, new Bundle());
                NavHostFragment.findNavController(this).navigateUp();
            }
            case RATE_LIMITED -> snackbar(R.string.feed_rate_limited);
            case RESTRICTED_FAILED -> snackbar(R.string.feed_restricted_post_failed);
            case IMAGE_FAILED -> snackbar(R.string.feed_image_failed);
            case VIDEO_DISABLED -> snackbar(R.string.feed_video_disabled);
            case VIDEO_TOO_LARGE -> snackbar(R.string.feed_video_too_large);
            case VIDEO_INVALID_TYPE -> snackbar(R.string.feed_video_invalid_type);
            case VIDEO_FAILED -> snackbar(R.string.feed_video_failed);
            case FAILED -> snackbar(R.string.feed_post_failed);
        }
    }

    private void requestClose() {
        if (viewModel == null) {
            NavHostFragment.findNavController(this).navigateUp();
            return;
        }
        PostComposeViewModel.UiState state = viewModel.getUiState().getValue();
        if (state != null && state.isBusy()) {
            // The create/edit request is already in flight and cannot be
            // cancelled; leaving now would hide the result and could leave a
            // post behind unexpectedly. Keep the screen until the request
            // resolves so the user sees success or the retryable error.
            snackbar(R.string.feed_compose_busy_wait);
            return;
        }
        if (!viewModel.hasDraft()) {
            NavHostFragment.findNavController(this).navigateUp();
            return;
        }
        showDiscardConfirm();
    }

    private void showDiscardConfirm() {
        if (discardDialog != null && discardDialog.isShowing()) {
            return;
        }
        discardDialog = FormDialogs.markDestructive(new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.feed_compose_discard_title)
                .setMessage(R.string.feed_compose_discard_body)
                .setNegativeButton(R.string.feed_compose_keep_editing, null)
                .setPositiveButton(R.string.feed_compose_discard,
                        (ignored, which) -> NavHostFragment.findNavController(this).navigateUp())
                .setOnDismissListener(ignored -> discardDialog = null)
                .show());
    }

    private void advanceImagePreview() {
        PostComposeViewModel.UiState state =
                viewModel == null ? null : viewModel.getUiState().getValue();
        if (state == null || state.getImages().size() < 2) {
            return;
        }
        imagePreviewIndex = (imagePreviewIndex + 1) % state.getImages().size();
        render(state);
    }

    private void removePreviewedImage() {
        PostComposeViewModel.UiState state =
                viewModel == null ? null : viewModel.getUiState().getValue();
        if (state == null || state.getImages().isEmpty()) {
            return;
        }
        viewModel.removeImageAt(Math.min(imagePreviewIndex, state.getImages().size() - 1));
    }

    private void launchVisualPicker(
            @NonNull androidx.activity.result.ActivityResultLauncher<PickVisualMediaRequest> launcher,
            @NonNull ActivityResultContracts.PickVisualMedia.VisualMediaType mediaType) {
        try {
            launcher.launch(new PickVisualMediaRequest.Builder().setMediaType(mediaType).build());
        } catch (android.content.ActivityNotFoundException ignored) {
            snackbar(R.string.error_attachment_open);
        }
    }

    private void snackbar(int message) {
        if (binding == null) {
            return;
        }
        Snackbar.make(binding.getRoot(), message, Snackbar.LENGTH_SHORT).show();
    }

    @Override
    public void onDestroyView() {
        cancelPreviewWork();
        if (discardDialog != null) {
            discardDialog.dismiss();
            discardDialog = null;
        }
        backCallback = null;
        if (binding != null) {
            binding.composeAudience.setAdapter(null);
        }
        binding = null;
        super.onDestroyView();
    }
}
