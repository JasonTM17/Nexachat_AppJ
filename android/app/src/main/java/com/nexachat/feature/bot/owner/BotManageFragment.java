package com.nexachat.feature.bot.owner;

import android.os.Bundle;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.inputmethod.EditorInfo;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.navigation.fragment.NavHostFragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.tabs.TabLayout;
import com.google.android.material.textfield.TextInputLayout;
import com.nexachat.R;
import com.nexachat.feature.bot.owner.BotCommandsEditorRules.FieldError;
import com.nexachat.feature.ui.FormDialogs;
import com.nexachat.feature.bot.owner.BotCommandsEditorRules.Row;
import com.nexachat.feature.bot.owner.MyBotsViewModel.DeliveryDraft;
import com.nexachat.feature.bot.owner.MyBotsViewModel.Mutation;
import com.nexachat.feature.bot.owner.OwnerBotDtos.DeliveryDto;
import com.nexachat.feature.bot.owner.OwnerBotDtos.OwnerBotDto;
import com.nexachat.feature.bot.owner.OwnerBotDtos.WebhookRequest;
import dagger.hilt.android.AndroidEntryPoint;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Native three-tab owner bot management screen (Profile, Commands, Delivery).
 * The screen is reached by the real {@code botManageFragment} destination with
 * a single validated UUID argument and drives the scoped owner view model:
 * confirmed responses, non-secret drafts, pending/uncertain admission and
 * destructive confirmations all come from current state. Fresh tokens are
 * consumed once by the foreground-only receipt; webhook secrets never leave
 * the owned transient draft and the secret editor holds a secure window lease
 * while visible.
 */
@AndroidEntryPoint
public final class BotManageFragment extends Fragment {
    public static final String ARG_BOT_ID = "botId";

    public enum Tab { PROFILE, COMMANDS, DELIVERY }

    public enum Confirmation {
        ROTATE_TOKEN, REVOKE_TOKEN, DELETE_BOT, EMPTY_COMMANDS, CLEAR_SECRET, DROP_PENDING
    }

    public record ActionOutcome(boolean started, @Nullable Confirmation confirmation,
                                @Nullable String field, boolean blocked) {
        static ActionOutcome startedNow() {
            return new ActionOutcome(true, null, null, false);
        }

        static ActionOutcome needs(Confirmation confirmation) {
            return new ActionOutcome(false, confirmation, null, false);
        }

        static ActionOutcome badField(String field) {
            return new ActionOutcome(false, null, field, true);
        }

        static ActionOutcome blockedNow() {
            return new ActionOutcome(false, null, null, true);
        }
    }

    public record BackAction(boolean requiresConfirmation) { }

    public record RemovedRow(Row row, int index) { }

    /** Delivers a consumed-once fresh credential event to the foreground receipt host. */
    public interface FreshTokenSink {
        void onFreshToken(@NonNull FreshTokenEvent event, @NonNull FreshTokenEvent.Scope scope);
    }

    /** Owned transient secret editor seam used by the controller and the Android host. */
    public interface SecretEditorSession {
        enum CloseReason { TAB_EXIT, BACKGROUND, DESTROY, SESSION, SUCCESS, FAILURE }

        boolean isActive();

        boolean open(boolean secretConfigured, @Nullable WebhookSecretDraft.Action initialAction);

        @Nullable
        WebhookSecretDraft.Action action();

        boolean hasSecret();

        boolean chooseAction(WebhookSecretDraft.Action action);

        boolean setSecret(@Nullable CharSequence value);

        @Nullable
        WebhookRequest buildRequest(@Nullable String url, boolean dropPendingUpdates);

        void onSaveSucceeded(boolean secretConfigured);

        void onSaveFailed(@Nullable MyBotsRepository.Failure failure);

        void close(CloseReason reason);
    }

    /**
     * Pure controller seam shared by the fragment and JVM action tests. All
     * admission checks read latest confirmed/session state, drafts remain in
     * the view model, destructive actions require explicit confirmation and
     * local validation never issues a repository call.
     */
    public static final class Controller {
        private final MyBotsViewModel vm;
        private final SecretEditorSession secretEditor;
        @Nullable private final FreshTokenSink tokenSink;
        private final List<RemovedRow> removedRows = new ArrayList<>();
        private Tab tab = Tab.PROFILE;
        @Nullable private String botId;
        @Nullable private MyBotsViewModel.State last;
        @Nullable private String pendingRotateOperationId;
        private boolean hostResumed = true;
        private boolean clearSecretConfirmed;
        private boolean dropPendingConfirmed;
        private boolean navigateBackAfterDelete;
        private boolean freshFailure;
        private int messageRes;
        private boolean messageIsError;

        public Controller(@NonNull MyBotsViewModel vm,
                          @NonNull SecretEditorSession secretEditor,
                          @Nullable FreshTokenSink tokenSink) {
            this.vm = Objects.requireNonNull(vm, "vm");
            this.secretEditor = Objects.requireNonNull(secretEditor, "secretEditor");
            this.tokenSink = tokenSink;
        }

        /** Validates and selects the UUID-only navigation argument. */
        public boolean openBot(@Nullable String rawBotId) {
            if (rawBotId == null || rawBotId.isBlank()) return false;
            String trimmed = rawBotId.trim();
            final String normalized;
            try {
                UUID parsed = UUID.fromString(trimmed);
                normalized = parsed.toString();
            } catch (IllegalArgumentException invalid) {
                return false;
            }
            if (!normalized.equalsIgnoreCase(trimmed)) return false;
            botId = normalized;
            return vm.selectBot(normalized);
        }

        @Nullable public String botId() { return botId; }

        public Tab currentTab() { return tab; }

        public int messageRes() { return messageRes; }

        public boolean messageIsError() { return messageIsError; }

        public boolean consumeFreshFailure() {
            boolean value = freshFailure;
            freshFailure = false;
            return value;
        }

        public boolean consumeNavigateBack() {
            boolean value = navigateBackAfterDelete;
            navigateBackAfterDelete = false;
            return value;
        }

        public boolean recoveryRequired() {
            MyBotsViewModel.State state = vm.getCurrentState();
            return state.isMutationUncertain() && state.getConfirmed() != null
                    && Objects.equals(state.getUncertainBotId(), state.getConfirmed().getId());
        }

        public void onResume() {
            hostResumed = true;
            vm.onHostForeground();
            if (tab == Tab.DELIVERY) ensureDeliverySession();
        }

        public void onBackground() {
            hostResumed = false;
            closeDeliverySession(SecretEditorSession.CloseReason.BACKGROUND);
            resetConfirmations();
            vm.onHostBackground();
        }

        public void onDestroy() {
            hostResumed = false;
            closeDeliverySession(SecretEditorSession.CloseReason.DESTROY);
            resetConfirmations();
            vm.onHostDestroyed();
        }

        public void selectTab(@NonNull Tab next) {
            if (next == tab) {
                if (next == Tab.DELIVERY && hostResumed) ensureDeliverySession();
                return;
            }
            if (tab == Tab.DELIVERY) {
                closeDeliverySession(SecretEditorSession.CloseReason.TAB_EXIT);
                cancelDeliveryMutationIfAny();
                resetConfirmations();
            }
            tab = next;
            if (next == Tab.DELIVERY && hostResumed) ensureDeliverySession();
        }

        /** Processes scoped state transitions, cleanups and one-time success/error messages. */
        public void update(@Nullable MyBotsViewModel.State state) {
            if (state == null) return;
            if (last == null) {
                last = state;
                return;
            }
            MyBotsViewModel.State previous = last;
            if (state.getSessionEpoch() != previous.getSessionEpoch()
                    || !state.isSessionActive()) {
                closeDeliverySession(SecretEditorSession.CloseReason.SESSION);
                clearTransient();
                removedRows.clear();
            }
            if (!Objects.equals(previous.getSelectedBotId(), state.getSelectedBotId())
                    || (!Objects.equals(previous.getSessionEpoch(), state.getSessionEpoch()))) {
                removedRows.clear();
                resetConfirmations();
                if (state.getConfirmed() != null) {
                    closeDeliverySession(SecretEditorSession.CloseReason.SESSION);
                }
            } else if (previous.getConfirmed() != null && state.getConfirmed() == null) {
                closeDeliverySession(SecretEditorSession.CloseReason.DESTROY);
                clearTransient();
            }
            Mutation previousPending = previous.getPendingMutation();
            Mutation currentPending = state.getPendingMutation();
            if (previousPending != null && currentPending == null) {
                handleMutationCompleted(previousPending, state);
            } else if (previousPending == null && currentPending != null) {
                messageRes = 0;
                messageIsError = false;
                freshFailure = false;
            }
            if (tab == Tab.DELIVERY && hostResumed
                    && previous.getConfirmed() == null && state.getConfirmed() != null
                    && !secretEditor.isActive()) {
                ensureDeliverySession();
            }
            last = state;
        }

