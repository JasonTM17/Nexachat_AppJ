package com.nexachat.feature.encryption.ui;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.navigation.fragment.NavHostFragment;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.nexachat.BuildConfig;
import com.nexachat.R;
import com.nexachat.core.network.dto.E2eeDeviceDtos.MemberDeviceDto;
import com.nexachat.feature.ui.model.FormDialogs;
import dagger.hilt.android.AndroidEntryPoint;
import com.nexachat.feature.encryption.model.EncryptionDeviceLabels;
import com.nexachat.feature.encryption.model.VerificationCodeText;
import com.nexachat.feature.encryption.viewmodel.EncryptionViewModel;
/**
 * Per-conversation encryption screen: e2ee toggle with enable/disable
 * confirmation, the NC1 keyset-verification code for direct chats, and the
 * member-device list. Server error codes map to localized strings; unknown
 * codes fall back to a generic error.
 */
@AndroidEntryPoint
public final class EncryptionFragment extends Fragment {

    private EncryptionViewModel viewModel;
    private MaterialSwitch toggle;
    private View loadingIndicator;
    private TextView status;
    private TextView verificationCode;
    private TextView verifyHint;
    private ImageView trustIcon;
    private TextView trustStateText;
    private View verifyButton;
    private View verificationCard;
    private View devicesCard;
    private LinearLayout devicesList;
    private TextView directoryHint;
    private com.nexachat.core.ui.components.ErrorStateView errorState;
    private String peerName;
    private String conversationId = "";
    private android.widget.CompoundButton.OnCheckedChangeListener toggleListener;
    private boolean syncingToggle;
    @Nullable private AlertDialog activeDialog;

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        viewModel = new ViewModelProvider(this).get(EncryptionViewModel.class);
        Bundle args = getArguments();
        peerName = args != null ? args.getString("peerName") : null;
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
            @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_encryption, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        if (!BuildConfig.E2EE_SETTINGS_UI_ENABLED && !viewModel.isSettingsUiAllowed()) {
            NavHostFragment.findNavController(this).navigateUp();
            return;
        }
        toggle = view.findViewById(R.id.e2eeToggle);
        loadingIndicator = view.findViewById(R.id.e2eeLoading);
        status = view.findViewById(R.id.e2eeStatus);
        verificationCard = view.findViewById(R.id.verificationCard);
        verificationCode = view.findViewById(R.id.verificationCode);
        verifyHint = view.findViewById(R.id.verifyHint);
        trustIcon = view.findViewById(R.id.trustIcon);
        trustStateText = view.findViewById(R.id.trustStateText);
        verifyButton = view.findViewById(R.id.verifyButton);
        devicesCard = view.findViewById(R.id.devicesCard);
        devicesList = view.findViewById(R.id.devicesList);
        directoryHint = view.findViewById(R.id.e2eeDirectoryHint);
        errorState = view.findViewById(R.id.e2eeErrorState);
        errorState.setOnRetry(() -> viewModel.load(conversationId));
        view.<com.google.android.material.appbar.MaterialToolbar>findViewById(R.id.toolbar)
                .setNavigationOnClickListener(ignored ->
                        NavHostFragment.findNavController(this).navigateUp());
        view.findViewById(R.id.copyCodeButton).setOnClickListener(v -> {
            EncryptionViewModel.UiState state = viewModel.getUiState().getValue();
            if (state == null || state.verificationCode == null) {
                return;
            }
            android.content.ClipboardManager clipboard =
                    (android.content.ClipboardManager) requireContext()
                            .getSystemService(android.content.Context.CLIPBOARD_SERVICE);
            if (clipboard == null) {
                return;
            }
            clipboard.setPrimaryClip(android.content.ClipData.newPlainText(
                    getString(R.string.e2ee_safety_code_title), state.verificationCode));
            com.google.android.material.snackbar.Snackbar.make(
                    view, R.string.copied_to_clipboard,
                    com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show();
        });
        verifyButton.setOnClickListener(v -> showVerifyConfirmation());

        toggleListener = (button, checked) -> {
            if (syncingToggle) {
                return;
            }
            // Revert the visual change; the confirmed state comes from render().
            syncingToggle = true;
            try {
                toggle.setChecked(!checked);
            } finally {
                syncingToggle = false;
            }
            showToggleConfirmation(checked);
        };
        toggle.setOnCheckedChangeListener(toggleListener);

        viewModel.getUiState().observe(getViewLifecycleOwner(), this::render);
        Bundle args = getArguments();
        if (args != null) {
            conversationId = args.getString("conversationId", "");
            viewModel.load(conversationId);
        }
    }

