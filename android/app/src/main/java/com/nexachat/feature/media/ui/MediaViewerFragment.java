package com.nexachat.feature.media.ui;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.drawable.DrawableCompat;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.navigation.Navigation;
import androidx.navigation.fragment.NavHostFragment;
import androidx.recyclerview.widget.RecyclerView;
import androidx.viewpager2.widget.ViewPager2;
import com.bumptech.glide.Glide;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.engine.DiskCacheStrategy;
import com.bumptech.glide.load.engine.GlideException;
import com.bumptech.glide.request.RequestListener;
import com.bumptech.glide.request.target.Target;
import com.google.android.material.snackbar.Snackbar;
import com.nexachat.R;
import com.nexachat.core.common.AppConfig;
import com.nexachat.core.ui.components.ChatUiRules;
import com.nexachat.core.ui.components.ErrorStateView;
import com.nexachat.core.ui.components.LoadingStateView;
import com.nexachat.data.repository.AttachmentRepository;
import com.nexachat.databinding.FragmentMediaViewerBinding;
import com.nexachat.databinding.ItemMediaViewerPageBinding;
import dagger.hilt.android.AndroidEntryPoint;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.inject.Inject;
import com.nexachat.feature.media.model.MediaViewerItem;
import com.nexachat.feature.media.model.MediaViewerSubscriptions;
import com.nexachat.feature.media.service.MediaGalleryExporter;
import com.nexachat.feature.media.viewmodel.MediaViewerViewModel;
/**
 * Swipeable full-screen media viewer backed by {@link ViewPager2} and the authenticated cache.
 * Photos support zoom/pan/dismiss gestures; videos/audio stream locally via a single active
 * Media3 {@link ExoPlayer}; visual items save directly to gallery via scoped {@code MediaStore}.
 */
@AndroidEntryPoint
public final class MediaViewerFragment extends Fragment {

    private static final int MENU_OPEN = 1;
    private static final int MENU_SHARE = 2;
    private static final int MENU_SAVE = 3;
    private static final int MENU_ZOOM = 4;
    private static final String SAVED_EXPORT = "media.pendingExport";

    private final MediaViewerSubscriptions subscriptions = new MediaViewerSubscriptions();
    private final ImageLoadState imageLoadState = new ImageLoadState();
    private final Map<Integer, PageHolder> boundPages = new HashMap<>();

    @Nullable private File pendingExport;
    private final ActivityResultLauncher<String> saveDocument = registerForActivityResult(
            new ActivityResultContracts.CreateDocument("application/octet-stream"), uri -> {
                File file = pendingExport;
                pendingExport = null;
                if (uri == null || file == null || !isAdded()) return;
                Context context = requireContext().getApplicationContext();
                FragmentMediaViewerBinding exportView = MediaViewerFragment.this.binding;
                subscriptions.addExport(Completable.fromAction(() -> {
                    try (FileInputStream input = new FileInputStream(file);
                         OutputStream output = context.getContentResolver().openOutputStream(uri)) {
                        if (output == null) throw new IOException("Unavailable document output");
                        byte[] buffer = new byte[8192];
                        int count;
                        while ((count = input.read(buffer)) != -1) {
                            output.write(buffer, 0, count);
                        }
                    }
                }).subscribeOn(Schedulers.io()).observeOn(AndroidSchedulers.mainThread())
                        .subscribe(() -> showExportResult(exportView, R.string.media_saved),
                                error -> showExportResult(exportView, R.string.media_save_failed)));
            });

    @Inject
    public AttachmentRepository attachmentRepository;

    @Nullable private String loadedImageAttachmentId;
    @Nullable private File loadedImageFile;
    @Nullable private FragmentMediaViewerBinding binding;
    @Nullable private MediaViewerViewModel viewModel;
    @Nullable private MediaPagerAdapter pagerAdapter;
    @Nullable private ExoPlayer player;
    @Nullable private File playingFile;

