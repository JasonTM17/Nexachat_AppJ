package com.nexachat.feature.activity.ui;

import android.os.Bundle;
import android.view.View;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;
import androidx.lifecycle.ViewModelProvider;
import androidx.navigation.NavController;
import androidx.navigation.fragment.NavHostFragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.snackbar.Snackbar;
import com.nexachat.R;
import com.nexachat.core.common.SafeNavigation;
import com.nexachat.databinding.FragmentActivityBinding;
import com.nexachat.feature.feed.ui.AuthorProfileSheetFragment;
import dagger.hilt.android.AndroidEntryPoint;
import com.nexachat.feature.activity.adapter.ActivityAdapter;
import com.nexachat.feature.activity.model.ActivityNotificationTarget;
import com.nexachat.feature.activity.model.ActivityRow;
import com.nexachat.feature.activity.viewmodel.ActivityUiState;
import com.nexachat.feature.activity.viewmodel.ActivityViewModel;
@AndroidEntryPoint
public final class ActivityFragment extends Fragment {

    public static final String ARG_NOTIFICATION_ID = "activityNotificationId";
    public static final String ARG_KIND = "activityKind";
    public static final String ARG_TARGET_ID = "activityTargetId";
    public static final String ARG_ACTOR_ID = "activityActorId";
    public static final String ARG_ACTOR_NAME = "activityActorName";
    private static final String STATE_PENDING_TARGET_RESOLVED = "pending_activity_target_resolved";

    private ActivityViewModel model;
    @Nullable private FragmentActivityBinding binding;
    @Nullable private ActivityAdapter adapter;
    @Nullable private AlertDialog friendDialog;
    @Nullable private ActivityNotificationTarget pendingTarget;
    private boolean pendingTargetResolved;
    private boolean hasResumed;