        private void handleMutationCompleted(Mutation mutation, MyBotsViewModel.State state) {
            resetConfirmations();
            boolean success = state.getMutationError() == null;
            if (success) {
                freshFailure = false;
                switch (mutation) {
                    case UPDATE_PROFILE -> {
                        messageRes = R.string.bot_owner_profile_saved;
                        messageIsError = false;
                    }
                    case REPLACE_COMMANDS -> {
                        messageRes = R.string.bot_owner_commands_saved;
                        messageIsError = false;
                        removedRows.clear();
                    }
                    case PUT_WEBHOOK, DELETE_WEBHOOK -> {
                        messageRes = R.string.bot_delivery_saved;
                        messageIsError = false;
                        boolean configured = state.getConfirmed() != null
                                && state.getConfirmed().getDelivery() != null
                                && state.getConfirmed().getDelivery().isSecretConfigured();
                        if (secretEditor.isActive()) secretEditor.onSaveSucceeded(configured);
                    }
                    case ROTATE_TOKEN -> {
                        messageRes = 0;
                        messageIsError = false;
                        pendingRotateOperationId = null;
                        vm.setCredentialListener(null);
                    }
                    case REVOKE_TOKEN -> {
                        messageRes = 0;
                        messageIsError = false;
                    }
                    case DELETE_BOT -> {
                        messageRes = 0;
                        messageIsError = false;
                        navigateBackAfterDelete = true;
                        closeDeliverySession(SecretEditorSession.CloseReason.SUCCESS);
                    }
                    case CREATE -> { }
                }
            } else {
                MyBotsRepository.Failure failure = state.getMutationError();
                messageRes = failureMessageRes(failure, mutation);
                if (mutation == Mutation.ROTATE_TOKEN && state.isMutationUncertain()) {
                    messageRes = R.string.bot_token_uncertain;
                }
                messageIsError = true;
                freshFailure = true;
                if (mutation == Mutation.ROTATE_TOKEN) {
                    pendingRotateOperationId = null;
                    vm.setCredentialListener(null);
                }
                if (mutation == Mutation.PUT_WEBHOOK || mutation == Mutation.DELETE_WEBHOOK) {
                    if (secretEditor.isActive()) secretEditor.onSaveFailed(failure);
                }
            }
        }

        private void closeDeliverySession(SecretEditorSession.CloseReason reason) {
            if (secretEditor.isActive()) secretEditor.close(reason);
        }

        private void cancelDeliveryMutationIfAny() {
            MyBotsViewModel.State state = vm.getCurrentState();
            if (state.getPendingMutation() == Mutation.PUT_WEBHOOK) {
                boolean foreground = state.isForeground();
                vm.onHostBackground();
                if (foreground) vm.onHostForeground();
            }
        }

        private void clearTransient() {
            pendingRotateOperationId = null;
            vm.setCredentialListener(null);
        }

        private void resetConfirmations() {
            clearSecretConfirmed = false;
            dropPendingConfirmed = false;
        }

        private static boolean canMutate(@Nullable MyBotsViewModel.State state) {
            if (state == null || !state.isSessionActive() || state.getConfirmed() == null) {
                return false;
            }
            if (state.getPendingMutation() != null) return false;
            if (state.isMutationUncertain() && Objects.equals(state.getUncertainBotId(),
                    state.getConfirmed().getId())) return false;
            return true;
        }

        public boolean ensureDeliverySession() {
            MyBotsViewModel.State state = vm.getCurrentState();
            if (state.getConfirmed() == null || state.getDeliveryDraft() == null
                    || state.getPendingMutation() != null) {
                return false;
            }
            if (secretEditor.isActive()) return true;
            boolean configured = state.getConfirmed().getDelivery() != null
                    && state.getConfirmed().getDelivery().isSecretConfigured();
            DeliveryDraft draft = state.getDeliveryDraft();
            WebhookSecretDraft.Action action = WebhookSecretDraft.Action.fromWire(
                    draft.getSecretAction());
            if (action == null || (!configured && action != WebhookSecretDraft.Action.REPLACE)) {
                action = configured ? WebhookSecretDraft.Action.KEEP
                        : WebhookSecretDraft.Action.REPLACE;
            }
            return secretEditor.open(configured, action);
        }

        public boolean isSecretEditorActive() {
            return secretEditor.isActive();
        }

        // ------------------------------------------------------------- profile

        public boolean onProfileChanged(@Nullable String displayName,
                                        @Nullable String description,
                                        @Nullable Boolean enabled) {
            if (vm.getCurrentState().getConfirmed() == null) return false;
            return vm.setProfileDraft(displayName, description, enabled);
        }

        public ActionOutcome saveProfile() {
            MyBotsViewModel.State state = vm.getCurrentState();
            if (!canMutate(state)) return ActionOutcome.blockedNow();
            boolean started = vm.saveProfile();
            if (!started) {
                MyBotsViewModel.State after = vm.getCurrentState();
                MyBotsRepository.Failure error = after.getMutationError();
                if (error != null && error.getField() != null) {
                    return ActionOutcome.badField(error.getField());
                }
                return ActionOutcome.blockedNow();
            }
            return ActionOutcome.startedNow();
        }

        public ActionOutcome requestRotateToken() {
            if (!canMutate(vm.getCurrentState())) return ActionOutcome.blockedNow();
            return ActionOutcome.needs(Confirmation.ROTATE_TOKEN);
        }

        public ActionOutcome confirmRotateToken() {
            MyBotsViewModel.State state = vm.getCurrentState();
            if (!canMutate(state) || botId == null
                    || !Objects.equals(state.getConfirmed().getId(), botId)) {
                return ActionOutcome.blockedNow();
            }
            String operationId = UUID.randomUUID().toString();
            pendingRotateOperationId = operationId;
            final String expectedBotId = botId;
            vm.setCredentialListener((deliveredBotId, deliveredOperationId, credential) -> {
                boolean current = Objects.equals(expectedBotId, deliveredBotId)
                        && Objects.equals(pendingRotateOperationId, deliveredOperationId);
                if (!current) {
                    credential.takeToken();
                    return;
                }
                long epoch = vm.getCurrentState().getSessionEpoch();
                FreshTokenEvent.Scope scope = new FreshTokenEvent.Scope(
                        epoch, deliveredBotId, deliveredOperationId);
                FreshTokenEvent event = FreshTokenEvent.fromCredential(scope, credential);
                if (event == null) {
                    credential.takeToken();
                    return;
                }
                if (tokenSink != null) {
                    tokenSink.onFreshToken(event, scope);
                } else {
                    event.dismiss();
                }
            });
            boolean started = vm.rotateToken(botId, operationId);
            if (!started) {
                pendingRotateOperationId = null;
                vm.setCredentialListener(null);
                return ActionOutcome.blockedNow();
            }
            return ActionOutcome.startedNow();
        }

        public ActionOutcome requestRevokeToken() {
            if (!canMutate(vm.getCurrentState())) return ActionOutcome.blockedNow();
            return ActionOutcome.needs(Confirmation.REVOKE_TOKEN);
        }

        public ActionOutcome confirmRevokeToken() {
            MyBotsViewModel.State state = vm.getCurrentState();
            if (!canMutate(state) || botId == null
                    || !Objects.equals(state.getConfirmed().getId(), botId)) {
                return ActionOutcome.blockedNow();
            }
            return vm.revokeToken(botId) ? ActionOutcome.startedNow() : ActionOutcome.blockedNow();
        }

        public ActionOutcome requestDeleteBot() {
            if (!canMutate(vm.getCurrentState())) return ActionOutcome.blockedNow();
            return ActionOutcome.needs(Confirmation.DELETE_BOT);
        }

        public ActionOutcome confirmDeleteBot() {
            MyBotsViewModel.State state = vm.getCurrentState();
            if (!canMutate(state) || botId == null
                    || !Objects.equals(state.getConfirmed().getId(), botId)) {
                return ActionOutcome.blockedNow();
            }
            return vm.deleteBot(botId) ? ActionOutcome.startedNow() : ActionOutcome.blockedNow();
        }

        // ------------------------------------------------------------ commands

        public List<RemovedRow> removedRows() {
            return Collections.unmodifiableList(new ArrayList<>(removedRows));
        }

        public boolean onCommandsChanged(@Nullable List<Row> rows) {
            if (vm.getCurrentState().getConfirmed() == null) return false;
            return vm.setCommandsDraft(rows);
        }

        public boolean addCommand() {
            MyBotsViewModel.State state = vm.getCurrentState();
            if (!canMutate(state)) return false;
            List<Row> current = state.getCommandsDraft() == null
                    ? List.of() : state.getCommandsDraft();
            if (current.size() >= BotCommandsEditorRules.MAX_COMMANDS) return false;
            List<Row> next = new ArrayList<>(current);
            next.add(new Row("", "", null));
            return vm.setCommandsDraft(next);
        }

        public boolean removeCommand(int index) {
            MyBotsViewModel.State state = vm.getCurrentState();
            if (!canMutate(state)) return false;
            List<Row> current = state.getCommandsDraft() == null
                    ? List.of() : state.getCommandsDraft();
            if (index < 0 || index >= current.size()) return false;
            List<Row> next = new ArrayList<>(current);
            Row removed = next.remove(index);
            removedRows.add(new RemovedRow(removed, index));
            return vm.setCommandsDraft(next);
        }

        public boolean restoreLastRemoved() {
            MyBotsViewModel.State state = vm.getCurrentState();
            if (!canMutate(state) || removedRows.isEmpty()) return false;
            RemovedRow removed = removedRows.remove(removedRows.size() - 1);
            List<Row> current = state.getCommandsDraft() == null
                    ? new ArrayList<>() : new ArrayList<>(state.getCommandsDraft());
            int index = Math.max(0, Math.min(removed.index(), current.size()));
            current.add(index, removed.row());
            return vm.setCommandsDraft(current);
        }

