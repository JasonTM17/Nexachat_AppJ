package com.nexachat.feature.feed;

import static com.nexachat.feature.feed.ShortVideoLinks.ARG_POST_ID;
import static com.nexachat.feature.feed.ShortVideoLinks.ARG_RETURN_POST_ID;
import static com.nexachat.feature.feed.ShortVideoLinks.ARG_SHARE_LINK;

import android.annotation.SuppressLint;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.res.Configuration;
import android.os.Bundle;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.navigation.NavController;
import androidx.navigation.fragment.NavHostFragment;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.snackbar.Snackbar;
import com.nexachat.R;
import com.nexachat.core.common.AppConfig;
import com.nexachat.core.storage.TokenStore;
import com.nexachat.data.ConversationSummary;
import com.nexachat.databinding.FragmentShortVideoBinding;
import com.nexachat.feature.inbox.InboxUiState;
import com.nexachat.feature.inbox.InboxViewModel;
import dagger.hilt.android.AndroidEntryPoint;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.util.ArrayList;
import java.util.List;
import javax.inject.Inject;
import okhttp3.OkHttpClient;

/** Plays one published clip at a time and refreshes access whenever a clip is opened. */
@AndroidEntryPoint
public final class ShortVideoFragment extends Fragment {
    private static final int PAGE_SIZE = 12;
    private static final int COMPACT_WIDTH_DP = 360;
    private static final int COMPACT_HEIGHT_DP = 440;
    private static final float LARGE_FONT_SCALE = 1.5f;

    @Inject FeedRepository repository;
    @Inject TokenStore tokenStore;
    @Inject OkHttpClient client;

    private final CompositeDisposable requests = new CompositeDisposable();
    // Only retain IDs between selections. The selected metadata is fetched under the current session.
    private final List<String> clipIds = new ArrayList<>();
    private FragmentShortVideoBinding binding;
    private FeedVideoController player;
    private InboxViewModel inbox;
    private AlertDialog sharePicker;
    private String selected;
    private FeedRepository.Post waitingForMedia;
    private FeedRepository.Post visible;
    private String nextCursor;
    private int index = -1;
    private boolean canLoadMore = true;
    private boolean loading;

    public ShortVideoFragment() {
        super(R.layout.fragment_short_video);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle state) {
        super.onViewCreated(view, state);
        binding = FragmentShortVideoBinding.bind(view);
        player = new FeedVideoController(requireContext(), client);
        player.setMuted(true);
        player.setMediaAccessListener(new FeedVideoController.MediaAccessListener() {
            @Override public void onMediaReady(@NonNull String postId) {
                if (waitingForMedia != null && postId.equals(waitingForMedia.id())) {
                    revealClip(waitingForMedia);
                    waitingForMedia = null;
                }
            }

            @Override public void onMediaError(@NonNull String postId, boolean accessDenied) {
                if (!postId.equalsIgnoreCase(selected)) return;
                if (accessDenied) {
                    clearClip(R.string.short_video_unavailable);
                } else {
                    showStatus(R.string.feed_video_failed);
                }
            }
        });
        inbox = new ViewModelProvider(this).get(InboxViewModel.class);
        String initial = state == null ? selected : state.getString(ARG_POST_ID);
        if (initial == null && getArguments() != null) initial = getArguments().getString(ARG_POST_ID);
        selected = ShortVideoLinks.normalizePostId(initial);
        if (initial != null && selected == null) {
            canLoadMore = false;
        }
        if (selected != null && clipIds.isEmpty()) {
            clipIds.add(selected);
            index = 0;
        }
        arrangeBody();
        setupSwipe();
        binding.clipToolbar.setNavigationOnClickListener(ignored -> {
            if (!nav().navigateUp()) nav().navigate(R.id.inboxFragment);
        });
        binding.clipPrevious.setOnClickListener(ignored -> move(-1));
        binding.clipNext.setOnClickListener(ignored -> move(1));
        binding.clipShare.setOnClickListener(ignored -> share());
        binding.clipOriginal.setOnClickListener(ignored -> {
            FeedRepository.Post post = visible;
            if (post == null) return;
            Bundle args = new Bundle();
            args.putString("postId", post.id());
            nav().navigate(R.id.postDetailFragment, args);
        });
        clearClip(R.string.short_video_loading);
    }