    private final ViewPager2.OnPageChangeCallback pageChangeCallback = new ViewPager2.OnPageChangeCallback() {
        @Override
        public void onPageSelected(int position) {
            if (viewModel == null) {
                return;
            }
            if (position != viewModel.getCurrentIndex()) {
                releasePlayer();
                imageLoadState.reset();
                loadedImageAttachmentId = null;
                loadedImageFile = null;
                viewModel.selectPage(position);
            } else {
                MediaViewerViewModel.UiState state = viewModel.getUiState().getValue();
                if (state != null) {
                    render(state);
                }
            }
        }
    };

    @Nullable
    @Override
    public View onCreateView(
            @NonNull LayoutInflater inflater,
            @Nullable ViewGroup container,
            @Nullable Bundle savedInstanceState) {
        binding = FragmentMediaViewerBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        FragmentMediaViewerBinding ui = binding;
        if (ui == null) {
            return;
        }
        ui.viewerToolbar.setNavigationOnClickListener(v ->
                Navigation.findNavController(v).navigateUp());
        ui.viewerToolbar.getMenu().add(Menu.NONE, MENU_OPEN, 0, R.string.action_view);
        ui.viewerToolbar.getMenu().add(Menu.NONE, MENU_SHARE, 1, R.string.archive_action_share);
        ui.viewerToolbar.getMenu().add(Menu.NONE, MENU_SAVE, 2, R.string.action_save);
        ui.viewerToolbar.getMenu().add(Menu.NONE, MENU_ZOOM, 3, R.string.media_toggle_zoom);
        Drawable overflowIcon = ui.viewerToolbar.getOverflowIcon();
        if (overflowIcon != null) {
            Drawable wrapped = DrawableCompat.wrap(overflowIcon.mutate());
            DrawableCompat.setTint(wrapped,
                    ContextCompat.getColor(requireContext(), R.color.nexa_on_media_meta));
            ui.viewerToolbar.setOverflowIcon(wrapped);
        }
        ui.viewerToolbar.setOnMenuItemClickListener(this::onToolbarMenuItem);
        if (savedInstanceState != null) {
            String path = savedInstanceState.getString(SAVED_EXPORT);
            if (path != null) pendingExport = new File(path);
        }

        pagerAdapter = new MediaPagerAdapter();
        ui.mediaPager.setAdapter(pagerAdapter);
        ui.mediaPager.setOffscreenPageLimit(1);
        ui.mediaPager.registerOnPageChangeCallback(pageChangeCallback);

        viewModel = new ViewModelProvider(this).get(MediaViewerViewModel.class);
        viewModel.getPages().observe(getViewLifecycleOwner(), pages -> {
            if (pagerAdapter == null || binding == null || viewModel == null) {
                return;
            }
            pagerAdapter.submitPages(pages);
            int targetIdx = viewModel.getCurrentIndex();
            if (targetIdx >= 0 && targetIdx < pages.size()
                    && binding.mediaPager.getCurrentItem() != targetIdx) {
                binding.mediaPager.setCurrentItem(targetIdx, false);
            }
        });
        viewModel.getUiState().observe(getViewLifecycleOwner(), this::render);
    }