        public ActionOutcome saveCommands() {
            MyBotsViewModel.State state = vm.getCurrentState();
            if (!canMutate(state)) return ActionOutcome.blockedNow();
            List<Row> rows = state.getCommandsDraft() == null ? List.of() : state.getCommandsDraft();
            if (rows.isEmpty()) {
                return ActionOutcome.needs(Confirmation.EMPTY_COMMANDS);
            }
            return performSaveCommands();
        }

        public ActionOutcome confirmEmptyCommands() {
            return performSaveCommands();
        }

        private ActionOutcome performSaveCommands() {
            if (!canMutate(vm.getCurrentState())) return ActionOutcome.blockedNow();
            boolean started = vm.saveCommands();
            MyBotsViewModel.State after = vm.getCurrentState();
            if (!started) {
                List<FieldError> errors = after.getCommandErrors();
                if (errors != null && !errors.isEmpty()) {
                    return ActionOutcome.badField(errors.get(0).field());
                }
                MyBotsRepository.Failure error = after.getMutationError();
                if (error != null && error.getField() != null) {
                    return ActionOutcome.badField(error.getField());
                }
                return ActionOutcome.blockedNow();
            }
            return ActionOutcome.startedNow();
        }

        // ------------------------------------------------------------ delivery

        private DeliveryDraft effectiveDeliveryDraft(MyBotsViewModel.State state) {
            if (state.getDeliveryDraft() != null) return state.getDeliveryDraft();
            return deliveryDraftFrom(state.getConfirmed());
        }

        public boolean onDeliveryModeChanged(@Nullable String mode) {
            MyBotsViewModel.State state = vm.getCurrentState();
            if (!canMutate(state)) return false;
            if (!MyBotsViewModel.MODE_POLLING.equals(mode)
                    && !MyBotsViewModel.MODE_WEBHOOK.equals(mode)) return false;
            DeliveryDraft draft = effectiveDeliveryDraft(state);
            return vm.setDeliveryDraft(new DeliveryDraft(mode, draft.getUrl(),
                    draft.getSecretAction(), draft.isDropPendingUpdates()));
        }

        public boolean onDeliveryUrlChanged(@Nullable String url) {
            MyBotsViewModel.State state = vm.getCurrentState();
            if (!canMutate(state)) return false;
            DeliveryDraft draft = effectiveDeliveryDraft(state);
            return vm.setDeliveryDraft(new DeliveryDraft(draft.getMode(), url,
                    draft.getSecretAction(), draft.isDropPendingUpdates()));
        }

        public boolean onDeliveryActionChanged(@Nullable WebhookSecretDraft.Action action) {
            MyBotsViewModel.State state = vm.getCurrentState();
            if (!canMutate(state) || action == null) return false;
            boolean configured = state.getConfirmed().getDelivery() != null
                    && state.getConfirmed().getDelivery().isSecretConfigured();
            if (!configured && action != WebhookSecretDraft.Action.REPLACE) return false;
            if (!secretEditor.isActive() && action == WebhookSecretDraft.Action.REPLACE) {
                ensureDeliverySession();
            }
            if (secretEditor.isActive()) {
                boolean chosen = switch (action) {
                    case KEEP -> secretEditor.chooseAction(WebhookSecretDraft.Action.KEEP);
                    case REPLACE -> secretEditor.chooseAction(WebhookSecretDraft.Action.REPLACE);
                    case CLEAR -> secretEditor.chooseAction(WebhookSecretDraft.Action.CLEAR);
                };
                if (!chosen) return false;
            } else {
                if (action == WebhookSecretDraft.Action.KEEP && !configured) return false;
                if (action == WebhookSecretDraft.Action.CLEAR && !configured) return false;
            }
            DeliveryDraft draft = effectiveDeliveryDraft(state);
            return vm.setDeliveryDraft(new DeliveryDraft(draft.getMode(), draft.getUrl(),
                    action.wireName(), draft.isDropPendingUpdates()));
        }

        public boolean onDeliverySecretChanged(@Nullable CharSequence value) {
            MyBotsViewModel.State state = vm.getCurrentState();
            if (!canMutate(state)) return false;
            if (secretEditor.action() != WebhookSecretDraft.Action.REPLACE) return false;
            boolean accepted = secretEditor.setSecret(value);
            if (value == null || value.length() == 0) return true;
            return accepted;
        }

        public boolean onDropPendingChanged(boolean drop) {
            MyBotsViewModel.State state = vm.getCurrentState();
            if (!canMutate(state)) return false;
            DeliveryDraft draft = effectiveDeliveryDraft(state);
            return vm.setDeliveryDraft(new DeliveryDraft(draft.getMode(), draft.getUrl(),
                    draft.getSecretAction(), drop));
        }

        public boolean refreshDelivery() {
            MyBotsViewModel.State state = vm.getCurrentState();
            if (state.getConfirmed() == null || state.getPendingMutation() != null) return false;
            return vm.refreshDelivery();
        }

        public ActionOutcome saveDelivery() {
            return saveDeliveryInternal();
        }

        public ActionOutcome confirmDelivery(@NonNull Confirmation confirmation) {
            if (confirmation == Confirmation.CLEAR_SECRET) {
                clearSecretConfirmed = true;
                return saveDeliveryInternal();
            }
            if (confirmation == Confirmation.DROP_PENDING) {
                dropPendingConfirmed = true;
                return saveDeliveryInternal();
            }
            return ActionOutcome.blockedNow();
        }

        public void cancelConfirmation() {
            resetConfirmations();
        }

        private ActionOutcome saveDeliveryInternal() {
            MyBotsViewModel.State state = vm.getCurrentState();
            if (!canMutate(state)) return ActionOutcome.blockedNow();
            DeliveryDraft draft = effectiveDeliveryDraft(state);
            String mode = draft.getMode() == null
                    ? MyBotsViewModel.MODE_POLLING : draft.getMode();
            boolean configured = state.getConfirmed().getDelivery() != null
                    && state.getConfirmed().getDelivery().isSecretConfigured();
            if (MyBotsViewModel.MODE_POLLING.equals(mode)) {
                if (draft.isDropPendingUpdates() && !dropPendingConfirmed) {
                    return ActionOutcome.needs(Confirmation.DROP_PENDING);
                }
                if (secretEditor.isActive()) {
                    secretEditor.close(SecretEditorSession.CloseReason.SUCCESS);
                }
                boolean saved = vm.setDeliveryDraft(new DeliveryDraft(
                        MyBotsViewModel.MODE_POLLING, null, draft.getSecretAction(),
                        draft.isDropPendingUpdates()));
                if (!saved) return ActionOutcome.blockedNow();
                boolean started = vm.saveDelivery();
                if (!started) return ActionOutcome.blockedNow();
                resetConfirmations();
                return ActionOutcome.startedNow();
            }
            if (!MyBotsViewModel.MODE_WEBHOOK.equals(mode)) {
                return ActionOutcome.badField("mode");
            }
            String url = draft.getUrl();
            if (!isLocallyValidHttpsUrl(url)) return ActionOutcome.badField("url");
            WebhookSecretDraft.Action action = WebhookSecretDraft.Action.fromWire(
                    draft.getSecretAction());
            if (action == null || (!configured && action != WebhookSecretDraft.Action.REPLACE)) {
                return ActionOutcome.badField("secretAction");
            }
            if (action == WebhookSecretDraft.Action.CLEAR && configured
                    && !clearSecretConfirmed) {
                return ActionOutcome.needs(Confirmation.CLEAR_SECRET);
            }
            if (draft.isDropPendingUpdates() && !dropPendingConfirmed) {
                return ActionOutcome.needs(Confirmation.DROP_PENDING);
            }
            if (!secretEditor.isActive() && !ensureDeliverySession()) {
                return ActionOutcome.blockedNow();
            }
            if (secretEditor.action() != action) {
                if (!secretEditor.chooseAction(action)) return ActionOutcome.badField("secretAction");
            }
            WebhookRequest request = secretEditor.buildRequest(url,
                    draft.isDropPendingUpdates());
            if (request == null) {
                return ActionOutcome.badField(action == WebhookSecretDraft.Action.REPLACE
                        ? "secretToken" : "url");
            }
            boolean updated = vm.setDeliveryDraft(new DeliveryDraft(MyBotsViewModel.MODE_WEBHOOK,
                    url, action.wireName(), draft.isDropPendingUpdates()));
            if (!updated) {
                request.clearSecret();
                return ActionOutcome.blockedNow();
            }
            boolean started = vm.saveDeliveryRequest(request);
            if (!started) {
                request.clearSecret();
                return ActionOutcome.blockedNow();
            }
            resetConfirmations();
            return ActionOutcome.startedNow();
        }

        // ------------------------------------------------------------ back/dirty

