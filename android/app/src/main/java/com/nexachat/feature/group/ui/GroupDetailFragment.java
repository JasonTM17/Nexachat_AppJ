package com.nexachat.feature.group.ui;

import android.os.Bundle;
import android.text.Editable;
import android.text.InputFilter;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.MenuItem;
import android.view.Menu;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;
import androidx.lifecycle.ViewModelProvider;
import androidx.navigation.fragment.NavHostFragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.snackbar.Snackbar;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;
import com.nexachat.R;
import com.nexachat.core.common.ApiError;
import com.nexachat.core.ui.policy.GroupDetailListRules;
import com.nexachat.core.ui.support.SnackbarDurations;
import com.nexachat.data.support.GroupMember;
import com.nexachat.databinding.FragmentGroupDetailBinding;
import com.nexachat.feature.feed.ui.AuthorProfileSheetFragment;
import com.nexachat.feature.group.adapter.GroupMemberAdapter;
import com.nexachat.feature.inbox.adapter.ConversationPreferenceMenu;
import com.nexachat.feature.ui.model.FormDialogs;
import dagger.hilt.android.AndroidEntryPoint;
import java.util.Objects;
import com.nexachat.feature.group.model.GroupDetailEvent;
import com.nexachat.feature.group.model.GroupEntryExitNavigation;
import com.nexachat.feature.group.model.GroupErrorText;
import com.nexachat.feature.group.service.GroupInfoActions;
import com.nexachat.feature.group.viewmodel.GroupDetailUiState;
import com.nexachat.feature.group.viewmodel.GroupDetailViewModel;
import com.nexachat.feature.group.viewmodel.GroupDetailViewModelSupport;
/** Group membership list and admin actions. */
@AndroidEntryPoint
public final class GroupDetailFragment extends Fragment {

    private static final int MENU_RENAME = View.generateViewId();

