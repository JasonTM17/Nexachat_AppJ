package com.nexachat.feature.invite.ui;

import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.res.Configuration;
import android.os.Build;
import android.os.Bundle;
import android.os.PersistableBundle;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.navigation.fragment.NavHostFragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.snackbar.Snackbar;
import com.nexachat.R;
import com.nexachat.databinding.FragmentInviteManageBinding;
import com.nexachat.feature.invite.model.InviteHeaderLayoutPolicy;
import com.nexachat.feature.ui.model.FormDialogs;
import dagger.hilt.android.AndroidEntryPoint;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;
import com.nexachat.feature.invite.adapter.InviteRequestAdapter;
import com.nexachat.feature.invite.dto.InviteLinkResponse;
import com.nexachat.feature.invite.dto.JoinRequestResponse;
import com.nexachat.feature.invite.model.InviteFailure;
import com.nexachat.feature.invite.model.InviteFailureText;
import com.nexachat.feature.invite.viewmodel.InviteManageUiState;
import com.nexachat.feature.invite.viewmodel.InviteManageViewModel;
/** Group administrators create, share, rotate, and revoke invite links. */
@AndroidEntryPoint
public final class InviteManageFragment extends Fragment {
    private FragmentInviteManageBinding binding;
    private InviteManageViewModel viewModel;
    private InviteRequestAdapter requestAdapter;
    private String conversationId;
    private static final int DEFAULT_EXPIRY_DAYS = 7;
    private static final String STATE_EXPIRY_DAYS = "invite.expiryDays";
    private static final String STATE_MAX_USES = "invite.maxUses";
    private static final String STATE_APPROVAL_DRAFT = "invite.approvalDraft";
    private int expiryDays = DEFAULT_EXPIRY_DAYS;
    private int maxUses;
    private boolean approvalDraft;
    @Nullable private androidx.appcompat.app.AlertDialog expiryDialog;
    @Nullable private androidx.appcompat.app.AlertDialog maxUsesDialog;
    @Nullable private androidx.appcompat.app.AlertDialog revokeDialog;
    @Nullable private Boolean requestsHeaderStacked;

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (savedInstanceState != null) {
            expiryDays = savedInstanceState.getInt(STATE_EXPIRY_DAYS, DEFAULT_EXPIRY_DAYS);
            maxUses = savedInstanceState.getInt(STATE_MAX_USES, 0);
            approvalDraft = savedInstanceState.getBoolean(STATE_APPROVAL_DRAFT, false);
        }
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt(STATE_EXPIRY_DAYS, expiryDays);
        outState.putInt(STATE_MAX_USES, maxUses);
        outState.putBoolean(STATE_APPROVAL_DRAFT, approvalDraft);
    }

    @Nullable @Override
    public View onCreateView(
            @NonNull LayoutInflater inflater,
            @Nullable ViewGroup container,
            @Nullable Bundle state) {
        binding = FragmentInviteManageBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle state) {
        viewModel = new ViewModelProvider(this).get(InviteManageViewModel.class);
        requestAdapter = new InviteRequestAdapter((id, approve) -> {
            if (approve) viewModel.approve(id); else viewModel.reject(id);
        });
        binding.requestList.setLayoutManager(new LinearLayoutManager(requireContext()));
        binding.requestList.setAdapter(requestAdapter);
        binding.toolbar.setNavigationOnClickListener(
                ignored -> NavHostFragment.findNavController(this).navigateUp());
        requestsHeaderStacked = null;
        binding.requestsHeader.setTitle(getString(R.string.invite_requests_title));
        View.OnLayoutChangeListener headerLayoutListener =
                (v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) ->
                        applyRequestsHeaderLayout();
        binding.requestsHeaderRow.addOnLayoutChangeListener(headerLayoutListener);
        binding.refreshRequestsButton.addOnLayoutChangeListener(headerLayoutListener);
        binding.expiryButton.setOnClickListener(ignored -> showExpiryOptions());
        binding.maxUsesButton.setOnClickListener(ignored -> showMaxUsesOptions());
        updateOptionLabels();
        binding.createLinkButton.setOnClickListener(ignored -> createOrRotate());
        binding.approvalSwitch.setOnCheckedChangeListener((button, checked) -> {
            approvalDraft = checked;
            InviteManageUiState current = viewModel.getState().getValue();
            if (current != null && current.getLink() != null) {
                viewModel.setRequiresApproval(checked);
            }
        });
        binding.copyButton.setOnClickListener(ignored -> copyLink());
        binding.shareButton.setOnClickListener(ignored -> shareLink());
        binding.revokeButton.setOnClickListener(ignored -> confirmRevoke());
        binding.refreshRequestsButton.setOnClickListener(ignored -> refreshInviteData());
        viewModel.getState().observe(getViewLifecycleOwner(), this::render);

        conversationId = getArguments() == null
                ? null : getArguments().getString("conversationId");
        if (conversationId != null) {
            viewModel.load(conversationId);
        }
    }

    private void render(@NonNull InviteManageUiState state) {
        if (binding == null) return;
        boolean loadingVisible = state.isLoading();
        binding.loading.setVisibility(loadingVisible ? View.VISIBLE : View.GONE);
        // The XML already labels the indicator with loading_status; keep it.
        binding.loading.setContentDescription(
                loadingVisible ? getString(R.string.loading_status) : null);
        InviteLinkResponse link = state.getLink();
        boolean hasLink = link != null;
        binding.linkStatus.setVisibility(state.isLoaded() ? View.VISIBLE : View.GONE);
        if (hasLink && !state.isBusy()) {
            approvalDraft = link.requiresApproval;
        }
        binding.linkStatus.setText(hasLink ? R.string.invite_active_link : R.string.invite_no_link);
        binding.createLinkButton.setText(hasLink ? R.string.invite_rotate : R.string.invite_create);
        binding.createLinkButton.setEnabled(state.isLoaded() && !state.isBusy());
        binding.expiryButton.setEnabled(state.isLoaded() && !state.isBusy());
        binding.maxUsesButton.setEnabled(state.isLoaded() && !state.isBusy());
        binding.approvalSwitch.setEnabled(state.isLoaded() && !state.isBusy());
        binding.approvalSwitch.setOnCheckedChangeListener(null);
        boolean approvalChecked = hasLink
                ? (state.isBusy() ? approvalDraft : link.requiresApproval) : approvalDraft;
        binding.approvalSwitch.setChecked(approvalChecked);
        approvalDraft = approvalChecked;
        binding.approvalSwitch.setOnCheckedChangeListener((button, checked) -> {
            approvalDraft = checked;
            InviteManageUiState current = viewModel.getState().getValue();
            if (current != null && current.getLink() != null) {
                viewModel.setRequiresApproval(checked);
            }
        });

        if (hasLink) {
            if (link.maxUses == null) {
                binding.linkUsage.setText(
                        com.nexachat.res.QuantityStrings.inviteUsageUnlimited(
                                getResources(), link.useCount));
            } else {
                binding.linkUsage.setText(
                        com.nexachat.res.QuantityStrings.inviteUsageLimited(
                                getResources(), link.useCount, link.maxUses));
            }
            binding.linkUsage.setVisibility(View.VISIBLE);
            binding.linkExpiry.setVisibility(View.VISIBLE);
            binding.linkExpiry.setText(expiryText(link.expiresAt));
            binding.revokeButton.setVisibility(View.VISIBLE);
        } else {
            binding.linkUsage.setVisibility(View.GONE);
            binding.linkExpiry.setVisibility(View.GONE);
            binding.revokeButton.setVisibility(View.GONE);
        }

        String shareUrl = state.getShareUrl();
        boolean canShare = shareUrl != null;
        binding.shareUrl.setVisibility(canShare ? View.VISIBLE : View.GONE);
        binding.shareUrl.setText(canShare ? shareUrl : "");
        binding.shareActions.setVisibility(canShare ? View.VISIBLE : View.GONE);
        binding.shareHint.setVisibility(hasLink && !canShare ? View.VISIBLE : View.GONE);
        binding.copyButton.setEnabled(canShare && !state.isBusy());
        binding.shareButton.setEnabled(canShare && !state.isBusy());
        binding.revokeButton.setEnabled(hasLink && !state.isBusy());

        InviteFailure failure = state.getFailure();
        binding.errorText.setVisibility(failure == null ? View.GONE : View.VISIBLE);
        if (failure != null) {
            binding.errorText.setText(InviteFailureText.resource(failure));
        }
        List<JoinRequestResponse> requests = state.getRequests();
        requestAdapter.submitList(requests);
        requestAdapter.setActionsEnabled(state.isLoaded() && !state.isBusy());
        binding.emptyRequests.setVisibility(
                state.isLoaded() && requests.isEmpty() ? View.VISIBLE : View.GONE);
        boolean retryInitialLoad = failure != null && !state.isLoaded();
        binding.refreshRequestsButton.setText(retryInitialLoad
                ? R.string.action_retry : R.string.invite_refresh_requests);
        binding.refreshRequestsButton.setEnabled(!state.isBusy() && !state.isLoading());
    }

    private void refreshInviteData() {
        InviteManageUiState state = viewModel.getState().getValue();
        if (state != null && !state.isLoaded()) {
            if (conversationId != null && !conversationId.isBlank()) {
                viewModel.load(conversationId);
            }
            return;
        }
        viewModel.refreshRequests();
    }

    private void showExpiryOptions() {
        String[] labels = {
                getString(R.string.invite_expiry_never),
                getString(R.string.invite_expiry_one_day),
                getString(R.string.invite_expiry_one_week),
                getString(R.string.invite_expiry_thirty_days)
        };
        int selected = switch (expiryDays) {
            case 0 -> 0;
            case 1 -> 1;
            case 30 -> 3;
            default -> 2;
        };
        if (expiryDialog != null) {
            expiryDialog.dismiss();
        }
        androidx.appcompat.app.AlertDialog created = new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.invite_expiry)
                .setSingleChoiceItems(labels, selected, (dialog, which) -> {
                    expiryDays = switch (which) {
                        case 0 -> 0;
                        case 1 -> 1;
                        case 3 -> 30;
                        default -> 7;
                    };
                    updateOptionLabels();
                    dialog.dismiss();
                })
                .setNegativeButton(R.string.action_cancel, null)
                .create();
        expiryDialog = created;
        created.setOnDismissListener(d -> {
            if (expiryDialog == created) expiryDialog = null;
        });
        created.show();
    }

    private void showMaxUsesOptions() {
        String[] labels = {
                getString(R.string.invite_uses_unlimited),
                getString(R.string.invite_uses_one),
                getString(R.string.invite_uses_ten),
                getString(R.string.invite_uses_fifty)
        };
        int selected = switch (maxUses) {
            case 1 -> 1;
            case 10 -> 2;
            case 50 -> 3;
            default -> 0;
        };
        if (maxUsesDialog != null) {
            maxUsesDialog.dismiss();
        }
        androidx.appcompat.app.AlertDialog created = new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.invite_max_uses)
                .setSingleChoiceItems(labels, selected, (dialog, which) -> {
                    maxUses = switch (which) {
                        case 1 -> 1;
                        case 2 -> 10;
                        case 3 -> 50;
                        default -> 0;
                    };
                    updateOptionLabels();
                    dialog.dismiss();
                })
                .setNegativeButton(R.string.action_cancel, null)
                .create();
        maxUsesDialog = created;
        created.setOnDismissListener(d -> {
            if (maxUsesDialog == created) maxUsesDialog = null;
        });
        created.show();
    }

    private void createOrRotate() {
        String expiresAt = expiryDays == 0
                ? null : Instant.now().plus(Duration.ofDays(expiryDays)).toString();
        Integer max = maxUses == 0 ? null : maxUses;
        viewModel.createOrRotate(expiresAt, max, approvalDraft);
    }

    private void updateOptionLabels() {
        if (binding == null) return;
        String expiry = switch (expiryDays) {
            case 0 -> getString(R.string.invite_expiry_never);
            case 1 -> getString(R.string.invite_expiry_one_day);
            case 30 -> getString(R.string.invite_expiry_thirty_days);
            default -> getString(R.string.invite_expiry_one_week);
        };
        String uses = switch (maxUses) {
            case 1 -> getString(R.string.invite_uses_one);
            case 10 -> getString(R.string.invite_uses_ten);
            case 50 -> getString(R.string.invite_uses_fifty);
            default -> getString(R.string.invite_uses_unlimited);
        };
        binding.expiryButton.setText(getString(R.string.invite_expiry_value, expiry));
        binding.maxUsesButton.setText(getString(R.string.invite_max_uses_value, uses));
    }

    private void copyLink() {
        InviteManageUiState state = viewModel.getState().getValue();
        String url = state == null ? null : state.getShareUrl();
        if (url == null) return;
        ClipboardManager clipboard = requireContext().getSystemService(ClipboardManager.class);
        if (clipboard == null) return;
        ClipData clip = ClipData.newPlainText(getString(R.string.invite_manage_title), url);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            PersistableBundle extras = new PersistableBundle();
            extras.putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true);
            clip.getDescription().setExtras(extras);
        }
        clipboard.setPrimaryClip(clip);
        if (binding != null) {
            Snackbar.make(binding.getRoot(), R.string.invite_copy_done, Snackbar.LENGTH_SHORT).show();
        }
    }

    private void shareLink() {
        InviteManageUiState state = viewModel.getState().getValue();
        String url = state == null ? null : state.getShareUrl();
        if (url == null) return;
        Intent share = new Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, url);
        try {
            startActivity(Intent.createChooser(share, getString(R.string.invite_share_chooser)));
        } catch (android.content.ActivityNotFoundException | SecurityException ignored) {
            if (binding != null) {
                Snackbar.make(binding.getRoot(), R.string.error_generic, Snackbar.LENGTH_SHORT).show();
            }
        }
    }

    private void confirmRevoke() {
        if (revokeDialog != null) {
            revokeDialog.dismiss();
        }
        androidx.appcompat.app.AlertDialog created = new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.invite_revoke_title)
                .setMessage(R.string.invite_revoke_message)
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(R.string.invite_revoke, (dialog, which) -> viewModel.revoke())
                .create();
        revokeDialog = created;
        created.setOnDismissListener(d -> {
            if (revokeDialog == created) revokeDialog = null;
        });
        created.show();
        FormDialogs.markDestructive(created);
    }

    private String expiryText(@Nullable String value) {
        if (value == null) return getString(R.string.invite_expiry_never);
        try {
            java.util.Date date = java.util.Date.from(Instant.parse(value));
            String formatted = android.text.format.DateFormat
                    .getMediumDateFormat(requireContext()).format(date);
            return getString(R.string.invite_expiry_line, formatted);
        } catch (DateTimeParseException invalid) {
            return getString(R.string.invite_expiry_never);
        }
    }

    @Override
    public void onConfigurationChanged(@NonNull Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        // Font scale or width can change in place; re-measure once views relayout.
        requestsHeaderStacked = null;
        if (binding != null) {
            binding.requestsHeaderRow.post(this::applyRequestsHeaderLayout);
        }
    }

    /**
     * Keeps the section title beside the refresh action while its widest word
     * fits; otherwise stacks the action right-aligned below the full-width title
     * so large type on a narrow phone never breaks the title one letter per line.
     */
    private void applyRequestsHeaderLayout() {
        if (binding == null) return;
        LinearLayout row = binding.requestsHeaderRow;
        boolean stack = InviteHeaderLayoutPolicy.shouldStack(
                row.getWidth(),
                binding.refreshRequestsButton.getMeasuredWidth(),
                binding.requestsHeader.minWidthForLongestWord(),
                getResources().getDimensionPixelSize(R.dimen.space_sm));
        if (Boolean.valueOf(stack).equals(requestsHeaderStacked)) {
            return;
        }
        requestsHeaderStacked = stack;
        if (stack) {
            row.setOrientation(LinearLayout.VERTICAL);
            row.setGravity(Gravity.END);
            binding.requestsHeader.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            LinearLayout.LayoutParams buttonParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            buttonParams.topMargin = getResources().getDimensionPixelSize(R.dimen.space_xs);
            binding.refreshRequestsButton.setLayoutParams(buttonParams);
        } else {
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            binding.requestsHeader.setLayoutParams(new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            binding.refreshRequestsButton.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
    }

    @Override
    public void onDestroyView() {
        dismissTrackedDialogs();
        requestsHeaderStacked = null;
        if (binding != null) {
            binding.requestList.setAdapter(null);
        }
        super.onDestroyView();
        binding = null;
        requestAdapter = null;
    }

    private void dismissTrackedDialogs() {
        androidx.appcompat.app.AlertDialog expiry = expiryDialog;
        expiryDialog = null;
        if (expiry != null) expiry.dismiss();
        androidx.appcompat.app.AlertDialog uses = maxUsesDialog;
        maxUsesDialog = null;
        if (uses != null) uses.dismiss();
        androidx.appcompat.app.AlertDialog revoke = revokeDialog;
        revokeDialog = null;
        if (revoke != null) revoke.dismiss();
    }
}