        public boolean isDirty() {
            MyBotsViewModel.State state = vm.getCurrentState();
            OwnerBotDto confirmed = state.getConfirmed();
            if (confirmed == null) return false;
            if (state.getProfileDraft() != null) {
                MyBotsViewModel.ProfileDraft draft = state.getProfileDraft();
                String name = draft.displayName() == null
                        ? confirmed.getDisplayName() : draft.displayName();
                String description = draft.description() == null
                        ? confirmed.getDescription() : draft.description();
                Boolean enabled = draft.enabled() == null
                        ? confirmed.getEnabled() : draft.enabled();
                if (!Objects.equals(name, confirmed.getDisplayName())
                        || !Objects.equals(description, confirmed.getDescription())
                        || !Objects.equals(enabled, confirmed.getEnabled())) {
                    return true;
                }
            }
            if (state.getCommandsDraft() != null) {
                List<Row> confirmedRows = rowsFrom(confirmed);
                if (!confirmedRows.equals(state.getCommandsDraft())) return true;
            }
            if (state.getDeliveryDraft() != null) {
                DeliveryDraft draft = state.getDeliveryDraft();
                DeliveryDraft confirmedDraft = deliveryDraftFrom(confirmed);
                if (!Objects.equals(draft.getMode(), confirmedDraft.getMode())
                        || !Objects.equals(draft.getUrl(), confirmedDraft.getUrl())
                        || !Objects.equals(draft.getSecretAction(),
                                confirmedDraft.getSecretAction())
                        || draft.isDropPendingUpdates()
                                != confirmedDraft.isDropPendingUpdates()) {
                    return true;
                }
            }
            return false;
        }

        public BackAction requestBack() {
            return new BackAction(isDirty());
        }

        public void discardChanges() {
            MyBotsViewModel.State state = vm.getCurrentState();
            OwnerBotDto confirmed = state.getConfirmed();
            if (confirmed == null) return;
            vm.setProfileDraft(confirmed.getDisplayName(), confirmed.getDescription(),
                    confirmed.getEnabled());
            vm.setCommandsDraft(rowsFrom(confirmed));
            vm.setDeliveryDraft(deliveryDraftFrom(confirmed));
            removedRows.clear();
            resetConfirmations();
        }

        // ---------------------------------------------------------- static copy

        public static int failureMessageRes(@Nullable MyBotsRepository.Failure failure,
                                            @Nullable Mutation mutation) {
            if (failure == null) return R.string.bot_owner_save_error;
            boolean delivery = mutation == Mutation.PUT_WEBHOOK
                    || mutation == Mutation.DELETE_WEBHOOK;
            String code = failure.getCode();
            MyBotsRepository.Failure.Kind kind = failure.getKind();
            if (isDeliveryConflict(failure)) return R.string.bot_delivery_conflict;
            if ("BOT_WEBHOOK_KEY_MISSING".equals(code)
                    || kind == MyBotsRepository.Failure.Kind.SERVICE_UNAVAILABLE) {
                return delivery ? R.string.bot_delivery_service_unavailable
                        : R.string.bot_owner_save_error;
            }
            if ("BOT_USERNAME_TAKEN".equals(code)) return R.string.bot_owner_username_taken;
            if (kind == MyBotsRepository.Failure.Kind.VALIDATION) {
                if (delivery && "url".equals(failure.getField())) {
                    return R.string.bot_delivery_url_error;
                }
                return R.string.bot_owner_validation_failed;
            }
            if (kind == MyBotsRepository.Failure.Kind.PAYLOAD_TOO_LARGE) {
                return R.string.bot_owner_validation_failed;
            }
            if (kind == MyBotsRepository.Failure.Kind.NOT_FOUND) {
                return R.string.bot_owner_bot_unavailable;
            }
            if (kind == MyBotsRepository.Failure.Kind.RATE_LIMITED) {
                return R.string.bot_error_rate_limit;
            }
            if (kind == MyBotsRepository.Failure.Kind.UNAUTHORIZED) {
                return R.string.bot_error_session;
            }
            return R.string.bot_owner_save_error;
        }

        public static int deliveryStatusErrorRes(@Nullable MyBotsRepository.Failure failure) {
            if (failure == null) return 0;
            if (isDeliveryConflict(failure)) return R.string.bot_delivery_conflict;
            if ("BOT_WEBHOOK_KEY_MISSING".equals(failure.getCode())
                    || failure.getKind() == MyBotsRepository.Failure.Kind.SERVICE_UNAVAILABLE) {
                return R.string.bot_delivery_service_unavailable;
            }
            if (failure.getKind() == MyBotsRepository.Failure.Kind.NOT_FOUND) {
                return R.string.bot_owner_bot_unavailable;
            }
            return R.string.bot_delivery_error;
        }

        private static boolean isDeliveryConflict(MyBotsRepository.Failure failure) {
            String code = failure.getCode();
            return "BOT_WEBHOOK_ACTIVE".equals(code) || "BOT_POLL_CONFLICT".equals(code)
                    || "BOT_DELIVERY_CHANGED".equals(code);
        }

        public static int commandErrorRes(@Nullable FieldError error) {
            if (error == null) return 0;
            return "duplicate".equals(error.code())
                    ? R.string.bot_owner_command_duplicate
                    : R.string.bot_owner_validation_failed;
        }

        public static int confirmedModeRes(@Nullable String mode) {
            if (MyBotsViewModel.MODE_POLLING.equals(mode)) {
                return R.string.bot_delivery_mode_polling;
            }
            if (MyBotsViewModel.MODE_WEBHOOK.equals(mode)) {
                return R.string.bot_delivery_mode_webhook;
            }
            return 0;
        }

        public static int safeLastErrorRes(@Nullable String code) {
            if (code == null || code.isBlank()) return 0;
            return R.string.bot_delivery_error;
        }

        @Nullable
        public static String formatTime(@Nullable String iso) {
            if (iso == null || iso.isBlank()) return null;
            try {
                Instant instant = Instant.parse(iso);
                DateTimeFormatter formatter = DateTimeFormatter.ofLocalizedDateTime(
                                FormatStyle.MEDIUM)
                        .withLocale(Locale.getDefault())
                        .withZone(ZoneId.systemDefault());
                return formatter.format(instant);
            } catch (RuntimeException ignored) {
                return null;
            }
        }

        public static boolean isLocallyValidHttpsUrl(@Nullable String url) {
            if (url == null || url.length() <= "https://".length() || url.length() > 2048) {
                return false;
            }
            if (!url.startsWith("https://")) return false;
            for (int i = 0; i < url.length(); i++) {
                char c = url.charAt(i);
                if (Character.isWhitespace(c) || c < 0x20 || c == 0x7f) return false;
            }
            return true;
        }

        private static List<Row> rowsFrom(OwnerBotDto bot) {
            List<OwnerBotDtos.CommandDto> commands = bot.getCommands();
            if (commands == null || commands.isEmpty()) return List.of();
            List<Row> rows = new ArrayList<>(commands.size());
            for (OwnerBotDtos.CommandDto command : commands) {
                rows.add(BotCommandsEditorRules.fromCommand(bot.getUsername(), command));
            }
            return Collections.unmodifiableList(rows);
        }

        private static DeliveryDraft deliveryDraftFrom(@Nullable OwnerBotDto bot) {
            DeliveryDto delivery = bot == null ? null : bot.getDelivery();
            String mode = delivery == null || delivery.getMode() == null
                    ? MyBotsViewModel.MODE_POLLING : delivery.getMode();
            String url = delivery == null ? null : delivery.getUrl();
            String action = delivery != null && delivery.isSecretConfigured()
                    ? MyBotsViewModel.SECRET_ACTION_KEEP : MyBotsViewModel.SECRET_ACTION_REPLACE;
            return new DeliveryDraft(mode, url, action, false);
        }
    }

    // -------------------------------------------------------- Android secret ports

    /** Minimal editor seam so flags and clearing stay testable without an Activity. */
    public interface EditorPort {
        void setSaveEnabled(boolean enabled);
        void setFreezesText(boolean freezesText);
        void setSaveFromParentEnabled(boolean enabled);
        void setImportantForAutofill(int mode);
        void setAutofillHints(@Nullable String[] hints);
        void setInputType(int inputType);
        void setImeOptions(int imeOptions);
        void clearText();
        void clearFocus();
    }

    public interface ContainerPort {
        void setSaveFromParentEnabled(boolean enabled);
        void setImportantForAutofill(int mode);
    }

    private static final class AndroidEditorPort implements EditorPort {
        private final EditText input;

        AndroidEditorPort(EditText input) {
            this.input = input;
        }

        @Override public void setSaveEnabled(boolean enabled) { input.setSaveEnabled(enabled); }
        @Override public void setFreezesText(boolean freezesText) {
            input.setFreezesText(freezesText);
        }
        @Override public void setSaveFromParentEnabled(boolean enabled) {
            input.setSaveFromParentEnabled(enabled);
        }
        @Override public void setImportantForAutofill(int mode) {
            input.setImportantForAutofill(mode);
        }
        @Override public void setAutofillHints(@Nullable String[] hints) {
            input.setAutofillHints(hints);
        }
        @Override public void setInputType(int inputType) { input.setInputType(inputType); }
        @Override public void setImeOptions(int imeOptions) { input.setImeOptions(imeOptions); }
        @Override public void clearText() {
            input.setText("");
            input.setSelection(0);
        }
        @Override public void clearFocus() { input.clearFocus(); }
    }

    private static final class AndroidContainerPort implements ContainerPort {
        private final TextInputLayout container;

        AndroidContainerPort(TextInputLayout container) {
            this.container = container;
        }

        @Override public void setSaveFromParentEnabled(boolean enabled) {
            container.setSaveFromParentEnabled(enabled);
        }
        @Override public void setImportantForAutofill(int mode) {
            container.setImportantForAutofill(mode);
        }
    }