    private void showToggleConfirmation(boolean enabling) {
        EncryptionViewModel.UiState state = viewModel.getUiState().getValue();
        int body;
        if (enabling) {
            body = R.string.e2ee_enable_confirm_body;
        } else {
            // When reactivation is unavailable the disable warning must say so.
            boolean canReactivate = state != null && state.activationAllowed;
            body = canReactivate ? R.string.e2ee_disable_confirm_body
                    : R.string.e2ee_disable_confirm_body_unavailable;
        }
        if (activeDialog != null) {
            activeDialog.dismiss();
            activeDialog = null;
        }
        AlertDialog confirm = new MaterialAlertDialogBuilder(requireContext())
                .setTitle(enabling ? R.string.e2ee_enable_confirm_title
                        : R.string.e2ee_disable_confirm_title)
                .setMessage(body)
                .setPositiveButton(enabling ? R.string.e2ee_action_turn_on
                                : R.string.e2ee_action_turn_off,
                        (d, w) -> viewModel.setEnabled(enabling))
                .setNegativeButton(R.string.action_cancel, null)
                .show();
        activeDialog = confirm;
        confirm.setOnDismissListener(d -> {
            if (activeDialog == confirm) {
                activeDialog = null;
            }
        });
        if (!enabling) {
            // Turning E2EE off is the destructive half of the same confirm.
            FormDialogs.markDestructive(confirm);
        }
    }

