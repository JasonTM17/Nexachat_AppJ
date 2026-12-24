package com.nexachat.feature.bot.owner.ui;


import com.nexachat.feature.bot.owner.support.BotTokenReceipt;
import com.nexachat.feature.bot.owner.dto.FreshBotCredentialDto;
import com.nexachat.feature.bot.owner.model.FreshTokenEvent;
import com.nexachat.feature.bot.owner.repository.MyBotsRepository;
import com.nexachat.feature.bot.owner.viewmodel.MyBotsViewModel;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos;
import android.content.DialogInterface;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.view.ViewCompat;
import androidx.lifecycle.ViewModelProvider;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputLayout;
import com.nexachat.R;
import com.nexachat.databinding.SheetBotCreateBinding;
import com.nexachat.feature.bot.owner.viewmodel.MyBotsViewModel.Mutation;
import com.nexachat.feature.ui.model.ImeInsets;
import com.nexachat.feature.ui.ui.NexaBottomSheetFragment;
import dagger.hilt.android.AndroidEntryPoint;

/**
 * Native owner bot creation sheet. Username, bot name and description keep the
 * approved order and server-matching local validation (5–32 with {@code bot}
 * suffix, 1–60 name, 0–512 description). The view model owns the idempotency
 * operation UUID and pending/uncertain admission; this sheet never retries a
 * credential mutation, consumes a fresh token only through the one-time
 * {@link FreshTokenEvent}/{@link BotTokenReceipt} channel, and closes back to
 * the current owner list without storing or replaying any token.
 */
@AndroidEntryPoint
public final class BotCreateBottomSheetFragment extends NexaBottomSheetFragment {
    public static final String TAG = "bot_create_sheet";