    private boolean onToolbarMenuItem(@NonNull MenuItem item) {
        MediaViewerViewModel viewModel = this.viewModel;
        if (viewModel == null) {
            return false;
        }
        MediaViewerViewModel.UiState state = viewModel.getUiState().getValue();
        if (state == null) return false;
        File file = state.getFile() != null
                ? state.getFile()
                : imageLoadState.canUseFileActions() ? loadedImageFile : null;
        if (file == null) {
            return false;
        }
        String mime = state.getMimeType() == null ? "application/octet-stream" : state.getMimeType();
        if (item.getItemId() == MENU_OPEN) {
            FragmentMediaViewerBinding ui = binding;
            if (ui == null) {
                return false;
            }
            AttachmentViewBinder.openExternally(ui.getRoot(), file, mime);
            return true;
        }
        if (item.getItemId() == MENU_SHARE) {
            try {
                startActivity(android.content.Intent.createChooser(
                        AttachmentViewBinder.createShareIntent(requireContext(), file, mime),
                        getString(R.string.archive_action_share)));
            } catch (android.content.ActivityNotFoundException ignored) {
                FragmentMediaViewerBinding ui = binding;
                if (ui != null) {
                    Snackbar.make(ui.getRoot(), R.string.error_attachment_open,
                            Snackbar.LENGTH_SHORT).show();
                }
            }
            return true;
        }
        if (item.getItemId() == MENU_SAVE) {
            saveAttachment(file, mime, state.getDisplayName());
            return true;
        }
        if (item.getItemId() == MENU_ZOOM) {
            PageHolder active = activeHolder();
            if (active != null) {
                active.pageBinding.mediaImage.performClick();
                return true;
            }
        }
        return false;
    }

    private void saveAttachment(@NonNull File file, @NonNull String mime, @Nullable String displayName) {
        FragmentMediaViewerBinding exportView = this.binding;
        if (MediaGalleryExporter.resolveTarget(mime, Build.VERSION.SDK_INT) != null) {
            Context appContext = requireContext().getApplicationContext();
            subscriptions.addExport(Completable.fromAction(() ->
                            MediaGalleryExporter.saveToGalleryOnIo(appContext, file, mime, displayName))
                    .subscribeOn(Schedulers.io())
                    .observeOn(AndroidSchedulers.mainThread())
                    .subscribe(
                            () -> showExportResult(exportView, R.string.media_saved_to_gallery),
                            error -> launchSafDocumentFallback(file, displayName)));
            return;
        }
        launchSafDocumentFallback(file, displayName);
    }

    private void launchSafDocumentFallback(@NonNull File file, @Nullable String displayName) {
        if (!isAdded() || isStateSaved() || binding == null) {
            return;
        }
        pendingExport = file;
        try {
            saveDocument.launch(displayName == null ? file.getName() : displayName);
        } catch (android.content.ActivityNotFoundException | IllegalStateException ignored) {
            pendingExport = null;
            if (binding != null) {
                Snackbar.make(binding.getRoot(), R.string.error_attachment_open,
                        Snackbar.LENGTH_SHORT).show();
            }
        }
    }

    private void showExportResult(@Nullable FragmentMediaViewerBinding exportView, int message) {
        if (exportView != null && binding == exportView && isAdded()) {
            Snackbar.make(exportView.getRoot(), message, Snackbar.LENGTH_SHORT).show();
        }
    }

    @Nullable
    private PageHolder activeHolder() {
        if (viewModel == null) {
            return null;
        }
        return boundPages.get(viewModel.getCurrentIndex());
    }

    private void render(@NonNull MediaViewerViewModel.UiState state) {
        FragmentMediaViewerBinding ui = binding;
        MediaViewerViewModel viewModel = this.viewModel;
        if (ui == null || viewModel == null) {
            return;
        }
        String sentAtLabel = state.getSentAtEpochMs() > 0
                ? ChatUiRules.resolveRelativeTimeLabel(
                        state.getSentAtEpochMs(),
                        System.currentTimeMillis(),
                        getString(R.string.time_just_now),
                        getString(R.string.time_yesterday))
                : null;
        MediaViewerChrome chrome = MediaViewerChrome.resolve(
                state.isVisualMedia(),
                state.getSenderName(),
                sentAtLabel,
                state.getDisplayName(),
                getString(R.string.media_attachment));
        ui.viewerToolbar.setTitle(chrome.getTitle());
        List<MediaViewerItem> pages = viewModel.getPages().getValue();
        int totalPages = pages == null ? 1 : pages.size();
        String baseSubtitle = chrome.getSubtitle();
        String positionTag = totalPages > 1
                ? (viewModel.getCurrentIndex() + 1) + " / " + totalPages
                : null;
        if (positionTag != null && baseSubtitle != null && !baseSubtitle.isBlank()) {
            ui.viewerToolbar.setSubtitle(baseSubtitle + " · " + positionTag);
        } else {
            ui.viewerToolbar.setSubtitle(positionTag != null ? positionTag : baseSubtitle);
        }
        updateToolbarActions(state);

        PageHolder holder = activeHolder();
        if (holder == null) {
            return;
        }
        renderPageContent(holder, state, viewModel);
    }