    private void showVerifyConfirmation() {
        if (activeDialog != null) {
            activeDialog.dismiss();
            activeDialog = null;
        }
        String name = peerName == null || peerName.isBlank()
                ? getString(R.string.e2ee_peer_fallback) : peerName;
        AlertDialog dialog = new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.e2ee_verify_confirm_title)
                .setMessage(getString(R.string.e2ee_verify_confirm_body, name))
                .setPositiveButton(R.string.e2ee_action_mark_verified,
                        (d, w) -> viewModel.confirmVerified())
                .setNegativeButton(R.string.action_cancel, null)
                .show();
        activeDialog = dialog;
        dialog.setOnDismissListener(d -> {
            if (activeDialog == dialog) {
                activeDialog = null;
            }
        });
    }

    private void showRemoveDeviceConfirmation(@NonNull String deviceId) {
        if (activeDialog != null) {
            activeDialog.dismiss();
            activeDialog = null;
        }
        AlertDialog dialog = new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.e2ee_remove_device_confirm_title)
                .setMessage(R.string.e2ee_remove_device_confirm_body)
                .setPositiveButton(R.string.e2ee_action_remove_device,
                        (d, w) -> viewModel.revokeDevice(deviceId))
                .setNegativeButton(R.string.action_cancel, null)
                .show();
        activeDialog = dialog;
        dialog.setOnDismissListener(d -> {
            if (activeDialog == dialog) {
                activeDialog = null;
            }
        });
        FormDialogs.markDestructive(dialog);
    }

    @Override
    public void onDestroyView() {
        if (activeDialog != null) {
            activeDialog.dismiss();
            activeDialog = null;
        }
        if (toggle != null) {
            toggle.setOnCheckedChangeListener(null);
        }
        toggle = null;
        loadingIndicator = null;
        status = null;
        verificationCode = null;
        verifyHint = null;
        trustIcon = null;
        trustStateText = null;
        verifyButton = null;
        verificationCard = null;
        devicesCard = null;
        devicesList = null;
        directoryHint = null;
        errorState = null;
        super.onDestroyView();
    }

    private void render(@NonNull EncryptionViewModel.UiState state) {
        toggle.setEnabled(!state.busy && !state.loading
                && (state.enabled || state.activationAllowed));
        syncingToggle = true;
        try {
            toggle.setChecked(state.enabled);
        } finally {
            syncingToggle = false;
        }

        loadingIndicator.setVisibility(
                state.loading || state.busy ? View.VISIBLE : View.GONE);

        if (state.errorCode != null) {
            status.setVisibility(View.VISIBLE);
            status.setTextColor(MaterialColors.getColor(
                    status, StatusRules.statusTextColorAttr(state)));
            status.setText(errorText(state.errorCode));
        } else if (!state.loading && !state.enabled && !state.activationAllowed) {
            // The disabled toggle must explain itself even before any attempt.
            status.setVisibility(View.VISIBLE);
            status.setTextColor(MaterialColors.getColor(
                    status, StatusRules.statusTextColorAttr(state)));
            status.setText(R.string.e2ee_activation_unavailable);
        } else if (!state.loading && state.enabled) {
            status.setVisibility(View.VISIBLE);
            status.setTextColor(MaterialColors.getColor(
                    status, com.google.android.material.R.attr.colorOnSurfaceVariant));
            status.setText(state.protocolVersion == 2
                    ? R.string.e2ee_protocol_v2 : R.string.e2ee_protocol_v1);
        } else if (!state.loading && state.requireV2) {
            status.setVisibility(View.VISIBLE);
            status.setTextColor(MaterialColors.getColor(
                    status, com.google.android.material.R.attr.colorOnSurfaceVariant));
            status.setText(R.string.e2ee_v2_required_hint);
        } else {
            status.setVisibility(View.GONE);
        }

        if (state.verificationCode == null) {
            verificationCard.setVisibility(View.GONE);
        } else {
            verificationCard.setVisibility(View.VISIBLE);
            verificationCode.setText(VerificationCodeText.lines(state.verificationCode));
            String name = peerName == null || peerName.isBlank()
                    ? getString(R.string.e2ee_peer_fallback) : peerName;
            verifyHint.setText(getString(R.string.e2ee_safety_code_body, name));
            renderTrustRow(state.trust);
            verifyButton.setVisibility(state.trust == EncryptionViewModel.Trust.VERIFIED
                    ? View.GONE : View.VISIBLE);
            verifyButton.setEnabled(!state.verifyBusy && !state.busy && !state.loading
                    && state.trust != EncryptionViewModel.Trust.UNAVAILABLE);
        }

        devicesList.removeAllViews();
        int rowCount = 0;
        int rowPadding = getResources().getDimensionPixelSize(R.dimen.space_xs);
        String currentId = viewModel.currentDeviceId();
        String myUserId = viewModel.currentUserId();
        for (MemberDeviceDto d : state.devices) {
            // Malformed directory rows are skipped, never rendered as blanks.
            if (d == null || d.getUserId() == null || d.getUserId().isBlank()
                    || d.getDeviceId() == null || d.getDeviceId().isBlank()
                    || d.getPublicKey() == null || d.getPublicKey().isBlank()) {
                continue;
            }
            LinearLayout rowContainer = new LinearLayout(requireContext());
            rowContainer.setOrientation(LinearLayout.HORIZONTAL);
            TextView row = new TextView(requireContext());
            String shortId = d.getDeviceId().length() > 8
                    ? d.getDeviceId().substring(0, 8) : d.getDeviceId();
            String label;
            if (EncryptionDeviceLabels.isOwnDevice(d, myUserId, currentId)) {
                label = getString(R.string.e2ee_device_row, shortId);
                if (d.getDeviceId().equals(currentId)) {
                    label += " · " + getString(R.string.e2ee_this_device);
                }
            } else if (peerName != null && !peerName.isBlank()) {
                label = getString(R.string.e2ee_device_row_owner, peerName, shortId);
            } else {
                label = getString(R.string.e2ee_device_row, shortId);
            }
            boolean supportsV2 = d.getSigningPublicKey() != null
                    && !d.getSigningPublicKey().isBlank();
            label += " · " + getString(supportsV2
                    ? R.string.e2ee_device_badge_v2 : R.string.e2ee_device_badge_v1);
            String fp = EncryptionDeviceLabels.shortFingerprint(d.getPublicKey());
            if (!fp.isEmpty()) {
                label += "\n" + fp;
            }
            row.setText(label);
            row.setTextAppearance(R.style.TextAppearance_NexaChat_BodyMedium);
            row.setPadding(0, rowPadding, 0, rowPadding);
            row.setLayoutParams(new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            rowContainer.addView(row);
            // Only this account's other installations can be removed here.
            // The current device stays until sign-out (which wipes its key),
            // and a peer's devices are not ours to revoke.
            if (myUserId != null && myUserId.equals(d.getUserId())
                    && currentId != null && !currentId.equals(d.getDeviceId())) {
                MaterialButton revoke = new MaterialButton(requireContext(), null,
                        com.google.android.material.R.attr.materialButtonOutlinedStyle);
                revoke.setText(R.string.e2ee_action_remove_device);
                revoke.setContentDescription(getString(
                        R.string.e2ee_cd_remove_device, shortId));
                revoke.setAllCaps(false);
                revoke.setEnabled(!state.busy && !state.loading);
                revoke.setOnClickListener(v -> showRemoveDeviceConfirmation(d.getDeviceId()));
                rowContainer.addView(revoke);
            }
            devicesList.addView(rowContainer);
            rowCount++;
        }
        devicesCard.setVisibility(rowCount == 0 ? View.GONE : View.VISIBLE);
        directoryHint.setVisibility(
                StatusRules.showDirectoryHint(state) ? View.VISIBLE : View.GONE);

        // An initial-load failure leaves nothing on screen but a one-line
        // status; surface the shared error state with a retry instead. Once
        // any conversation data made it through, later errors (toggle,
        // verify) keep their inline status treatment.
        boolean loadFailed = state.errorCode != null && !state.loading
                && !state.enabled && state.devices.isEmpty()
                && state.verificationCode == null;
        errorState.setVisibility(loadFailed ? View.VISIBLE : View.GONE);
        if (loadFailed) {
            errorState.setMessage(errorText(state.errorCode));
        }
    }

    /**
     * The state row reports exactly one status — not verified, verified,
     * changed, or unreadable — announced once by the text; the tinted icon is
     * decorative and marked not important for accessibility.
     */
    private void renderTrustRow(@NonNull EncryptionViewModel.Trust trust) {
        int textRes;
        int iconRes;
        int colorAttr;
        switch (trust) {
            case VERIFIED:
                textRes = R.string.e2ee_verify_state_verified;
                iconRes = R.drawable.ic_check_circle;
                colorAttr = androidx.appcompat.R.attr.colorPrimary;
                break;
            case CHANGED:
                textRes = R.string.e2ee_verify_state_changed;
                iconRes = R.drawable.ic_error_outline;
                colorAttr = androidx.appcompat.R.attr.colorError;
                break;
            case UNAVAILABLE:
                textRes = R.string.e2ee_verify_state_unavailable;
                iconRes = R.drawable.ic_error_outline;
                colorAttr = com.google.android.material.R.attr.colorOnSurfaceVariant;
                break;
            case NOT_VERIFIED:
            default:
                textRes = R.string.e2ee_verify_state_not_verified;
                iconRes = R.drawable.ic_help_outline;
                colorAttr = com.google.android.material.R.attr.colorOnSurfaceVariant;
                break;
        }
        trustStateText.setText(textRes);
        trustStateText.setTextColor(MaterialColors.getColor(trustStateText, colorAttr));
        trustIcon.setImageResource(iconRes);
        trustIcon.setImageTintList(android.content.res.ColorStateList.valueOf(
                MaterialColors.getColor(trustIcon, colorAttr)));
    }

    @NonNull
    private String errorText(@NonNull String code) {
        switch (code) {
            case "E2EE_PEER_NOT_READY":
                String name = peerName == null || peerName.isBlank()
                        ? getString(R.string.e2ee_peer_fallback) : peerName;
                return getString(R.string.e2ee_error_peer_not_ready, name);
            case "E2EE_UNSUPPORTED_CONVERSATION":
                return getString(R.string.e2ee_error_unsupported);
            case "E2EE_DEVICE_LIMIT":
                return getString(R.string.e2ee_error_limit);
            case "E2EE_DEVICE_CONFLICT":
                return getString(R.string.e2ee_error_conflict);
            case "E2EE_KEYSET_CHANGED":
                return getString(R.string.e2ee_code_changed_refresh);
            case "E2EE_V1_ACTIVATION_DISABLED":
                return getString(R.string.e2ee_activation_unavailable);
            case "E2EE_V2_REQUIRED":
                return getString(R.string.e2ee_error_v2_required);
            default:
                return getString(R.string.error_generic);
        }
    }

    /** Pure presentation rules for the status line and the directory caption. */
    public static final class StatusRules {
        private StatusRules() { }

        /** Only a server failure is an error; the resting unavailability note is informational. */
        public static int statusTextColorAttr(@NonNull EncryptionViewModel.UiState state) {
            return state.errorCode != null
                    ? androidx.appcompat.R.attr.colorError
                    : com.google.android.material.R.attr.colorOnSurfaceVariant;
        }

        /** Two or more listed devices in an enabled chat without a verification
         *  code can only mean the roster produced no direct transcript: a
         *  complete direct directory always yields a code. */
        public static boolean showDirectoryHint(@NonNull EncryptionViewModel.UiState state) {
            return state.enabled && state.verificationCode == null
                    && state.devices.size() >= 2;
        }
    }
}