    /**
     * Task-1 direct primitive wiring: acquires an owned secure window lease
     * before the secret field is configured/bound, uses {@link WebhookSecretDraft}
     * for the transient secret and releases/clears on every exit.
     */
    private static final class DirectSecretSession implements SecretEditorSession {
        private final TokenWindowGuard windowGuard;
        private final Supplier<Window> windowSupplier;
        private final EditorPort editor;
        private final ContainerPort container;
        @Nullable private TokenWindowGuard.Lease lease;
        @Nullable private WebhookSecretDraft draft;
        private boolean active;

        DirectSecretSession(TokenWindowGuard windowGuard, Supplier<Window> windowSupplier,
                            EditorPort editor, ContainerPort container) {
            this.windowGuard = windowGuard;
            this.windowSupplier = windowSupplier;
            this.editor = editor;
            this.container = container;
        }

        @Override public boolean isActive() { return active; }

        @Nullable @Override public WebhookSecretDraft.Action action() {
            return draft == null ? null : draft.getAction();
        }

        @Override public boolean hasSecret() {
            return draft != null && draft.hasSecret();
        }

        @Override public boolean open(boolean secretConfigured,
                                      @Nullable WebhookSecretDraft.Action initialAction) {
            if (active) close(CloseReason.TAB_EXIT);
            TokenWindowGuard.Lease acquired = null;
            try {
                Window window = windowSupplier.get();
                if (window == null) return false;
                // Owned secure lease must exist before any secret field bind.
                acquired = windowGuard.acquire(TokenWindowGuard.forWindow(window));
                editor.setSaveEnabled(false);
                editor.setFreezesText(false);
                editor.setSaveFromParentEnabled(false);
                editor.setImportantForAutofill(
                        View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
                editor.setAutofillHints(new String[0]);
                editor.setInputType(InputType.TYPE_CLASS_TEXT
                        | InputType.TYPE_TEXT_VARIATION_PASSWORD
                        | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
                editor.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
                container.setSaveFromParentEnabled(false);
                container.setImportantForAutofill(
                        View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
                editor.clearText();
                editor.clearFocus();
                WebhookSecretDraft created = new WebhookSecretDraft(secretConfigured);
                if (initialAction != null) {
                    switch (initialAction) {
                        case KEEP -> created.chooseKeep();
                        case REPLACE -> created.chooseReplace();
                        case CLEAR -> created.chooseClear();
                    }
                }
                draft = created;
                lease = acquired;
                active = true;
                return true;
            } catch (RuntimeException failure) {
                if (acquired != null) acquired.release();
                active = false;
                draft = null;
                lease = null;
                return false;
            }
        }

        @Override public boolean chooseAction(WebhookSecretDraft.Action action) {
            if (!active || draft == null || action == null) return false;
            boolean chosen = switch (action) {
                case KEEP -> draft.chooseKeep();
                case REPLACE -> draft.chooseReplace();
                case CLEAR -> draft.chooseClear();
            };
            if (chosen && action != WebhookSecretDraft.Action.REPLACE) {
                editor.clearText();
            }
            return chosen;
        }

        @Override public boolean setSecret(@Nullable CharSequence value) {
            if (!active || draft == null) return false;
            return draft.setSecret(value);
        }

        @Nullable @Override public WebhookRequest buildRequest(@Nullable String url,
                                                              boolean dropPendingUpdates) {
            if (!active || draft == null) return null;
            return draft.buildRequest(url, dropPendingUpdates);
        }

        @Override public void onSaveSucceeded(boolean secretConfigured) {
            if (draft != null) draft.onSaveSucceeded(secretConfigured);
            clearAndRelease();
            active = false;
        }

        @Override public void onSaveFailed(@Nullable MyBotsRepository.Failure failure) {
            if (draft != null) draft.onSaveFailed(failure);
            clearAndRelease();
            active = false;
        }

        @Override public void close(CloseReason reason) {
            if (draft != null) {
                switch (reason) {
                    case SESSION -> draft.onSessionChanged();
                    case DESTROY -> draft.onDestroy();
                    case FAILURE -> draft.onSaveFailed(null);
                    default -> draft.onBackground();
                }
            }
            clearAndRelease();
            active = false;
        }

        private void clearAndRelease() {
            try {
                editor.clearText();
                editor.clearFocus();
            } finally {
                TokenWindowGuard.Lease current = lease;
                lease = null;
                draft = null;
                if (current != null) current.release();
            }
        }
    }

    // ---------------------------------------------------------- fragment host

    private MyBotsViewModel viewModel;
    private Controller controller;
    private BotCommandEditorAdapter commandAdapter;
    private SecretEditorSession secretSession;
    @Nullable private View root;
    @Nullable private BotTokenReceipt receipt;
    private boolean rendering;
    private boolean renderingTabs;
    private long lastReceiptSessionEpoch = Long.MIN_VALUE;
    @Nullable private List<Row> lastSubmittedRows;
    @Nullable private List<FieldError> lastSubmittedErrors;

    @Nullable @Override public View onCreateView(@NonNull LayoutInflater inflater,
                                                 @Nullable ViewGroup container,
                                                 @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_bot_manage, container, false);
    }

    @Override public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        root = view;
        viewModel = new ViewModelProvider(requireActivity()).get(MyBotsViewModel.class);
        secretSession = createSecretSession(view);
        controller = new Controller(viewModel, secretSession, this::showFreshToken);
        setupTabs(view);
        setupProfile(view);
        setupCommands(view);
        setupDelivery(view);
        View navigation = view.findViewById(R.id.botManageToolbar);
        if (navigation instanceof com.google.android.material.appbar.MaterialToolbar toolbar) {
            toolbar.setNavigationOnClickListener(v -> handleBack());
        }
        view.findViewById(R.id.botManageRetry).setOnClickListener(v -> {
            if (viewModel != null) viewModel.refreshBot();
        });
        view.findViewById(R.id.botManageSaveButton).setOnClickListener(v -> onSaveClicked());

        Bundle args = getArguments();
        String rawBotId = args == null ? null : args.getString(ARG_BOT_ID);
        boolean opened;
        rendering = true;
        try {
            opened = controller.openBot(rawBotId);
        } finally {
            rendering = false;
        }
        if (!opened) render(viewModel.getCurrentState());
        viewModel.getUiState().observe(getViewLifecycleOwner(), this::onStateChanged);
    }

    private SecretEditorSession createSecretSession(@NonNull View view) {
        TextInputLayout secretLayout = view.findViewById(R.id.botDeliverySecretLayout);
        EditText secretInput = view.findViewById(R.id.botDeliverySecretInput);
        return new DirectSecretSession(TokenWindowGuard.shared(),
                () -> requireActivity().getWindow(),
                new AndroidEditorPort(secretInput),
                new AndroidContainerPort(secretLayout));
    }

    private void showFreshToken(@NonNull FreshTokenEvent event,
                                @NonNull FreshTokenEvent.Scope scope) {
        if (!isAdded()) {
            event.dismiss();
            return;
        }
        if (receipt == null) receipt = BotTokenReceipt.create(requireContext());
        MyBotsViewModel.State state = viewModel.getCurrentState();
        receipt.show(event, scope, isResumed() && state.isForeground(),
                state.isSessionActive());
    }

    private void onStateChanged(@Nullable MyBotsViewModel.State state) {
        if (state == null || controller == null || root == null) return;
        long epoch = state.getSessionEpoch();
        boolean changed = lastReceiptSessionEpoch != Long.MIN_VALUE
                && epoch != lastReceiptSessionEpoch;
        if (changed || !state.isSessionActive()) {
            if (receipt != null) receipt.onSessionChanged();
        }
        lastReceiptSessionEpoch = epoch;
        rendering = true;
        try {
            controller.update(state);
        } finally {
            rendering = false;
        }
        if (controller.consumeNavigateBack()) {
            NavHostFragment.findNavController(this).navigateUp();
            return;
        }
        render(state);
    }

    @Override public void onResume() {
        super.onResume();
        if (controller != null) {
            rendering = true;
            try {
                controller.onResume();
            } finally {
                rendering = false;
            }
            if (root != null && viewModel != null) render(viewModel.getCurrentState());
        }
    }

    @Override public void onStop() {
        if (controller != null) {
            rendering = true;
            try {
                controller.onBackground();
            } finally {
                rendering = false;
            }
        }
        if (receipt != null) receipt.onBackground();
        super.onStop();
    }

    @Override public void onDestroyView() {
        if (receipt != null) {
            receipt.onDestroy();
            receipt = null;
        }
        if (controller != null) {
            rendering = true;
            try {
                controller.onDestroy();
            } finally {
                rendering = false;
            }
        }
        if (commandAdapter != null) {
            commandAdapter.submitRows(List.of());
            commandAdapter = null;
        }
        secretSession = null;
        controller = null;
        lastSubmittedRows = null;
        lastSubmittedErrors = null;
        root = null;
        super.onDestroyView();
    }

    private void setupTabs(@NonNull View view) {
        TabLayout tabs = view.findViewById(R.id.botManageTabs);
        tabs.addOnTabSelectedListener(new TabLayout.OnTabSelectedListener() {
            @Override public void onTabSelected(TabLayout.Tab tab) {
                if (renderingTabs || controller == null) return;
                int position = tab.getPosition();
                Tab next = position >= 0 && position < Tab.values().length
                        ? Tab.values()[position] : Tab.PROFILE;
                rendering = true;
                try {
                    controller.selectTab(next);
                } finally {
                    rendering = false;
                }
                if (viewModel != null) render(viewModel.getCurrentState());
            }
            @Override public void onTabUnselected(TabLayout.Tab tab) { }
            @Override public void onTabReselected(TabLayout.Tab tab) { }
        });
    }