    private void renderPageContent(
            @NonNull PageHolder holder,
            @NonNull MediaViewerViewModel.UiState state,
            @NonNull MediaViewerViewModel viewModel) {
        ItemMediaViewerPageBinding page = holder.pageBinding;
        if (state.isImage()) {
            page.mediaPlayer.setVisibility(View.GONE);
            releasePlayer();
            page.mediaErrorHost.setVisibility(View.GONE);
            loadImageAttachment(holder, state);
            return;
        }
        page.mediaImage.setVisibility(View.GONE);
        Glide.with(this).clear(page.mediaImage);
        loadedImageAttachmentId = null;
        loadedImageFile = null;
        imageLoadState.reset();
        if (state.getLoading()) {
            releasePlayer();
            page.mediaPlayer.setVisibility(View.GONE);
            page.mediaErrorHost.setVisibility(View.GONE);
            holder.showLoading(requireContext());
            return;
        }
        File file = state.getFile();
        if (file != null) {
            page.mediaLoadingHost.setVisibility(View.GONE);
            page.mediaErrorHost.setVisibility(View.GONE);
            showPlayer(page, holder, file, viewModel);
            return;
        }
        releasePlayer();
        page.mediaPlayer.setVisibility(View.GONE);
        page.mediaLoadingHost.setVisibility(View.GONE);
        holder.showError(requireContext(), R.string.error_network, viewModel::reload);
    }