    private void arrangeBody() {
        Configuration config = getResources().getConfiguration();
        boolean narrow = config.screenWidthDp < COMPACT_WIDTH_DP;
        boolean shortWindow = config.screenHeightDp < COMPACT_HEIGHT_DP;
        boolean largeText = config.fontScale >= LARGE_FONT_SCALE;
        if ((narrow && shortWindow) || (largeText && (narrow || shortWindow))) {
            arrangeScrollableBody(config.screenHeightDp, largeText);
        } else if (config.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            binding.clipBody.setOrientation(LinearLayout.HORIZONTAL);
            arrangeLandscapeColumn(binding.clipStage, 1.3f);
            arrangeLandscapeColumn(binding.clipSide, 1f);
        }
    }

    private void arrangeScrollableBody(int heightDp, boolean largeText) {
        LinearLayout root = (LinearLayout) binding.getRoot();
        LinearLayout body = binding.clipBody;
        int position = root.indexOfChild(body);
        ViewGroup.LayoutParams viewportSize = body.getLayoutParams();
        ScrollView viewport = new ScrollView(requireContext());
        viewport.setFillViewport(true);
        root.removeViewAt(position);
        root.addView(viewport, position, viewportSize);
        viewport.addView(body, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        float density = getResources().getDisplayMetrics().density;
        float mediaHeight = largeText ? Math.min(208, heightDp / 3f) : heightDp / 2f;
        arrangeCompactRow(binding.clipStage, Math.round(Math.max(96, mediaHeight) * density));
        arrangeCompactRow(binding.clipDetails, Math.round((largeText ? 104 : 72) * density));
        arrangeCompactRow(binding.clipSide, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private static void arrangeCompactRow(View view, int height) {
        LinearLayout.LayoutParams params = (LinearLayout.LayoutParams) view.getLayoutParams();
        params.height = height;
        params.weight = 0f;
        view.setLayoutParams(params);
    }

    private static void arrangeLandscapeColumn(View view, float weight) {
        LinearLayout.LayoutParams params = (LinearLayout.LayoutParams) view.getLayoutParams();
        params.width = 0;
        params.height = ViewGroup.LayoutParams.MATCH_PARENT;
        params.weight = weight;
        view.setLayoutParams(params);
    }

    @SuppressLint("ClickableViewAccessibility")
    private void setupSwipe() {
        float threshold = 48 * getResources().getDisplayMetrics().density;
        GestureDetector gestures = new GestureDetector(requireContext(),
                new GestureDetector.SimpleOnGestureListener() {
                    @Override public boolean onDown(@NonNull MotionEvent event) { return true; }

                    @Override public boolean onSingleTapUp(@NonNull MotionEvent event) {
                        return binding.clipStage.performClick();
                    }

                    @Override public boolean onFling(@Nullable MotionEvent start,
                            @NonNull MotionEvent end, float velocityX, float velocityY) {
                        if (start == null) return false;
                        float dy = end.getY() - start.getY();
                        float dx = end.getX() - start.getX();
                        if (Math.abs(dy) < threshold || Math.abs(dy) <= Math.abs(dx)) return false;
                        move(dy < 0 ? 1 : -1);
                        return true;
                    }
                });
        binding.clipStage.setOnTouchListener((view, event) -> gestures.onTouchEvent(event));
    }

    @Override public void onResume() {
        super.onResume();
        load();
    }

    @Override public void onPause() {
        requests.clear();
        loading = false;
        if (sharePicker != null) sharePicker.dismiss();
        clearClip(R.string.short_video_loading);
        super.onPause();
    }

    @Override public void onDestroyView() {
        player.release();
        player = null;
        binding = null;
        super.onDestroyView();
    }

    @Override public void onSaveInstanceState(@NonNull Bundle state) {
        state.putString(ARG_POST_ID, selected);
        super.onSaveInstanceState(state);
    }

    private void load() {
        loading = true;
        clearClip(R.string.short_video_loading);
        requests.add(tokenStore.readTokens().map(tokens -> true).defaultIfEmpty(false)
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(signedIn -> {
                    loading = false;
                    if (!signedIn) {
                        requireSignIn();
                    } else if (selected != null) {
                        validateSelected();
                    } else if (canLoadMore) {
                        loadPage();
                    } else {
                        clearClip(R.string.short_video_unavailable);
                    }
                }, this::requestFailed));
    }

    private void move(int direction) {
        if (!isResumed() || loading) return;
        int target = index + direction;
        if (target >= 0 && target < clipIds.size()) {
            index = target;
            selected = clipIds.get(index);
            validateSelected();
        } else if (direction > 0 && canLoadMore) {
            loadPage();
        }
    }

    private void loadPage() {
        loading = true;
        String cursor = nextCursor;
        if (visible == null) clearClip(R.string.short_video_loading);
        else showPagingStatus(R.string.short_video_loading);
        requests.add(repository.listShortVideos(PAGE_SIZE, cursor)
                .subscribeOn(Schedulers.io()).observeOn(AndroidSchedulers.mainThread())
                .subscribe(page -> {
                    loading = false;
                    nextCursor = page.nextCursor();
                    canLoadMore = nextCursor != null && !nextCursor.equals(cursor);
                    int firstNew = clipIds.size();
                    for (FeedRepository.Post post : page.items()) {
                        String id = ShortVideoLinks.normalizePostId(post.id());
                        if (ShortVideoLinks.eligible(post) && !clipIds.contains(id)) clipIds.add(id);
                    }
                    if (firstNew < clipIds.size()) {
                        index = firstNew;
                        selected = clipIds.get(index);
                        validateSelected();
                    } else if (!canLoadMore && selected != null) {
                        if (visible == null) validateSelected();
                        else confirmLastClip();
                    } else if (visible == null) {
                        clearClip(R.string.short_video_empty);
                    } else {
                        showPagingStatus(0);
                    }
                }, error -> requestFailed(error, this::loadPage, true)));
    }

    private void confirmLastClip() {
        FeedRepository.Post playing = visible;
        if (playing == null) return;
        loading = true;
        showPagingStatus(R.string.short_video_loading);
        requests.add(repository.getPost(playing.id()).subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(post -> {
                    loading = false;
                    if (!ShortVideoLinks.eligible(post) || !playing.id().equalsIgnoreCase(post.id())
                            || !playing.video().url().equals(post.video().url())) {
                        clearClip(R.string.short_video_unavailable);
                    } else if (visible != null) {
                        revealClip(post);
                        showPagingStatus(R.string.short_video_end);
                    } else {
                        renderPaging();
                    }
                }, error -> requestFailed(error, this::confirmLastClip, true)));
    }

    private void validateSelected() {
        String id = selected;
        if (id == null || loading) return;
        loading = true;
        clearClip(R.string.short_video_loading);
        requests.add(repository.getPost(id).subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(post -> {
                    loading = false;
                    if (!id.equalsIgnoreCase(post.id()) || !ShortVideoLinks.eligible(post)) {
                        clearClip(R.string.short_video_unavailable);
                        return;
                    }
                    showClip(post);
                }, this::requestFailed));
    }

    private void showClip(FeedRepository.Post post) {
        String absolute = AppConfig.absoluteMediaUrl(post.video().url());
        if (absolute == null) {
            clearClip(R.string.short_video_unavailable);
            return;
        }
        waitingForMedia = post;
        binding.clipMute.setVisibility(View.VISIBLE);
        player.bind(binding.clipStage, post.id(), absolute, binding.clipStage,
                binding.clipPlayer, binding.clipPlayPause, binding.clipMute, binding.clipBuffering,
                binding.clipPlaybackRetry, binding.clipPlaybackRetry);
        binding.clipPlaybackRetry.setOnClickListener(ignored -> validateSelected());
        binding.clipStage.setOnClickListener(ignored -> {
            if (binding.clipPlaybackRetry.getVisibility() == View.VISIBLE) validateSelected();
            else if (binding.clipPlayPause.getVisibility() == View.VISIBLE) binding.clipPlayPause.performClick();
        });
        binding.clipPlayPause.performClick();
        renderPaging();
    }

    private void revealClip(FeedRepository.Post post) {
        visible = post;
        String author = post.author().displayName();
        binding.clipAuthor.setText(author);
        binding.clipAuthor.setVisibility(author == null || author.isBlank() ? View.GONE : View.VISIBLE);
        binding.clipCaption.setText(post.body());
        binding.clipCaption.setVisibility(post.body() == null || post.body().isBlank() ? View.GONE : View.VISIBLE);
        binding.clipStatus.setVisibility(View.GONE);
        binding.clipShare.setEnabled(true);
        binding.clipOriginal.setEnabled(true);
    }

    private void clearClip(int message) {
        waitingForMedia = null;
        visible = null;
        player.release();
        binding.clipStage.setOnClickListener(null);
        binding.clipAuthor.setText(null);
        binding.clipAuthor.setVisibility(View.GONE);
        binding.clipCaption.setText(null);
        binding.clipCaption.setVisibility(View.GONE);
        showStatus(message);
        binding.clipShare.setEnabled(false);
        binding.clipOriginal.setEnabled(false);
        binding.clipPlayPause.setVisibility(View.GONE);
        binding.clipMute.setVisibility(View.GONE);
        binding.clipBuffering.setVisibility(View.GONE);
        binding.clipPlaybackRetry.setVisibility(View.GONE);
        binding.clipReload.setVisibility(View.GONE);
        renderPaging();
    }

    private void renderPaging() {
        binding.clipPrevious.setEnabled(!loading && index > 0);
        binding.clipNext.setEnabled(!loading && (index + 1 < clipIds.size() || canLoadMore));
    }

    private void showStatus(int message) {
        binding.clipStatus.setText(message);
        binding.clipStatus.setVisibility(View.VISIBLE);
    }

    private void showPagingStatus(int message) {
        binding.clipReload.setVisibility(View.GONE);
        if (binding.clipPlaybackRetry.getVisibility() == View.VISIBLE) {
            showStatus(R.string.feed_video_failed);
        } else if (message == 0) {
            binding.clipStatus.setVisibility(View.GONE);
        } else {
            showStatus(message);
        }
        renderPaging();
    }

    private void requestFailed(Throwable error) {
        requestFailed(error, this::load, false);
    }

    private void requestFailed(Throwable error, Runnable retry, boolean paging) {
        loading = false;
        if (error instanceof FeedApiException failure) {
            if (failure.getStatus() == 401) {
                requireSignIn();
                return;
            }
            if (failure.isGone() || failure.getStatus() == 403) {
                clearClip(R.string.short_video_unavailable);
                return;
            }
        }
        if (paging && visible != null) showPagingStatus(R.string.short_video_paging_failed);
        else clearClip(R.string.feed_error);
        showAction(R.string.action_retry, retry);
    }

    private void requireSignIn() {
        clearClip(R.string.short_video_sign_in);
        binding.clipPrevious.setEnabled(false);
        binding.clipNext.setEnabled(false);
        showAction(R.string.action_sign_in, () -> {
            Bundle args = new Bundle();
            args.putString(ARG_RETURN_POST_ID, selected);
            nav().navigate(R.id.action_global_login, args);
        });
    }

    private void showAction(int label, Runnable action) {
        binding.clipReload.setText(label);
        binding.clipReload.setVisibility(View.VISIBLE);
        binding.clipReload.setOnClickListener(ignored -> action.run());
    }

    private void share() {
        String link = visible == null ? null : ShortVideoLinks.shareUrl(visible.id());
        if (link == null || sharePicker != null) return;
        InboxUiState state = inbox.getUiState().getValue();
        List<ConversationSummary> chats = state == null ? List.of() : state.getConversations();
        MaterialAlertDialogBuilder dialog = new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.short_video_select_chat)
                .setNeutralButton(R.string.short_video_copy_link, (prompt, choice) -> copy(link))
                .setNegativeButton(R.string.action_cancel, null);
        if (chats.isEmpty()) {
            dialog.setMessage(R.string.short_video_no_chats);
        } else {
            CharSequence[] names = chats.stream().map(ConversationSummary::getDisplayName)
                    .toArray(CharSequence[]::new);
            dialog.setItems(names, (prompt, choice) -> {
                Bundle args = new Bundle();
                args.putString("conversationId", chats.get(choice).getId());
                args.putString(ARG_SHARE_LINK, link);
                nav().navigate(R.id.chatFragment, args);
            });
        }
        sharePicker = dialog.show();
        sharePicker.setOnDismissListener(ignored -> sharePicker = null);
    }

    private void copy(String link) {
        ClipboardManager clipboard = requireContext().getSystemService(ClipboardManager.class);
        if (clipboard == null) return;
        clipboard.setPrimaryClip(ClipData.newPlainText(getString(R.string.short_video_title), link));
        Snackbar.make(binding.getRoot(), R.string.short_video_link_copied, Snackbar.LENGTH_SHORT).show();
    }

    private NavController nav() {
        return NavHostFragment.findNavController(this);
    }
}