    private void setupProfile(@NonNull View view) {
        EditText name = view.findViewById(R.id.botProfileNameInput);
        EditText description = view.findViewById(R.id.botProfileDescriptionInput);
        MaterialSwitch enabled = view.findViewById(R.id.botProfileEnabledSwitch);
        name.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count,
                                                    int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before,
                                                int count) { }
            @Override public void afterTextChanged(Editable s) {
                if (rendering || controller == null) return;
                ((TextInputLayout) view.findViewById(R.id.botProfileNameLayout)).setError(null);
                pushProfileDraft(view);
            }
        });
        description.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count,
                                                    int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before,
                                                int count) { }
            @Override public void afterTextChanged(Editable s) {
                if (rendering || controller == null) return;
                ((TextInputLayout) view.findViewById(R.id.botProfileDescriptionLayout))
                        .setError(null);
                pushProfileDraft(view);
            }
        });
        enabled.setOnCheckedChangeListener((button, checked) -> {
            if (rendering || controller == null) return;
            pushProfileDraft(view);
        });
        view.findViewById(R.id.botProfileRotateToken).setOnClickListener(v -> {
            if (controller == null) return;
            handleOutcome(controller.requestRotateToken());
        });
        view.findViewById(R.id.botProfileRevokeToken).setOnClickListener(v -> {
            if (controller == null) return;
            handleOutcome(controller.requestRevokeToken());
        });
        view.findViewById(R.id.botProfileDeleteBot).setOnClickListener(v -> {
            if (controller == null) return;
            handleOutcome(controller.requestDeleteBot());
        });
    }

    private void pushProfileDraft(@NonNull View view) {
        EditText name = view.findViewById(R.id.botProfileNameInput);
        EditText description = view.findViewById(R.id.botProfileDescriptionInput);
        MaterialSwitch enabled = view.findViewById(R.id.botProfileEnabledSwitch);
        controller.onProfileChanged(text(name), text(description), enabled.isChecked());
    }

    private void setupCommands(@NonNull View view) {
        RecyclerView list = view.findViewById(R.id.botCommandsList);
        list.setLayoutManager(new LinearLayoutManager(requireContext()));
        list.setItemAnimator(null);
        commandAdapter = new BotCommandEditorAdapter(new BotCommandEditorAdapter.Listener() {
            @Override public void onRowEdited(int position, @NonNull Row row) {
                if (controller == null) return;
                MyBotsViewModel.State state = viewModel.getCurrentState();
                List<Row> current = state.getCommandsDraft() == null
                        ? new ArrayList<>() : new ArrayList<>(state.getCommandsDraft());
                if (position < 0 || position >= current.size()) return;
                current.set(position, row);
                controller.onCommandsChanged(current);
            }

            @Override public void onRemoveRow(int position) {
                if (controller == null) return;
                controller.removeCommand(position);
                render(viewModel.getCurrentState());
            }
        });
        list.setAdapter(commandAdapter);
        view.findViewById(R.id.botCommandsAddButton).setOnClickListener(v -> {
            if (controller == null) return;
            controller.addCommand();
            render(viewModel.getCurrentState());
        });
        view.findViewById(R.id.botCommandsRestoreButton).setOnClickListener(v -> {
            if (controller == null) return;
            controller.restoreLastRemoved();
            render(viewModel.getCurrentState());
        });
    }

    private void setupDelivery(@NonNull View view) {
        RadioGroup modeGroup = view.findViewById(R.id.botDeliveryModeGroup);
        modeGroup.setOnCheckedChangeListener((group, checkedId) -> {
            if (rendering || controller == null) return;
            String mode = checkedId == R.id.botDeliveryModeWebhook
                    ? MyBotsViewModel.MODE_WEBHOOK : MyBotsViewModel.MODE_POLLING;
            controller.onDeliveryModeChanged(mode);
            render(viewModel.getCurrentState());
        });
        EditText url = view.findViewById(R.id.botDeliveryUrlInput);
        url.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count,
                                                    int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before,
                                                int count) { }
            @Override public void afterTextChanged(Editable s) {
                if (rendering || controller == null) return;
                ((TextInputLayout) view.findViewById(R.id.botDeliveryUrlLayout)).setError(null);
                controller.onDeliveryUrlChanged(text(s));
            }
        });
        RadioGroup secretGroup = view.findViewById(R.id.botDeliverySecretGroup);
        secretGroup.setOnCheckedChangeListener((group, checkedId) -> {
            if (rendering || controller == null) return;
            WebhookSecretDraft.Action action;
            if (checkedId == R.id.botDeliverySecretKeep) {
                action = WebhookSecretDraft.Action.KEEP;
            } else if (checkedId == R.id.botDeliverySecretClear) {
                action = WebhookSecretDraft.Action.CLEAR;
            } else {
                action = WebhookSecretDraft.Action.REPLACE;
            }
            rendering = true;
            try {
                controller.onDeliveryActionChanged(action);
            } finally {
                rendering = false;
            }
            render(viewModel.getCurrentState());
        });
        EditText secret = view.findViewById(R.id.botDeliverySecretInput);
        secret.setOnFocusChangeListener((v, hasFocus) -> {
            if (hasFocus && !rendering && controller != null
                    && !controller.isSecretEditorActive()) {
                rendering = true;
                try {
                    controller.ensureDeliverySession();
                } finally {
                    rendering = false;
                }
                if (viewModel != null) render(viewModel.getCurrentState());
            }
        });
        secret.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count,
                                                    int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before,
                                                int count) { }
            @Override public void afterTextChanged(Editable s) {
                if (rendering || controller == null) return;
                TextInputLayout layout = view.findViewById(R.id.botDeliverySecretLayout);
                boolean accepted = controller.onDeliverySecretChanged(s);
                if (!accepted && s.length() > 0) {
                    layout.setError(getString(R.string.bot_owner_validation_failed));
                } else if (accepted) {
                    layout.setError(null);
                }
            }
        });
        CheckBox drop = view.findViewById(R.id.botDeliveryDropPending);
        drop.setOnCheckedChangeListener((button, checked) -> {
            if (rendering || controller == null) return;
            controller.onDropPendingChanged(checked);
        });
        view.findViewById(R.id.botDeliveryRefreshButton).setOnClickListener(v -> {
            if (controller == null) return;
            controller.refreshDelivery();
        });
        view.findViewById(R.id.botDeliveryRetryButton).setOnClickListener(v -> {
            if (controller == null) return;
            controller.refreshDelivery();
        });
    }

    private void onSaveClicked() {
        if (controller == null || viewModel == null) return;
        Tab tab = controller.currentTab();
        if (tab == Tab.PROFILE) {
            handleOutcome(controller.saveProfile());
        } else if (tab == Tab.COMMANDS) {
            handleOutcome(controller.saveCommands());
        } else {
            handleOutcome(controller.saveDelivery());
        }
    }

    private void handleOutcome(@Nullable ActionOutcome outcome) {
        if (outcome == null) return;
        if (outcome.confirmation() != null) {
            showConfirmation(outcome.confirmation());
            return;
        }
        if (outcome.field() != null && root != null) {
            showFieldError(outcome.field());
        }
        if (viewModel != null) render(viewModel.getCurrentState());
    }

    private void showConfirmation(@NonNull Confirmation confirmation) {
        if (!isAdded()) return;
        switch (confirmation) {
            case ROTATE_TOKEN -> new MaterialAlertDialogBuilder(requireContext())
                    .setMessage(R.string.bot_token_rotate_confirm)
                    .setPositiveButton(R.string.bot_token_rotate,
                            (dialog, which) -> handleOutcome(controller.confirmRotateToken()))
                    .setNegativeButton(R.string.bot_close, (dialog, which) -> { })
                    .show();
            case REVOKE_TOKEN -> new MaterialAlertDialogBuilder(requireContext())
                    .setMessage(R.string.bot_token_revoke_confirm)
                    .setPositiveButton(R.string.bot_token_revoke,
                            (dialog, which) -> handleOutcome(controller.confirmRevokeToken()))
                    .setNegativeButton(R.string.bot_close, (dialog, which) -> { })
                    .show();
            case DELETE_BOT -> {
                String name = "";
                MyBotsViewModel.State state = viewModel == null ? null
                        : viewModel.getCurrentState();
                if (state != null && state.getConfirmed() != null) {
                    name = state.getConfirmed().getDisplayName();
                }
                androidx.appcompat.app.AlertDialog dialog =
                        new MaterialAlertDialogBuilder(requireContext())
                                .setMessage(getString(R.string.bot_owner_delete_confirm, name))
                                .setPositiveButton(R.string.bot_owner_delete,
                                        (d, which) -> handleOutcome(
                                                controller.confirmDeleteBot()))
                                .setNegativeButton(R.string.bot_close, (d, which) -> { })
                                .show();
                FormDialogs.markDestructive(dialog);
            }
            case EMPTY_COMMANDS -> new MaterialAlertDialogBuilder(requireContext())
                    .setMessage(R.string.bot_owner_commands_clear_confirm)
                    .setPositiveButton(R.string.bot_owner_save_commands,
                            (dialog, which) -> handleOutcome(
                                    controller.confirmEmptyCommands()))
                    .setNegativeButton(R.string.bot_owner_discard_keep,
                            (dialog, which) -> controller.cancelConfirmation())
                    .show();
            case CLEAR_SECRET -> new MaterialAlertDialogBuilder(requireContext())
                    .setMessage(R.string.bot_delivery_secret_clear_confirm)
                    .setPositiveButton(R.string.bot_owner_save_delivery,
                            (dialog, which) -> handleOutcome(
                                    controller.confirmDelivery(Confirmation.CLEAR_SECRET)))
                    .setNegativeButton(R.string.bot_delivery_keep_settings,
                            (dialog, which) -> controller.cancelConfirmation())
                    .show();
            case DROP_PENDING -> new MaterialAlertDialogBuilder(requireContext())
                    .setMessage(R.string.bot_delivery_drop_pending_confirm)
                    .setPositiveButton(R.string.bot_owner_save_delivery,
                            (dialog, which) -> handleOutcome(
                                    controller.confirmDelivery(Confirmation.DROP_PENDING)))
                    .setNegativeButton(R.string.bot_delivery_keep_settings,
                            (dialog, which) -> controller.cancelConfirmation())
                    .show();
        }
    }

    private void handleBack() {
        if (controller == null || viewModel == null) {
            if (isAdded()) NavHostFragment.findNavController(this).navigateUp();
            return;
        }
        BackAction action = controller.requestBack();
        if (!action.requiresConfirmation()) {
            NavHostFragment.findNavController(this).navigateUp();
            return;
        }
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.bot_owner_discard_title)
                .setPositiveButton(R.string.bot_owner_discard_confirm, (dialog, which) -> {
                    controller.discardChanges();
                    NavHostFragment.findNavController(this).navigateUp();
                })
                .setNegativeButton(R.string.bot_owner_discard_keep, (dialog, which) -> { })
                .show();
    }

    private void showFieldError(@Nullable String field) {
        if (field == null || root == null || !isAdded()) return;
        String validation = getString(R.string.bot_owner_validation_failed);
        switch (field) {
            case "displayName" -> ((TextInputLayout) root.findViewById(
                    R.id.botProfileNameLayout)).setError(validation);
            case "description" -> ((TextInputLayout) root.findViewById(
                    R.id.botProfileDescriptionLayout)).setError(validation);
            case "url" -> ((TextInputLayout) root.findViewById(
                    R.id.botDeliveryUrlLayout)).setError(
                    getString(R.string.bot_delivery_url_error));
            case "secretAction", "secretToken" -> ((TextInputLayout) root.findViewById(
                    R.id.botDeliverySecretLayout)).setError(validation);
            case "mode" -> {
                ((TextInputLayout) root.findViewById(R.id.botDeliveryUrlLayout))
                        .setError(validation);
            }
            default -> { }
        }
    }

    @SuppressWarnings("unchecked")
    private void render(@Nullable MyBotsViewModel.State state) {
        if (root == null || state == null || controller == null) return;
        rendering = true;
        try {
            renderHeader(state);
            renderTabs(state);
            renderMessage(state);
            renderProfile(state);
            renderCommands(state);
            renderDelivery(state);
            if (controller.consumeFreshFailure() && state.getMutationError() != null) {
                showFieldError(state.getMutationError().getField());
            }
        } finally {
            rendering = false;
        }
    }

    private void renderHeader(@Nullable MyBotsViewModel.State state) {
        com.google.android.material.appbar.MaterialToolbar toolbar =
                root.findViewById(R.id.botManageToolbar);
        OwnerBotDto confirmed = state == null ? null : state.getConfirmed();
        if (confirmed != null) {
            toolbar.setTitle(confirmed.getDisplayName());
            toolbar.setSubtitle(confirmed.getUsername());
        } else {
            toolbar.setTitle(R.string.bot_owner_title);
            toolbar.setSubtitle(null);
        }
        View progress = root.findViewById(R.id.botManageProgress);
        View loadingText = root.findViewById(R.id.botManageLoadingText);
        View loadError = root.findViewById(R.id.botManageLoadError);
        View retry = root.findViewById(R.id.botManageRetry);
        View content = root.findViewById(R.id.botManageContent);
        View save = root.findViewById(R.id.botManageSaveButton);
        View tabs = root.findViewById(R.id.botManageTabs);

        boolean loadingDetail = state != null && state.isLoadingDetail()
                && state.getConfirmed() == null;
        progress.setVisibility(loadingDetail ? View.VISIBLE : View.GONE);
        loadingText.setVisibility(loadingDetail ? View.VISIBLE : View.GONE);

        MyBotsRepository.Failure detailError = state == null ? null : state.getDetailError();
        boolean hasError = detailError != null && state.getConfirmed() == null;
        loadError.setVisibility(hasError ? View.VISIBLE : View.GONE);
        if (hasError) {
            int message = detailError.getKind() == MyBotsRepository.Failure.Kind.NOT_FOUND
                    || detailError.getKind() == MyBotsRepository.Failure.Kind.UNAUTHORIZED
                    ? R.string.bot_owner_bot_unavailable
                    : R.string.bot_owner_load_error;
            ((TextView) loadError).setText(message);
        }
        boolean retryVisible = hasError
                && detailError.getKind() != MyBotsRepository.Failure.Kind.NOT_FOUND
                && detailError.getKind() != MyBotsRepository.Failure.Kind.UNAUTHORIZED;
        retry.setVisibility(retryVisible ? View.VISIBLE : View.GONE);
        boolean ready = confirmed != null;
        content.setVisibility(ready ? View.VISIBLE : View.GONE);
        save.setVisibility(ready ? View.VISIBLE : View.GONE);
        tabs.setVisibility(ready ? View.VISIBLE : View.GONE);
    }

    private void renderTabs(@Nullable MyBotsViewModel.State state) {
        TabLayout tabs = root.findViewById(R.id.botManageTabs);
        Tab current = controller.currentTab();
        renderingTabs = true;
        try {
            TabLayout.Tab tab = tabs.getTabAt(current.ordinal());
            if (tab != null && !tab.isSelected()) tab.select();
        } finally {
            renderingTabs = false;
        }
        root.findViewById(R.id.botOwnerProfileView)
                .setVisibility(current == Tab.PROFILE ? View.VISIBLE : View.GONE);
        root.findViewById(R.id.botOwnerCommandsView)
                .setVisibility(current == Tab.COMMANDS ? View.VISIBLE : View.GONE);
        root.findViewById(R.id.botOwnerDeliveryView)
                .setVisibility(current == Tab.DELIVERY ? View.VISIBLE : View.GONE);
        MaterialButton save = root.findViewById(R.id.botManageSaveButton);
        save.setText(switch (current) {
            case PROFILE -> R.string.bot_owner_save_profile;
            case COMMANDS -> R.string.bot_owner_save_commands;
            case DELIVERY -> R.string.bot_owner_save_delivery;
        });
        boolean enabled = state != null && state.getConfirmed() != null
                && state.getPendingMutation() == null && !controller.recoveryRequired()
                && state.isSessionActive();
        save.setEnabled(enabled);
    }

    private void renderMessage(@Nullable MyBotsViewModel.State state) {
        TextView message = root.findViewById(R.id.botManageMessage);
        int res = controller.messageRes();
        if (res == 0 && state != null && state.getMutationError() != null
                && state.getPendingMutation() == null) {
            res = Controller.failureMessageRes(state.getMutationError(), null);
        }
        if (res == 0) {
            message.setText("");
            message.setVisibility(View.GONE);
            return;
        }
        message.setText(res);
        message.setTextColor(MaterialColors.getColor(message, controller.messageIsError()
                ? com.google.android.material.R.attr.colorError
                : com.google.android.material.R.attr.colorOnSurfaceVariant));
        message.setVisibility(View.VISIBLE);
    }

    private void renderProfile(@Nullable MyBotsViewModel.State state) {
        OwnerBotDto confirmed = state == null ? null : state.getConfirmed();
        EditText username = root.findViewById(R.id.botProfileUsernameInput);
        EditText name = root.findViewById(R.id.botProfileNameInput);
        EditText description = root.findViewById(R.id.botProfileDescriptionInput);
        MaterialSwitch enabled = root.findViewById(R.id.botProfileEnabledSwitch);
        if (confirmed == null) return;
        setText(username, confirmed.getUsername());
        String draftName = confirmed.getDisplayName();
        String draftDescription = confirmed.getDescription();
        boolean draftEnabled = confirmed.isEnabled();
        if (state.getProfileDraft() != null) {
            MyBotsViewModel.ProfileDraft draft = state.getProfileDraft();
            if (draft.displayName() != null) draftName = draft.displayName();
            if (draft.description() != null) draftDescription = draft.description();
            if (draft.enabled() != null) draftEnabled = draft.enabled();
        }
        setText(name, draftName);
        setText(description, draftDescription);
        if (enabled.isChecked() != draftEnabled) enabled.setChecked(draftEnabled);

        ((TextView) root.findViewById(R.id.botProfileTokenStatus)).setText(
                confirmed.isCredentialActive() ? R.string.bot_token_active
                        : R.string.bot_token_revoked);
        boolean actionable = state.getPendingMutation() == null
                && !controller.recoveryRequired() && state.isSessionActive();
        root.findViewById(R.id.botProfileRotateToken).setEnabled(actionable);
        root.findViewById(R.id.botProfileRevokeToken).setEnabled(actionable);
        root.findViewById(R.id.botProfileDeleteBot).setEnabled(actionable);
    }

    private void renderCommands(@Nullable MyBotsViewModel.State state) {
        if (state == null || state.getConfirmed() == null || commandAdapter == null) return;
        List<Row> rows = state.getCommandsDraft() == null
                ? List.of() : state.getCommandsDraft();
        boolean pending = state.getPendingMutation() != null;
        if (!rows.equals(lastSubmittedRows)) {
            commandAdapter.submitRows(rows);
            lastSubmittedRows = List.copyOf(rows);
            lastSubmittedErrors = null;
        }
        List<FieldError> errors = state.getCommandErrors() == null
                ? List.of() : state.getCommandErrors();
        if (!errors.equals(lastSubmittedErrors)) {
            commandAdapter.submitErrors(errors);
            lastSubmittedErrors = List.copyOf(errors);
        }
        ((TextView) root.findViewById(R.id.botCommandsCount)).setText(
                String.format(Locale.getDefault(), "%d/%d",
                        rows.size(), BotCommandsEditorRules.MAX_COMMANDS));
        root.findViewById(R.id.botCommandsEmpty).setVisibility(
                rows.isEmpty() ? View.VISIBLE : View.GONE);
        root.findViewById(R.id.botCommandsList).setVisibility(
                rows.isEmpty() ? View.GONE : View.VISIBLE);
        MaterialButton add = root.findViewById(R.id.botCommandsAddButton);
        add.setEnabled(!pending && !controller.recoveryRequired() && state.isSessionActive()
                && rows.size() < BotCommandsEditorRules.MAX_COMMANDS);
        MaterialButton restore = root.findViewById(R.id.botCommandsRestoreButton);
        restore.setVisibility(controller.removedRows().isEmpty() ? View.GONE : View.VISIBLE);
        restore.setEnabled(!pending && !controller.recoveryRequired()
                && state.isSessionActive());
    }

    private void renderDelivery(@Nullable MyBotsViewModel.State state) {
        if (state == null || state.getConfirmed() == null) return;
        OwnerBotDto confirmed = state.getConfirmed();
        DeliveryDto delivery = confirmed.getDelivery();
        boolean pending = state.getPendingMutation() != null
                || controller.recoveryRequired() || !state.isSessionActive();
        DeliveryDraft draft = state.getDeliveryDraft();
        if (draft == null) {
            String mode = delivery == null || delivery.getMode() == null
                    ? MyBotsViewModel.MODE_POLLING : delivery.getMode();
            String url = delivery == null ? null : delivery.getUrl();
            String action = delivery != null && delivery.isSecretConfigured()
                    ? MyBotsViewModel.SECRET_ACTION_KEEP
                    : MyBotsViewModel.SECRET_ACTION_REPLACE;
            draft = new DeliveryDraft(mode, url, action, false);
        }
        boolean configured = delivery != null && delivery.isSecretConfigured();
        String mode = draft.getMode() == null ? MyBotsViewModel.MODE_POLLING : draft.getMode();
        boolean webhook = MyBotsViewModel.MODE_WEBHOOK.equals(mode);

        RadioGroup modeGroup = root.findViewById(R.id.botDeliveryModeGroup);
        modeGroup.setEnabled(!pending);
        ((RadioButton) root.findViewById(R.id.botDeliveryModePolling))
                .setChecked(!webhook);
        ((RadioButton) root.findViewById(R.id.botDeliveryModeWebhook))
                .setChecked(webhook);
        ((RadioButton) root.findViewById(R.id.botDeliveryModePolling)).setEnabled(!pending);
        ((RadioButton) root.findViewById(R.id.botDeliveryModeWebhook)).setEnabled(!pending);

        View urlLayout = root.findViewById(R.id.botDeliveryUrlLayout);
        urlLayout.setVisibility(webhook ? View.VISIBLE : View.GONE);
        EditText urlInput = root.findViewById(R.id.botDeliveryUrlInput);
        setText(urlInput, draft.getUrl());
        urlInput.setEnabled(!pending);

        ((TextView) root.findViewById(R.id.botDeliverySecretStatus)).setText(
                configured ? R.string.bot_delivery_secret_configured
                        : R.string.bot_delivery_secret_not_configured);

        String action = draft.getSecretAction() == null ? MyBotsViewModel.SECRET_ACTION_REPLACE
                : draft.getSecretAction();
        if (!configured) action = MyBotsViewModel.SECRET_ACTION_REPLACE;
        RadioGroup secretGroup = root.findViewById(R.id.botDeliverySecretGroup);
        secretGroup.setEnabled(!pending);
        RadioButton keep = root.findViewById(R.id.botDeliverySecretKeep);
        RadioButton replace = root.findViewById(R.id.botDeliverySecretReplace);
        RadioButton clear = root.findViewById(R.id.botDeliverySecretClear);
        boolean replaceSelected = MyBotsViewModel.SECRET_ACTION_REPLACE.equals(action);
        keep.setChecked(MyBotsViewModel.SECRET_ACTION_KEEP.equals(action));
        replace.setChecked(replaceSelected);
        clear.setChecked(MyBotsViewModel.SECRET_ACTION_CLEAR.equals(action));
        keep.setEnabled(!pending && configured);
        replace.setEnabled(!pending);
        clear.setEnabled(!pending && configured);

        View secretLayout = root.findViewById(R.id.botDeliverySecretLayout);
        boolean secretVisible = webhook && replaceSelected;
        secretLayout.setVisibility(secretVisible ? View.VISIBLE : View.GONE);
        EditText secretInput = root.findViewById(R.id.botDeliverySecretInput);
        secretInput.setEnabled(!pending && secretVisible);
        if (!secretVisible && secretInput.length() > 0) {
            secretInput.setText("");
            secretInput.setSelection(0);
        }
        root.findViewById(R.id.botDeliverySecretHelper).setVisibility(
                webhook && !configured ? View.VISIBLE : View.GONE);

        CheckBox drop = root.findViewById(R.id.botDeliveryDropPending);
        if (drop.isChecked() != draft.isDropPendingUpdates()) {
            drop.setChecked(draft.isDropPendingUpdates());
        }
        drop.setEnabled(!pending);

        int modeRes = Controller.confirmedModeRes(delivery == null ? null : delivery.getMode());
        TextView confirmedMode = root.findViewById(R.id.botDeliveryConfirmedMode);
        confirmedMode.setText(modeRes == 0 ? "" : getString(modeRes));

        setCountValue(R.id.botDeliveryPendingValue,
                delivery == null ? null : delivery.getPendingUpdateCount());
        setCountValue(R.id.botDeliveryInFlightValue,
                delivery == null ? null : delivery.getInFlightCount());
        setTimeValue(R.id.botDeliveryLastSuccessValue,
                delivery == null ? null : delivery.getLastSuccessAt());
        setTimeValue(R.id.botDeliveryNextRetryValue,
                delivery == null ? null : delivery.getNextRetryAt());
        int lastErrorRes = Controller.safeLastErrorRes(
                delivery == null ? null : delivery.getLastErrorCode());
        ((TextView) root.findViewById(R.id.botDeliveryLastErrorValue)).setText(
                lastErrorRes == 0 ? R.string.bot_delivery_not_yet : lastErrorRes);

        root.findViewById(R.id.botDeliveryLoadingText).setVisibility(
                state.isLoadingDelivery() ? View.VISIBLE : View.GONE);
        TextView errorText = root.findViewById(R.id.botDeliveryErrorText);
        int errorRes = Controller.deliveryStatusErrorRes(state.getDeliveryError());
        if (errorRes != 0) {
            errorText.setText(errorRes);
            errorText.setVisibility(View.VISIBLE);
        } else {
            errorText.setText("");
            errorText.setVisibility(View.GONE);
        }
        MaterialButton refresh = root.findViewById(R.id.botDeliveryRefreshButton);
        refresh.setEnabled(!pending && !state.isLoadingDelivery());
        MaterialButton retry = root.findViewById(R.id.botDeliveryRetryButton);
        retry.setVisibility(state.getDeliveryError() != null ? View.VISIBLE : View.GONE);
        retry.setEnabled(!pending && !state.isLoadingDelivery());
    }

    private void setCountValue(int viewId, @Nullable Long count) {
        TextView value = root.findViewById(viewId);
        if (count == null) {
            value.setText(R.string.bot_delivery_not_yet);
        } else {
            value.setText(String.valueOf(count));
        }
    }

    private void setTimeValue(int viewId, @Nullable String iso) {
        String formatted = Controller.formatTime(iso);
        ((TextView) root.findViewById(viewId)).setText(
                formatted == null ? getString(R.string.bot_delivery_not_yet) : formatted);
    }

    private static void setText(EditText input, @Nullable String value) {
        String next = value == null ? "" : value;
        if (!TextUtils.equals(input.getText(), next)) {
            input.setText(next);
            input.setSelection(next.length());
        }
    }

    @Nullable
    private static String text(@Nullable EditText input) {
        if (input == null) return null;
        CharSequence value = input.getText();
        return value == null ? null : value.toString();
    }

    @Nullable
    private static String text(@Nullable CharSequence input) {
        return input == null ? null : input.toString();
    }
}