    private void loadImageAttachment(
            @NonNull PageHolder holder,
            @NonNull MediaViewerViewModel.UiState state) {
        ItemMediaViewerPageBinding page = holder.pageBinding;
        String id = state.getAttachmentId();
        if (id.isEmpty()) {
            page.mediaLoadingHost.setVisibility(View.GONE);
            page.mediaImage.setVisibility(View.VISIBLE);
            return;
        }
        if (id.equals(loadedImageAttachmentId)) {
            if (imageLoadState.canUseFileActions() && page.mediaImage.getDrawable() != null) {
                page.mediaLoadingHost.setVisibility(View.GONE);
                page.mediaImage.setVisibility(View.VISIBLE);
                return;
            }
            if (imageLoadState.isLoading()) {
                page.mediaLoadingHost.setVisibility(View.VISIBLE);
                return;
            }
        }
        loadedImageAttachmentId = id;
        loadedImageFile = null;
        long requestGeneration = imageLoadState.begin();
        updateToolbarActions(state);
        holder.showLoading(requireContext());
        page.mediaImage.setImageDrawable(null);
        subscriptions.clearImageLoads();
        if (id.startsWith("/") || id.startsWith("http://") || id.startsWith("https://")) {
            String remoteUrl = AppConfig.absoluteMediaUrl(id);
            if (remoteUrl == null) {
                page.mediaLoadingHost.setVisibility(View.GONE);
                holder.showError(requireContext(), R.string.error_generic, () -> loadImageAttachment(holder, state));
                return;
            }
            page.mediaImage.setVisibility(View.VISIBLE);
            Glide.with(this)
                    .load(remoteUrl)
                    .fitCenter()
                    .listener(new RequestListener<Drawable>() {
                        @Override
                        public boolean onLoadFailed(
                                @Nullable GlideException error,
                                Object model,
                                Target<Drawable> target,
                                boolean isFirstResource) {
                            if (isCurrentImageRequest(id, requestGeneration)) {
                                page.mediaLoadingHost.setVisibility(View.GONE);
                                page.mediaImage.setVisibility(View.GONE);
                                imageLoadState.fail();
                                holder.showError(requireContext(), R.string.error_generic, () -> {
                                    if (binding != null && isAdded()) {
                                        page.mediaErrorHost.setVisibility(View.GONE);
                                        loadImageAttachment(holder, state);
                                    }
                                });
                            }
                            return true;
                        }

                        @Override
                        public boolean onResourceReady(
                                Drawable resource,
                                Object model,
                                Target<Drawable> target,
                                DataSource dataSource,
                                boolean isFirstResource) {
                            if (isCurrentImageRequest(id, requestGeneration)) {
                                imageLoadState.decodeSucceeded();
                                page.mediaLoadingHost.setVisibility(View.GONE);
                                page.mediaErrorHost.setVisibility(View.GONE);
                                page.mediaImage.setVisibility(View.VISIBLE);
                                updateToolbarActions(state);
                            }
                            return false;
                        }
                    })
                    .into(page.mediaImage);
            return;
        }
        subscriptions.addImageLoad(
                attachmentRepository.downloadToCache(id, state.getDisplayName())
                        .subscribeOn(Schedulers.io())
                        .observeOn(AndroidSchedulers.mainThread())
                        .subscribe(
                                result -> {
                                    if (binding == null || !isAdded()) {
                                        return;
                                    }
                                    if (result instanceof com.nexachat.core.common.Result.Success<?> success
                                            && success.getValue() instanceof File file) {
                                        page.mediaImage.setVisibility(View.VISIBLE);
                                        Glide.with(this)
                                                .load(file)
                                                .diskCacheStrategy(DiskCacheStrategy.NONE)
                                                .fitCenter()
                                                .listener(new RequestListener<Drawable>() {
                                                    @Override
                                                    public boolean onLoadFailed(
                                                            @Nullable GlideException error,
                                                            Object model,
                                                            Target<Drawable> target,
                                                            boolean isFirstResource) {
                                                        if (isCurrentImageRequest(id, requestGeneration)) {
                                                            page.mediaLoadingHost.setVisibility(View.GONE);
                                                            page.mediaImage.setVisibility(View.GONE);
                                                            page.mediaImage.setImageDrawable(null);
                                                            loadedImageAttachmentId = null;
                                                            loadedImageFile = null;
                                                            imageLoadState.fail();
                                                            updateToolbarActions(state);
                                                            holder.showError(requireContext(), R.string.error_generic, () -> {
                                                                if (binding != null && isAdded()) {
                                                                    page.mediaErrorHost.setVisibility(View.GONE);
                                                                    loadImageAttachment(holder, state);
                                                                }
                                                            });
                                                        }
                                                        return true;
                                                    }

                                                    @Override
                                                    public boolean onResourceReady(
                                                            Drawable resource,
                                                            Object model,
                                                            Target<Drawable> target,
                                                            DataSource dataSource,
                                                            boolean isFirstResource) {
                                                        if (isCurrentImageRequest(id, requestGeneration)) {
                                                            imageLoadState.decodeSucceeded();
                                                            loadedImageFile = file;
                                                            page.mediaLoadingHost.setVisibility(View.GONE);
                                                            page.mediaErrorHost.setVisibility(View.GONE);
                                                            page.mediaImage.setVisibility(View.VISIBLE);
                                                            updateToolbarActions(state);
                                                        }
                                                        return false;
                                                    }
                                                })
                                                .into(page.mediaImage);
                                    } else {
                                        loadedImageAttachmentId = null;
                                        loadedImageFile = null;
                                        imageLoadState.fail();
                                        updateToolbarActions(state);
                                        page.mediaLoadingHost.setVisibility(View.GONE);
                                        holder.showError(requireContext(), R.string.error_network, () -> {
                                            if (binding != null && isAdded()) {
                                                page.mediaErrorHost.setVisibility(View.GONE);
                                                loadImageAttachment(holder, state);
                                            }
                                        });
                                    }
                                },
                                error -> {
                                    if (binding != null && isAdded()) {
                                        page.mediaLoadingHost.setVisibility(View.GONE);
                                        loadedImageAttachmentId = null;
                                        loadedImageFile = null;
                                        imageLoadState.fail();
                                        updateToolbarActions(state);
                                        holder.showError(requireContext(), R.string.error_network, () -> {
                                            if (binding != null && isAdded()) {
                                                page.mediaErrorHost.setVisibility(View.GONE);
                                                loadImageAttachment(holder, state);
                                            }
                                        });
                                    }
                                }));
    }