    public ActivityFragment() {
        super(R.layout.fragment_activity);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        binding = FragmentActivityBinding.bind(view);
        model = new ViewModelProvider(this).get(ActivityViewModel.class);
        adapter = new ActivityAdapter(this::openTarget);
        readPendingTarget();
        if (savedInstanceState != null) {
            pendingTargetResolved = savedInstanceState.getBoolean(
                    STATE_PENDING_TARGET_RESOLVED, false);
        }
        if (pendingTarget != null && !pendingTargetResolved) {
            model.seekTarget(pendingTarget);
        }
        binding.activityToolbar.setNavigationOnClickListener(
                ignored -> navigateUpIfStillOnActivityCenter());
        binding.activityList.setLayoutManager(new LinearLayoutManager(requireContext()));
        binding.activityList.setAdapter(adapter);
        binding.activityList.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView recyclerView, int dx, int dy) {
                if (binding == null || adapter == null || adapter.getItemCount() == 0) {
                    return;
                }
                LinearLayoutManager layout =
                        (LinearLayoutManager) recyclerView.getLayoutManager();
                if (layout != null && layout.findLastVisibleItemPosition()
                        >= adapter.getItemCount() - 3) {
                    model.loadNextPage();
                }
            }
        });
        binding.activityRefresh.setOnRefreshListener(model::refresh);
        binding.activityMarkAllRead.setOnClickListener(ignored -> model.markAllRead());
        binding.activityFindFriends.setOnClickListener(ignored ->
                com.nexachat.core.common.SafeNavigation.navigateIfAt(
                        this, R.id.activityFragment, R.id.peopleFragment));
        binding.activityError.setMessage(getString(R.string.activity_error));
        binding.activityError.setOnRetry(model::refresh);
        binding.activityEmpty.setIcon(R.drawable.ic_notifications);
        binding.activityEmpty.setTitle(getString(R.string.activity_empty));
        binding.activityEmpty.setMessage(getString(R.string.activity_empty_hint));
        binding.activityEmpty.setAction(R.string.people_find_friends,
                () -> com.nexachat.core.common.SafeNavigation.navigateIfAt(
                        this, R.id.activityFragment, R.id.peopleFragment));
        model.state().observe(getViewLifecycleOwner(), this::render);
        model.feedback().observe(getViewLifecycleOwner(), this::showFeedback);
    }

    @Override
    public void onResume() {
        super.onResume();
        if (hasResumed) {
            model.refresh();
        } else {
            hasResumed = true;
        }
    }

    private void render(ActivityUiState state) {
        if (binding == null || adapter == null) return;
        adapter.submitList(state.rows());
        binding.activityLoading.setVisibility(state.loading() && state.rows().isEmpty() ? View.VISIBLE : View.GONE);
        if (!state.loading()) binding.activityRefresh.setRefreshing(false);
        // The empty state owns the Find friends action, so the top CTA only accompanies rows.
        binding.activityFindFriends.setVisibility(state.rows().isEmpty() ? View.GONE : View.VISIBLE);
        binding.activityEmpty.setVisibility(state.showEmpty() ? View.VISIBLE : View.GONE);
        binding.activityError.setVisibility(state.showError() ? View.VISIBLE : View.GONE);
        binding.activityMarkAllRead.setVisibility(state.unreadCount() > 0 ? View.VISIBLE : View.GONE);
        binding.activityMarkAllRead.setEnabled(!state.markingAll());
        openPendingTargetOnce(state.rows());
    }

    private void readPendingTarget() {
        Bundle args = getArguments();
        if (args == null) {
            pendingTarget = null;
            return;
        }
        String notificationId = args.getString(ARG_NOTIFICATION_ID);
        String kind = args.getString(ARG_KIND);
        String targetId = args.getString(ARG_TARGET_ID);
        String actorId = args.getString(ARG_ACTOR_ID);
        String actorName = args.getString(ARG_ACTOR_NAME);
        if ((notificationId == null || notificationId.isBlank())
                && (kind == null || kind.isBlank())
                && (targetId == null || targetId.isBlank())
                && (actorId == null || actorId.isBlank())) {
            pendingTarget = null;
            return;
        }
        pendingTarget = new ActivityNotificationTarget(
                notificationId, kind, targetId, actorId, actorName, -1L);
    }

    private void openPendingTargetOnce(@NonNull java.util.List<ActivityRow> rows) {
        if (pendingTargetResolved || pendingTarget == null) {
            return;
        }
        ActivityRow match = ActivityNotificationTarget.match(pendingTarget, rows);
        if (match != null) {
            pendingTargetResolved = true;
            openTarget(match);
        }
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putBoolean(STATE_PENDING_TARGET_RESOLVED, pendingTargetResolved);
    }

    private void showFeedback(@Nullable ActivityViewModel.Feedback feedback) {
        if (feedback == null) return;
        model.consumeFeedback();
        int message = switch (feedback) {
            case ACCEPTED -> R.string.activity_friend_connected;
            case DECLINED -> R.string.activity_friend_declined;
            case RESPONSE_FAILED -> R.string.activity_friend_failed;
            case READ_FAILED -> R.string.activity_read_failed;
            case LOAD_FAILED -> R.string.activity_error;
        };
        if (binding != null) {
            Snackbar.make(binding.getRoot(), message, Snackbar.LENGTH_SHORT).show();
        }
    }

    private void openTarget(@NonNull ActivityRow item) {
        model.markRead(item);
        NavController nav = NavHostFragment.findNavController(this);
        String kind = item.kind() == null ? "" : item.kind();
        if (("POST_REACTION".equals(kind) || "POST_COMMENT".equals(kind)) && item.targetId() != null) {
            if (!canNavigateFromActivityCenter(nav)) return;
            Bundle args = new Bundle();
            args.putString("postId", item.targetId());
            nav.navigate(R.id.postDetailFragment, args);
        } else if ("NOTE_REPLY".equals(kind) && item.targetId() != null) {
            if (!canNavigateFromActivityCenter(nav)) return;
            Bundle args = new Bundle();
            args.putString("conversationId", item.targetId());
            nav.navigate(R.id.chatFragment, args);
        } else if ("FRIEND_REQUEST".equals(kind) && item.actorId() != null) {
            showFriendRequest(item.actorId(), item.actorName());
        } else if ("USER_FOLLOWED".equals(kind)
                && item.actorId() != null && !item.actorId().isBlank() && isAdded()) {
            FragmentManager fm = getChildFragmentManager();
            if (!fm.isStateSaved() && fm.findFragmentByTag(AuthorProfileSheetFragment.TAG) == null) {
                AuthorProfileSheetFragment.newInstance(
                                item.actorId(), item.actorName(), item.actorAvatarUrl(), false, false)
                        .show(fm, AuthorProfileSheetFragment.TAG);
            }
        } else if ("CONTACT_ADDED".equals(kind) || "FRIEND_ACCEPTED".equals(kind)) {
            SafeNavigation.navigateIfAt(this, R.id.activityFragment, R.id.contactsFragment);
        }
    }

    private boolean canNavigateFromActivityCenter(NavController nav) {
        return isAdded() && !isStateSaved()
                && nav.getCurrentDestination() != null
                && nav.getCurrentDestination().getId() == R.id.activityFragment;
    }

    private void navigateUpIfStillOnActivityCenter() {
        if (!isAdded() || isStateSaved()) return;
        NavController nav = NavHostFragment.findNavController(this);
        if (nav.getCurrentDestination() != null
                && nav.getCurrentDestination().getId() == R.id.activityFragment) {
            nav.navigateUp();
        }
    }

    private void showFriendRequest(@NonNull String actorId, @Nullable String name) {
        if (friendDialog != null || !model.canRespond(actorId)) return;
        String actor = name == null || name.isBlank()
                ? getString(R.string.app_name)
                : name.trim();
        String message = getString(R.string.activity_friend_request, actor)
                + "\n\n" + getString(R.string.activity_friend_disclosure);
        friendDialog = new MaterialAlertDialogBuilder(
                requireContext(), R.style.ThemeOverlay_NexaChat_MaterialAlertDialog_Emphasized)
                .setTitle(R.string.social_activity_alert_friend_request_title)
                .setMessage(message)
                .setPositiveButton(R.string.activity_friend_accept, (dialog, which) -> model.respond(actorId, true))
                .setNegativeButton(R.string.activity_friend_decline, (dialog, which) -> model.respond(actorId, false))
                .setOnDismissListener(dialog -> friendDialog = null)
                .show();
    }

    @Override
    public void onDestroyView() {
        if (friendDialog != null) friendDialog.dismiss();
        friendDialog = null;
        if (binding != null) {
            binding.activityList.setAdapter(null);
        }
        adapter = null;
        binding = null;
        super.onDestroyView();
    }
}