    private SheetBotCreateBinding binding;
    private MyBotsViewModel viewModel;
    @Nullable private BotTokenReceipt receipt;
    @Nullable private MyBotsViewModel.State previousState;
    private boolean awaitingCredential;
    private boolean receivedCredential;
    private long attemptSessionEpoch = Long.MIN_VALUE;
    private int messageRes;
    private boolean messageIsError;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        binding = SheetBotCreateBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        viewModel = new ViewModelProvider(requireActivity()).get(MyBotsViewModel.class);
        ViewCompat.setAccessibilityHeading(binding.botCreateTitle, true);
        addClearErrorWatcher(binding.botCreateUsernameInput, binding.botCreateUsernameLayout);
        addClearErrorWatcher(binding.botCreateNameInput, binding.botCreateNameLayout);
        addClearErrorWatcher(binding.botCreateDescriptionInput,
                binding.botCreateDescriptionLayout);
        binding.botCreateButton.setOnClickListener(v -> submit());
        binding.botCreateCloseButton.setOnClickListener(v -> attemptClose());
        binding.botCreateRefreshButton.setOnClickListener(v -> {
            if (viewModel != null) viewModel.refreshList();
        });
        OnBackPressedCallback backCallback = new OnBackPressedCallback(true) {
            @Override public void handleOnBackPressed() {
                attemptClose();
            }
        };
        requireActivity().getOnBackPressedDispatcher()
                .addCallback(getViewLifecycleOwner(), backCallback);
        ImeInsets.applySystemBarBottomPadding(view);
        viewModel.getUiState().observe(getViewLifecycleOwner(), this::onStateChanged);
        onStateChanged(viewModel.getCurrentState());
    }

    private void addClearErrorWatcher(@NonNull EditText input, @NonNull TextInputLayout layout) {
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count,
                                                    int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before,
                                                int count) { }
            @Override public void afterTextChanged(Editable s) {
                if (binding != null) layout.setError(null);
            }
        });
    }

    private void onStateChanged(@Nullable MyBotsViewModel.State state) {
        if (state == null || binding == null || viewModel == null) return;
        long epoch = state.getSessionEpoch();
        if (previousState != null) {
            boolean sessionChanged = previousState.getSessionEpoch() != epoch;
            boolean becameInactive = previousState.isSessionActive() && !state.isSessionActive();
            if (sessionChanged || becameInactive) {
                if (receipt != null) receipt.onSessionChanged();
                clearCredentialListener();
                if (isAdded()) dismissAllowingStateLoss();
                return;
            }
            handleMutationTransition(previousState, state);
        }
        previousState = state;
        render(state);
    }

    private void handleMutationTransition(@NonNull MyBotsViewModel.State previous,
                                          @NonNull MyBotsViewModel.State current) {
        boolean previousUncertain = previous.isCreateUncertain();
        boolean currentUncertain = current.isCreateUncertain();
        Mutation previousPending = previous.getPendingMutation();
        Mutation currentPending = current.getPendingMutation();
        if (previousPending == Mutation.CREATE && currentPending != Mutation.CREATE) {
            awaitingCredential = false;
            if (viewModel != null) viewModel.setCredentialListener(null);
            if (current.getMutationError() == null && !currentUncertain) {
                if (receivedCredential) {
                    setMessage(R.string.bot_owner_bot_created, false);
                } else {
                    setMessage(R.string.bot_token_lost, true);
                }
                clearForm();
                refreshListIfIdle();
            } else if (currentUncertain) {
                setMessage(R.string.bot_token_uncertain, true);
            } else {
                MyBotsRepository.Failure failure = current.getMutationError();
                setMessage(failureMessageRes(failure), true);
                showFailureField(failure);
            }
        }
        if (!previousUncertain && currentUncertain) {
            setMessage(R.string.bot_token_uncertain, true);
        } else if (previousUncertain && !currentUncertain) {
            awaitingCredential = false;
            if (viewModel != null) viewModel.setCredentialListener(null);
            setMessage(R.string.bot_token_lost, true);
            clearForm();
            refreshListIfIdle();
        }
    }

    /** Issues one authoritative list read unless the owner list already started one. */
    private void refreshListIfIdle() {
        if (viewModel == null) return;
        MyBotsViewModel.State latest = viewModel.getCurrentState();
        if (!latest.isLoadingList() && !latest.isLoadingMore()) {
            viewModel.refreshList();
        }
    }

    private void submit() {
        if (binding == null || viewModel == null || awaitingCredential) return;
        MyBotsViewModel.State state = viewModel.getCurrentState();
        if (!canCreate(state)) return;
        String username = inputText(binding.botCreateUsernameInput).trim();
        String displayName = inputText(binding.botCreateNameInput).trim();
        String description = inputText(binding.botCreateDescriptionInput);
        binding.botCreateUsernameLayout.setError(null);
        binding.botCreateNameLayout.setError(null);
        binding.botCreateDescriptionLayout.setError(null);
        boolean valid = true;
        EditText firstInvalid = null;
        if (!OwnerBotDtos.isValidUsername(username)) {
            binding.botCreateUsernameLayout.setError(
                    getString(R.string.bot_owner_validation_failed));
            valid = false;
            firstInvalid = binding.botCreateUsernameInput;
        }
        if (!OwnerBotDtos.isValidDisplayName(displayName)) {
            binding.botCreateNameLayout.setError(getString(R.string.bot_owner_validation_failed));
            valid = false;
            if (firstInvalid == null) firstInvalid = binding.botCreateNameInput;
        }
        if (!OwnerBotDtos.isValidDescription(description)) {
            binding.botCreateDescriptionLayout.setError(
                    getString(R.string.bot_owner_validation_failed));
            valid = false;
            if (firstInvalid == null) firstInvalid = binding.botCreateDescriptionInput;
        }
        if (!valid) {
            setMessage(R.string.bot_owner_validation_failed, true);
            if (firstInvalid != null) firstInvalid.requestFocus();
            render(state);
            return;
        }
        receivedCredential = false;
        awaitingCredential = true;
        attemptSessionEpoch = state.getSessionEpoch();
        setMessage(0, false);
        final long expectedEpoch = attemptSessionEpoch;
        viewModel.setCredentialListener((botId, operationId, credential) ->
                onFreshCredential(botId, operationId, credential, expectedEpoch));
        boolean started;
        try {
            started = viewModel.createBot(username, displayName,
                    description.isEmpty() ? null : description);
        } catch (RuntimeException failure) {
            clearCredentialListener();
            setMessage(R.string.bot_owner_save_error, true);
            render(viewModel.getCurrentState());
            return;
        }
        if (!started) {
            clearCredentialListener();
            MyBotsRepository.Failure failure = viewModel.getCurrentState().getMutationError();
            setMessage(failure == null ? R.string.bot_owner_save_error
                    : failureMessageRes(failure), true);
            showFailureField(failure);
        }
        render(viewModel.getCurrentState());
    }

    private void onFreshCredential(@NonNull String botId, @NonNull String operationId,
                                   @NonNull FreshBotCredentialDto credential,
                                   long expectedEpoch) {
        if (!awaitingCredential || viewModel == null) {
            credential.takeToken();
            return;
        }
        awaitingCredential = false;
        viewModel.setCredentialListener(null);
        MyBotsViewModel.State state = viewModel.getCurrentState();
        if (state.getSessionEpoch() != expectedEpoch) {
            credential.takeToken();
            return;
        }
        FreshTokenEvent.Scope scope = new FreshTokenEvent.Scope(
                state.getSessionEpoch(), botId, operationId);
        FreshTokenEvent event = FreshTokenEvent.fromCredential(scope, credential);
        if (event == null) {
            credential.takeToken();
            return;
        }
        receivedCredential = showReceipt(event, scope);
    }

    private boolean showReceipt(@NonNull FreshTokenEvent event,
                                @NonNull FreshTokenEvent.Scope scope) {
        if (!isAdded() || viewModel == null) {
            event.dismiss();
            return false;
        }
        if (receipt == null) receipt = BotTokenReceipt.create(requireContext());
        MyBotsViewModel.State state = viewModel.getCurrentState();
        return receipt.show(event, scope, isResumed() && state.isForeground(),
                state.isSessionActive());
    }

    private void render(@Nullable MyBotsViewModel.State state) {
        if (binding == null || state == null) return;
        boolean pending = state.getPendingMutation() == Mutation.CREATE || awaitingCredential;
        boolean uncertain = state.isCreateUncertain();
        boolean active = state.isSessionActive();
        boolean fieldsEnabled = active && !pending && state.getPendingMutation() == null
                && !uncertain;
        binding.botCreateUsernameInput.setEnabled(fieldsEnabled);
        binding.botCreateNameInput.setEnabled(fieldsEnabled);
        binding.botCreateDescriptionInput.setEnabled(fieldsEnabled);
        binding.botCreateButton.setEnabled(canCreate(state) && !pending);
        binding.botCreateProgress.setVisibility(pending ? View.VISIBLE : View.GONE);
        binding.botCreateRefreshButton.setVisibility(uncertain ? View.VISIBLE : View.GONE);
        binding.botCreateRefreshButton.setEnabled(uncertain && !pending
                && !state.isLoadingList() && !state.isLoadingMore());
        binding.botCreateCloseButton.setEnabled(true);
        if (uncertain && messageRes == 0) {
            messageRes = R.string.bot_token_uncertain;
            messageIsError = true;
        }
        applyMessage();
    }

    private void applyMessage() {
        if (binding == null) return;
        if (messageRes == 0) {
            binding.botCreateMessage.setText("");
            binding.botCreateMessage.setVisibility(View.GONE);
            return;
        }
        binding.botCreateMessage.setText(messageRes);
        binding.botCreateMessage.setTextColor(MaterialColors.getColor(binding.botCreateMessage,
                messageIsError ? androidx.appcompat.R.attr.colorError
                        : com.google.android.material.R.attr.colorOnSurfaceVariant));
        binding.botCreateMessage.setVisibility(View.VISIBLE);
    }

    private void setMessage(int res, boolean error) {
        messageRes = res;
        messageIsError = error;
        applyMessage();
    }

    private void showFailureField(@Nullable MyBotsRepository.Failure failure) {
        if (binding == null || failure == null) return;
        if ("BOT_USERNAME_TAKEN".equals(failure.getCode())) {
            binding.botCreateUsernameLayout.setError(
                    getString(R.string.bot_owner_username_taken));
            binding.botCreateUsernameInput.requestFocus();
            return;
        }
        String field = failure.getField();
        if ("username".equals(field)) {
            binding.botCreateUsernameLayout.setError(
                    getString(R.string.bot_owner_validation_failed));
            binding.botCreateUsernameInput.requestFocus();
        } else if ("displayName".equals(field)) {
            binding.botCreateNameLayout.setError(
                    getString(R.string.bot_owner_validation_failed));
            binding.botCreateNameInput.requestFocus();
        } else if ("description".equals(field)) {
            binding.botCreateDescriptionLayout.setError(
                    getString(R.string.bot_owner_validation_failed));
            binding.botCreateDescriptionInput.requestFocus();
        }
    }

    static int failureMessageRes(@Nullable MyBotsRepository.Failure failure) {
        if (failure == null) return R.string.bot_owner_save_error;
        String code = failure.getCode();
        MyBotsRepository.Failure.Kind kind = failure.getKind();
        if ("BOT_USERNAME_TAKEN".equals(code)) return R.string.bot_owner_username_taken;
        if (kind == MyBotsRepository.Failure.Kind.VALIDATION) {
            if ("quota".equals(failure.getDetails().get("reason"))) {
                return R.string.bot_owner_limit_bots;
            }
            return R.string.bot_owner_validation_failed;
        }
        if (kind == MyBotsRepository.Failure.Kind.PAYLOAD_TOO_LARGE) {
            return R.string.bot_owner_validation_failed;
        }
        if (kind == MyBotsRepository.Failure.Kind.RATE_LIMITED) {
            return R.string.bot_error_rate_limit;
        }
        if (kind == MyBotsRepository.Failure.Kind.UNAUTHORIZED) {
            return R.string.bot_error_session;
        }
        return R.string.bot_owner_save_error;
    }

    private static boolean canCreate(@Nullable MyBotsViewModel.State state) {
        return state != null && state.isSessionActive()
                && state.getPendingMutation() == null
                && !state.isCreateUncertain();
    }

    private void clearForm() {
        if (binding == null) return;
        binding.botCreateUsernameInput.setText("");
        binding.botCreateNameInput.setText("");
        binding.botCreateDescriptionInput.setText("");
        binding.botCreateUsernameLayout.setError(null);
        binding.botCreateNameLayout.setError(null);
        binding.botCreateDescriptionLayout.setError(null);
    }

    private void attemptClose() {
        if (binding == null) {
            if (isAdded()) dismissAllowingStateLoss();
            return;
        }
        if (isDirty()) {
            if (!isAdded()) return;
            new MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.bot_owner_discard_title)
                    .setPositiveButton(R.string.bot_owner_discard_confirm,
                            (dialog, which) -> closeNow())
                    .setNegativeButton(R.string.bot_owner_discard_keep, (dialog, which) -> { })
                    .show();
        } else {
            closeNow();
        }
    }

    private void closeNow() {
        clearCredentialListener();
        if (isAdded()) dismiss();
    }

    private boolean isDirty() {
        return binding != null && (!inputText(binding.botCreateUsernameInput).isEmpty()
                || !inputText(binding.botCreateNameInput).isEmpty()
                || !inputText(binding.botCreateDescriptionInput).isEmpty());
    }

    private void clearCredentialListener() {
        awaitingCredential = false;
        if (viewModel != null) viewModel.setCredentialListener(null);
    }

    private static String inputText(@Nullable EditText input) {
        if (input == null || input.getText() == null) return "";
        return input.getText().toString();
    }

    @Override
    public void onResume() {
        super.onResume();
        if (viewModel != null) {
            viewModel.onHostForeground();
            if (receipt != null) receipt.onResume();
            render(viewModel.getCurrentState());
        }
    }

    @Override
    public void onStop() {
        if (receipt != null) receipt.onBackground();
        clearCredentialListener();
        if (viewModel != null) viewModel.onHostBackground();
        super.onStop();
    }

    @Override
    public void onDismiss(@NonNull DialogInterface dialog) {
        clearCredentialListener();
        super.onDismiss(dialog);
    }

    @Override
    public void onDestroyView() {
        if (receipt != null) {
            receipt.onDestroy();
            receipt = null;
        }
        clearCredentialListener();
        if (viewModel != null) viewModel.onHostDestroyed();
        binding = null;
        previousState = null;
        super.onDestroyView();
    }
}