    private boolean isCurrentImageRequest(@NonNull String attachmentId, long requestGeneration) {
        return binding != null
                && isAdded()
                && imageLoadState.isCurrent(requestGeneration)
                && attachmentId.equals(loadedImageAttachmentId);
    }

    private void updateToolbarActions(@NonNull MediaViewerViewModel.UiState state) {
        FragmentMediaViewerBinding ui = binding;
        if (ui == null) {
            return;
        }
        Menu menu = ui.viewerToolbar.getMenu();
        boolean hasFile = state.getFile() != null
                || (imageLoadState.canUseFileActions() && loadedImageFile != null);
        MenuItem open = menu.findItem(MENU_OPEN);
        if (open != null) {
            open.setVisible(hasFile);
        }
        menu.findItem(MENU_SHARE).setVisible(hasFile);
        menu.findItem(MENU_SAVE).setVisible(hasFile);
        menu.findItem(MENU_ZOOM).setVisible(hasFile && state.isImage());
    }

    private void showPlayer(
            @NonNull ItemMediaViewerPageBinding page,
            @NonNull PageHolder holder,
            @NonNull File file,
            @NonNull MediaViewerViewModel viewModel) {
        page.mediaPlayer.setVisibility(View.VISIBLE);
        if (player != null && file.equals(playingFile) && page.mediaPlayer.getPlayer() == player) {
            return;
        }
        releasePlayer();
        playingFile = file;
        AudioAttributes audioAttributes = new AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .build();
        player = new ExoPlayer.Builder(requireContext())
                .setAudioAttributes(audioAttributes, true)
                .build();
        player.addListener(new Player.Listener() {
            @Override
            public void onPlayerError(@NonNull PlaybackException error) {
                if (binding == null || !isAdded()) {
                    return;
                }
                page.mediaPlayer.setVisibility(View.GONE);
                releasePlayer();
                holder.showError(requireContext(), R.string.error_network, viewModel::reload);
            }
        });
        player.setMediaItem(MediaItem.fromUri(Uri.fromFile(file)));
        player.setPlayWhenReady(true);
        player.prepare();
        page.mediaPlayer.setPlayer(player);
    }

    private void releasePlayer() {
        for (PageHolder holder : boundPages.values()) {
            holder.pageBinding.mediaPlayer.setPlayer(null);
        }
        if (player != null) {
            player.release();
            player = null;
        }
        playingFile = null;
    }

    private final class MediaPagerAdapter extends RecyclerView.Adapter<PageHolder> {
        private List<MediaViewerItem> items = List.of();

        public void submitPages(@NonNull List<MediaViewerItem> next) {
            // The view model exposes a fixed gallery. Lifecycle redelivery must not reset
            // the active page, playback or zoom. Keep the position-keyed holders in sync.
            if (items.equals(next)) return;
            List<MediaViewerItem> previous = items;
            items = List.copyOf(next);
            int common = Math.min(previous.size(), items.size());
            for (int i = 0; i < common; i++) {
                if (!previous.get(i).equals(items.get(i))) notifyItemChanged(i);
            }
            if (previous.size() > common) notifyItemRangeRemoved(common, previous.size() - common);
            if (items.size() > common) notifyItemRangeInserted(common, items.size() - common);
        }