    private FragmentGroupDetailBinding binding;
    private GroupDetailViewModel viewModel;
    private GroupMemberAdapter memberAdapter;
    private GroupInfoActions infoActions;
    private ActivityResultLauncher<String> avatarPicker;
    @Nullable private AlertDialog renameDialog;
    @Nullable private AlertDialog removeDialog;
    @Nullable private AlertDialog leaveDialog;
    @Nullable private AlertDialog onlyAdminDialog;
    private final com.nexachat.core.common.ViewDialogTracker dialogTracker =
            new com.nexachat.core.common.ViewDialogTracker();
    @Nullable private EditText renameInput;
    private boolean renderingRename;
    @Nullable private ApiError lastSnackbarError;

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // The picker callback can fire before onViewCreated assigns the view model on a
        // fast restore, so the store is created here, ahead of the registration.
        viewModel = new ViewModelProvider(this).get(GroupDetailViewModel.class);
        ActivityResultLauncher<String> rawPicker = registerForActivityResult(
                new ActivityResultContracts.GetContent(),
                uri -> {
                    if (uri != null && viewModel != null) {
                        viewModel.setGroupAvatar(uri);
                    }
                });
        avatarPicker = new ActivityResultLauncher<>() {
            @Override
            public void launch(String input, @Nullable androidx.core.app.ActivityOptionsCompat options) {
                try {
                    rawPicker.launch(input, options);
                } catch (android.content.ActivityNotFoundException ignored) {
                    if (binding != null) {
                        Snackbar.make(binding.getRoot(), R.string.error_attachment_open,
                                Snackbar.LENGTH_SHORT).show();
                    }
                }
            }

            @Override
            public void unregister() {
                rawPicker.unregister();
            }

            @NonNull
            @Override
            public androidx.activity.result.contract.ActivityResultContract<String, ?> getContract() {
                return rawPicker.getContract();
            }
        };
    }

    @Nullable
    @Override
    public View onCreateView(
            @NonNull LayoutInflater inflater,
            @Nullable ViewGroup container,
            @Nullable Bundle state) {
        binding = FragmentGroupDetailBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle state) {
        viewModel = new ViewModelProvider(this).get(GroupDetailViewModel.class);
        memberAdapter = new GroupMemberAdapter(new GroupMemberAdapter.Listener() {
            @Override public void onMemberClick(@NonNull String id) {
                openMemberProfile(id);
            }

            @Override public void onRemoveMember(@NonNull String id) {
                for (GroupMember member : viewModel.getUiState().getValue().getMembers()) {
                    if (member.getUserId().equals(id)) {
                        viewModel.requestRemoveMember(member);
                        return;
                    }
                }
            }
        });
        binding.memberList.setLayoutManager(new LinearLayoutManager(requireContext()));
        binding.memberList.setAdapter(memberAdapter);
        android.content.res.Configuration config = getResources().getConfiguration();
        applyQuickActionLayout(
                binding.quickActionsRow1,
                binding.quickActionsRow2,
                binding.addMemberButton,
                binding.searchTile,
                config.fontScale >= 1.5f || config.screenWidthDp < 360);
        binding.memberSearchClear.setOnClickListener(v -> binding.memberSearch.setText(""));
        binding.memberSearch.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable text) {
                if (binding != null) {
                    binding.memberSearchClear.setVisibility(
                            text == null || text.length() == 0 ? View.GONE : View.VISIBLE);
                }
                GroupDetailUiState state = viewModel.getUiState().getValue();
                if (state != null && binding != null) filterMembers(state);
            }
        });
        binding.toolbar.setNavigationOnClickListener(v -> NavHostFragment.findNavController(this).navigateUp());
        MenuItem renameItem = binding.toolbar.getMenu().add(
                Menu.NONE, MENU_RENAME, Menu.NONE, R.string.action_rename_group);
        renameItem.setIcon(R.drawable.ic_edit);
        renameItem.getIcon().mutate().setTint(MaterialColors.getColor(
                binding.toolbar, com.google.android.material.R.attr.colorOnSurfaceVariant));
        renameItem.setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
        binding.toolbar.setOnMenuItemClickListener(this::onMenuItem);
        binding.addMemberButton.setOnClickListener(v -> viewModel.openAddMember());
        binding.inviteLinkButton.setOnClickListener(v -> openInviteManager());
        binding.leaveGroupButton.setOnClickListener(v -> onLeaveClicked());
        binding.muteTile.setOnClickListener(v -> onMuteClicked());
        infoActions = new GroupInfoActions(this, binding, dialogTracker);
        binding.errorState.setOnRetry(viewModel::loadMembers);
        binding.emptyState.setTitle(getString(R.string.group_members_empty));
        binding.emptyState.setMessage(getString(R.string.group_members_empty_hint));
        binding.emptyState.setIcon(R.drawable.ic_person_outline);
        viewModel.getUiState()
                .observe(getViewLifecycleOwner(), this::render);
        viewModel.getEvents()
                .observe(getViewLifecycleOwner(), raw -> {
                    GroupDetailEvent event = raw == null ? null : raw.consume();
                    if (event instanceof GroupDetailEvent.ExitToInbox) {
                        GroupEntryExitNavigation.leave(NavHostFragment.findNavController(this));
                    } else if (event instanceof GroupDetailEvent.PreferenceFeedback feedback) {
                        showPreferenceFeedback(feedback);
                    }
                });
    }

    @Override public void onResume() {
        super.onResume();
        if (infoActions != null) infoActions.onResumed();
    }

    @Override public void onPause() {
        if (infoActions != null) infoActions.onPaused();
        super.onPause();
    }

    public void openInviteManager() {
        Bundle args = getArguments();
        String conversationId = args == null ? null : args.getString("conversationId");
        if (conversationId == null || conversationId.isBlank()) return;
        Bundle inviteArgs = new Bundle();
        inviteArgs.putString("conversationId", conversationId);
        com.nexachat.core.common.SafeNavigation.navigateIfAt(
                this, R.id.groupDetailFragment, R.id.inviteManageFragment, inviteArgs);
    }

    /** Member rows open the same author-profile sheet used by chat and activity. */
    public void openMemberProfile(@NonNull String userId) {
        if (!isAdded() || viewModel == null) return;
        GroupDetailUiState state = viewModel.getUiState().getValue();
        if (state == null) return;
        GroupMember selected = null;
        for (GroupMember member : state.getMembers()) {
            if (member.getUserId().equals(userId)) {
                selected = member;
                break;
            }
        }
        if (selected == null) return;
        FragmentManager fm = getChildFragmentManager();
        if (fm.isStateSaved() || fm.findFragmentByTag(AuthorProfileSheetFragment.TAG) != null) {
            return;
        }
        boolean isMine = state.getMyUserId() != null
                && state.getMyUserId().equals(selected.getUserId());
        AuthorProfileSheetFragment.newInstance(
                        selected.getUserId(),
                        selected.getDisplayName(),
                        selected.getAvatarUrl(),
                        isMine,
                        false)
                .show(fm, AuthorProfileSheetFragment.TAG);
    }

    private boolean onMenuItem(@NonNull MenuItem item) {
        if (item.getItemId() == MENU_RENAME) {
            viewModel.openRename();
            return true;
        }
        return false;
    }

    public static void applyQuickActionLayout(
            @NonNull android.widget.LinearLayout row1,
            @NonNull android.widget.LinearLayout row2,
            @NonNull View addMember,
            @NonNull View search,
            boolean twoRows) {
        android.widget.LinearLayout target = twoRows ? row2 : row1;
        for (View tile : new View[] { addMember, search }) {
            if (tile.getParent() != target) {
                if (tile.getParent() instanceof ViewGroup oldParent) {
                    oldParent.removeView(tile);
                }
                target.addView(tile);
            }
        }
        row2.setVisibility(twoRows ? View.VISIBLE : View.GONE);
    }

    private void filterMembers(GroupDetailUiState state) {
        String query = Objects.toString(binding.memberSearch.getText(), "").trim().toLowerCase(java.util.Locale.ROOT);
        boolean show = state.getMembers().size() >= 6 || !query.isEmpty();
        binding.memberSearchBar.setVisibility(show ? View.VISIBLE : View.GONE);
        CharSequence rawQuery = binding.memberSearch.getText();
        binding.memberSearchClear.setVisibility(
                rawQuery == null || rawQuery.length() == 0 ? View.GONE : View.VISIBLE);
        java.util.List<GroupMember> matches = new java.util.ArrayList<>();
        for (GroupMember member : state.getMembers()) {
            if (member.getDisplayName().toLowerCase(java.util.Locale.ROOT).contains(query)) matches.add(member);
        }
        memberAdapter.submitList(matches);
        binding.noMembersFound.setVisibility(!query.isEmpty() && matches.isEmpty() ? View.VISIBLE : View.GONE);
    }

    private void render(@NonNull GroupDetailUiState state) {
        if (binding == null) {
            return;
        }
        String title = state.getTitle().isBlank()
                ? getString(R.string.group_detail_title)
                : state.getTitle();
        binding.toolbar.setTitle(R.string.group_detail_title);
        binding.groupTitle.setText(title);
        binding.groupAvatar.setName(title);
        binding.groupAvatar.setAvatarUrl(state.getGroupAvatar());
        boolean isAdmin = state.isIAmAdmin();
        infoActions.setAdmin(isAdmin);
        if (isAdmin) {
            // The launcher is registered in onCreate; the null-check keeps a restored
            // view without it from ever NPE-ing inside the click listener.
            if (avatarPicker != null) {
                binding.groupAvatar.setOnClickListener(v -> avatarPicker.launch("image/*"));
            } else {
                binding.groupAvatar.setOnClickListener(null);
            }
            binding.groupTitle.setOnClickListener(v -> viewModel.openRename());
            binding.groupAvatar.setContentDescription(getString(R.string.group_change_avatar));
            binding.groupTitle.setContentDescription(
                    title + ", " + getString(R.string.action_rename_group));
        } else {
            binding.groupAvatar.setOnClickListener(null);
            binding.groupTitle.setOnClickListener(null);
            binding.groupAvatar.setContentDescription(title);
            binding.groupTitle.setContentDescription(null);
        }
        binding.groupAvatar.setClickable(state.isIAmAdmin());
        binding.groupAvatar.setFocusable(isAdmin);
        binding.groupTitle.setClickable(state.isIAmAdmin());
        binding.groupTitle.setFocusable(isAdmin);
        binding.avatarEditBadge.setVisibility(isAdmin ? View.VISIBLE : View.GONE);
        memberAdapter.setShowRemove(state.isIAmAdmin());
        filterMembers(state);
        binding.groupSubtitle.setText(com.nexachat.res.QuantityStrings.memberCount(
                getResources(), state.getMembers().size()));
        binding.membersHeader.setTitle(getString(R.string.group_members_label)
                + " (" + state.getMembers().size() + ")");
        binding.addMemberButton.setVisibility(state.isIAmAdmin() ? View.VISIBLE : View.GONE);
        binding.inviteLinkButton.setVisibility(state.isIAmAdmin() ? View.VISIBLE : View.GONE);
        binding.toolbar.getMenu().findItem(MENU_RENAME).setVisible(state.isIAmAdmin());
        binding.leaveGroupButton.setEnabled(!state.isBusy());

        boolean muted = mutedNow(state);
        binding.muteIcon.setImageResource(
                muted ? R.drawable.ic_notifications_off : R.drawable.ic_notifications);
        binding.muteValue.setText(muted ? R.string.group_info_off : R.string.group_info_on);

        boolean showLoadError = GroupDetailListRules.showLoadError(
                state.isLoading(), state.getMembers().isEmpty(), state.getError() != null);
        boolean showEmpty = !state.isLoading() && !showLoadError && state.getMembers().isEmpty();
        binding.detailColumn.setVisibility(showLoadError || showEmpty ? View.GONE : View.VISIBLE);
        binding.errorState.setVisibility(showLoadError ? View.VISIBLE : View.GONE);
        binding.emptyState.setVisibility(showEmpty ? View.VISIBLE : View.GONE);
        if (showLoadError) {
            ApiError loadError = state.getError();
            binding.errorState.setMessage(getString(
                    loadError == null ? R.string.error_generic : GroupErrorText.resource(loadError)));
        }

        ApiError error = state.getError();
        if (error != null && !showLoadError && !state.isShowAddPicker()
                && !Objects.equals(error, lastSnackbarError)) {
            lastSnackbarError = error;
            ApiError shownError = error;
            Snackbar.make(binding.getRoot(), getString(GroupErrorText.resource(shownError)), Snackbar.LENGTH_SHORT)
                    .addCallback(new Snackbar.Callback() {
                        @Override public void onDismissed(Snackbar transientBottomBar, int event) {
                            GroupDetailUiState current = viewModel.getUiState().getValue();
                            if (current != null && Objects.equals(current.getError(), shownError)) {
                                viewModel.dismissError();
                            }
                        }
                    })
                    .show();
        } else if (error == null) {
            lastSnackbarError = null;
        }

        GroupMember pending = state.getPendingRemove();
        if (pending != null) {
            showRemoveDialog(pending);
        } else if (removeDialog != null) {
            removeDialog.dismiss();
            removeDialog = null;
        }

        if (state.isConfirmLeave()) {
            showLeaveDialog();
        } else if (leaveDialog != null) {
            leaveDialog.dismiss();
            leaveDialog = null;
        }

        if (state.isShowRename()) {
            showRenameDialog(state);
        } else if (renameDialog != null) {
            renameDialog.dismiss();
            renameDialog = null;
            renameInput = null;
        }

        AddMemberSheetFragment addMemberSheet = addMemberSheet();
        if (state.isShowAddPicker()) {
            if (addMemberSheet == null && !getChildFragmentManager().isStateSaved()) {
                new AddMemberSheetFragment()
                        .show(getChildFragmentManager(), AddMemberSheetFragment.TAG);
            }
        } else if (addMemberSheet != null) {
            addMemberSheet.dismiss();
        }

        binding.loadingState.setVisibility(state.isLoading() || state.isBusy() ? View.VISIBLE : View.GONE);
    }

    private static boolean mutedNow(@NonNull GroupDetailUiState state) {
        return GroupDetailViewModelSupport.isMutedAt(
                state.isMuted(), state.getMutedUntilEpochMs(), System.currentTimeMillis());
    }

    private void onMuteClicked() {
        GroupDetailUiState state = viewModel.getUiState().getValue();
        // Route every tap through the dialog with the live flag: presets when
        // unmuted, the dialog's Unmute item when muted — the hardcoded false used
        // to make that branch dead code from this entry too.
        dialogTracker.track(ConversationPreferenceMenu.showMutePresets(
                requireContext(), state != null && mutedNow(state), preferenceListener()));
    }

    private ConversationPreferenceMenu.Listener preferenceListener() {
        return new ConversationPreferenceMenu.Listener() {
            @Override
            public void onMute(@Nullable java.time.Instant until) {
                viewModel.muteConversation(until);
            }

            @Override
            public void onUnmute() {
                viewModel.unmuteConversation();
            }

            @Override
            public void onArchive(boolean archive) {}
        };
    }

    private void showPreferenceFeedback(@NonNull GroupDetailEvent.PreferenceFeedback feedback) {
        if (binding == null) {
            return;
        }
        Snackbar snackbar = Snackbar.make(
                binding.getRoot(),
                feedback.isMuted() ? R.string.conversation_muted : R.string.conversation_unmuted,
                Snackbar.LENGTH_LONG);
        Runnable undo = feedback.getUndo();
        if (undo != null) {
            snackbar.setDuration(SnackbarDurations.UNDO_MS);
            snackbar.setAction(R.string.action_undo, ignored -> undo.run());
        }
        snackbar.show();
    }

    private void showRemoveDialog(@NonNull GroupMember member) {
        if (removeDialog != null && removeDialog.isShowing()) {
            return;
        }
        removeDialog = FormDialogs.markDestructive(
                new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.action_remove_member)
                .setMessage(getString(R.string.group_remove_member_confirm, member.getDisplayName()))
                .setNegativeButton(R.string.action_cancel, (d, w) -> viewModel.dismissRemoveMember())
                .setPositiveButton(R.string.action_remove, (d, w) -> viewModel.confirmRemoveMember())
                .setOnCancelListener(d -> viewModel.dismissRemoveMember())
                .setOnDismissListener(d -> removeDialog = null)
                .show());
    }

    private void onLeaveClicked() {
        int explanation = viewModel.onlyAdminLeaveExplanation();
        if (explanation != 0) {
            showOnlyAdminLeaveDialog(explanation);
            return;
        }
        viewModel.requestLeave();
    }

    private void showOnlyAdminLeaveDialog(int message) {
        if (onlyAdminDialog != null && onlyAdminDialog.isShowing()) {
            return;
        }
        onlyAdminDialog = new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.action_leave_group)
                .setMessage(message)
                .setPositiveButton(R.string.action_close, null)
                .setOnDismissListener(dialog -> onlyAdminDialog = null)
                .show();
    }

    private void showLeaveDialog() {
        if (leaveDialog != null && leaveDialog.isShowing()) {
            return;
        }
        leaveDialog = FormDialogs.markDestructive(
                new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.action_leave_group)
                .setMessage(R.string.group_leave_confirm)
                .setNegativeButton(R.string.action_cancel, (d, w) -> viewModel.dismissLeave())
                .setPositiveButton(R.string.action_leave_group, (d, w) -> viewModel.confirmLeave())
                .setOnCancelListener(d -> viewModel.dismissLeave())
                .setOnDismissListener(d -> leaveDialog = null)
                .show());
    }

    private void showRenameDialog(@NonNull GroupDetailUiState state) {
        if (renameDialog == null) {
            TextInputLayout inputLayout = new TextInputLayout(
                    FormDialogs.dialogContext(requireContext()),
                    null,
                    com.google.android.material.R.attr.textInputStyle);
            inputLayout.setHint(getString(R.string.group_name_label));
            renameInput = new TextInputEditText(inputLayout.getContext());
            renameInput.setSingleLine(true);
            renameInput.setFilters(new InputFilter[] { new InputFilter.LengthFilter(80) });
            renameInput.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                    if (!renderingRename) {
                        viewModel.onRenameInputChange(s.toString());
                    }
                }
                @Override public void afterTextChanged(Editable s) {}
            });
            inputLayout.addView(renameInput);
            LinearLayout container = new LinearLayout(requireContext());
            int pad = getResources().getDimensionPixelSize(R.dimen.dialog_padding);
            container.setPadding(pad, pad, pad, 0);
            container.addView(inputLayout, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            renameDialog = new MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.action_rename_group)
                    .setView(FormDialogs.scrollableBody(container))
                    .setNegativeButton(R.string.action_cancel, (d, w) -> viewModel.dismissRename())
                    .setPositiveButton(R.string.action_save, (d, w) -> viewModel.confirmRename())
                    .setOnCancelListener(d -> viewModel.dismissRename())
                    .setOnDismissListener(d -> {
                        renameDialog = null;
                        renameInput = null;
                    })
                    .show();
            FormDialogs.resizeAboveIme(renameDialog);
        }
        if (renameInput != null) {
            renderingRename = true;
            if (!renameInput.getText().toString().equals(state.getRenameInput())) {
                renameInput.setText(state.getRenameInput());
            }
            renderingRename = false;
        }
        // Save stays disabled while blank or unchanged, so a
        // no-op or blank tap cannot pretend to save.
        if (renameDialog != null) {
            String trimmed = state.getRenameInput().trim();
            renameDialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(
                    !trimmed.isEmpty() && !trimmed.equals(state.getTitle()));
        }
    }

    @Nullable
    private AddMemberSheetFragment addMemberSheet() {
        Fragment sheet = getChildFragmentManager().findFragmentByTag(AddMemberSheetFragment.TAG);
        return sheet instanceof AddMemberSheetFragment ? (AddMemberSheetFragment) sheet : null;
    }

    @Override
    public void onDestroyView() {
        if (infoActions != null) infoActions.onPaused();
        infoActions = null;
        dialogTracker.dismissAll();
        if (renameDialog != null) {
            renameDialog.dismiss();
        }
        if (removeDialog != null) {
            removeDialog.dismiss();
        }
        if (leaveDialog != null) {
            leaveDialog.dismiss();
        }
        if (onlyAdminDialog != null) {
            onlyAdminDialog.dismiss();
        }
        if (binding != null) {
            binding.memberList.setAdapter(null);
        }
        memberAdapter = null;
        super.onDestroyView();
        binding = null;
    }
}