        @NonNull
        @Override
        public PageHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            ItemMediaViewerPageBinding itemBinding = ItemMediaViewerPageBinding.inflate(
                    LayoutInflater.from(parent.getContext()), parent, false);
            itemBinding.mediaImage.setOnDismiss(() -> {
                if (isAdded()) {
                    NavHostFragment.findNavController(MediaViewerFragment.this).navigateUp();
                }
            });
            return new PageHolder(itemBinding);
        }

        @Override
        public void onBindViewHolder(@NonNull PageHolder holder, int position) {
            boundPages.put(position, holder);
            MediaViewerViewModel vm = MediaViewerFragment.this.viewModel;
            if (vm != null && position == vm.getCurrentIndex()) {
                MediaViewerViewModel.UiState state = vm.getUiState().getValue();
                if (state != null) {
                    renderPageContent(holder, state, vm);
                }
            }
        }

        @Override
        public void onViewRecycled(@NonNull PageHolder holder) {
            holder.pageBinding.mediaPlayer.setPlayer(null);
            if (isAdded()) {
                Glide.with(MediaViewerFragment.this).clear(holder.pageBinding.mediaImage);
            }
            boundPages.values().removeIf(existing -> existing == holder);
        }

        @Override
        public int getItemCount() {
            return items.size();
        }
    }

    private static final class PageHolder extends RecyclerView.ViewHolder {
        public final ItemMediaViewerPageBinding pageBinding;
        @Nullable public LoadingStateView loadingView;
        @Nullable public ErrorStateView errorView;

        public PageHolder(@NonNull ItemMediaViewerPageBinding pageBinding) {
            super(pageBinding.getRoot());
            this.pageBinding = pageBinding;
        }

        public void showLoading(@NonNull Context context) {
            pageBinding.mediaLoadingHost.setVisibility(View.VISIBLE);
            if (loadingView == null) {
                loadingView = new LoadingStateView(context);
                pageBinding.mediaLoadingHost.addView(loadingView, new ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT));
            }
        }

        public void showError(@NonNull Context context, int messageRes, @Nullable Runnable onRetry) {
            pageBinding.mediaErrorHost.setVisibility(View.VISIBLE);
            if (errorView == null) {
                errorView = new ErrorStateView(context);
                pageBinding.mediaErrorHost.addView(errorView, new ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT));
            }
            errorView.setMessage(context.getString(messageRes));
            errorView.setOnRetry(onRetry);
        }
    }

    public static final class ImageLoadState {
        private enum Phase { IDLE, LOADING, READY, ERROR }

        private Phase phase = Phase.IDLE;
        private long generation;

        public long begin() {
            generation++;
            phase = Phase.LOADING;
            return generation;
        }

        public void decodeSucceeded() {
            phase = Phase.READY;
        }

        public void fail() {
            phase = Phase.ERROR;
        }

        public boolean canUseFileActions() {
            return phase == Phase.READY;
        }

        public boolean shouldShowRetry() {
            return phase == Phase.ERROR;
        }

        public boolean isLoading() {
            return phase == Phase.LOADING;
        }

        public boolean isCurrent(long requestGeneration) {
            return generation == requestGeneration;
        }

        public void reset() {
            generation++;
            phase = Phase.IDLE;
        }
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle state) {
        super.onSaveInstanceState(state);
        if (pendingExport != null) state.putString(SAVED_EXPORT, pendingExport.getAbsolutePath());
    }

    @Override
    public void onStop() {
        if (player != null) {
            player.pause();
        }
        super.onStop();
    }

    @Override
    public void onDestroy() {
        subscriptions.clearOnDestroy();
        super.onDestroy();
    }

    @Override
    public void onDestroyView() {
        subscriptions.clearOnDestroyView();
        imageLoadState.reset();
        loadedImageAttachmentId = null;
        loadedImageFile = null;
        releasePlayer();
        boundPages.clear();
        pagerAdapter = null;
        if (binding != null) {
            binding.mediaPager.unregisterOnPageChangeCallback(pageChangeCallback);
            binding.mediaPager.setAdapter(null);
        }
        binding = null;
        super.onDestroyView();
    }
}
