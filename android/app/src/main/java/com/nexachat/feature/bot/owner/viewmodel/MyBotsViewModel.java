package com.nexachat.feature.bot.owner.viewmodel;


import com.nexachat.feature.bot.owner.model.BotCommandsEditorRules;
import com.nexachat.feature.bot.owner.dto.FreshBotCredentialDto;
import com.nexachat.feature.bot.owner.repository.MyBotsRepository;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos;
import android.os.Handler;
import android.os.Looper;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;
import com.nexachat.core.network.client.TokenRefresher;
import com.nexachat.feature.bot.owner.model.BotCommandsEditorRules.FieldError;
import com.nexachat.feature.bot.owner.model.BotCommandsEditorRules.Row;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.CommandDto;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.CommandsDto;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.CommandsRequest;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.CreateBotRequest;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.DeliveryDto;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.OwnerBotDto;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.OwnerBotPageDto;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.PatchBotRequest;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.WebhookRequest;
import dagger.hilt.android.lifecycle.HiltViewModel;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Executor;
import javax.inject.Inject;

/**
 * Scoped owner state for My Bots and bot management. List, detail, delivery
 * status and mutations have separate generations and cancellation handles;
 * every callback rechecks session, bot and request scope before publishing on
 * the main executor. Confirmed responses are kept apart from non-secret
 * profile/commands/delivery drafts, and older GET results cannot overwrite a
 * newer confirmed mutation.
 */
@HiltViewModel
public final class MyBotsViewModel extends ViewModel {
    public static final int LIST_LIMIT = 20;
    public static final String MODE_POLLING = "POLLING";
    public static final String MODE_WEBHOOK = "WEBHOOK";
    public static final String SECRET_ACTION_KEEP = OwnerBotDtos.SECRET_ACTION_KEEP;
    public static final String SECRET_ACTION_REPLACE = OwnerBotDtos.SECRET_ACTION_REPLACE;
    public static final String SECRET_ACTION_CLEAR = OwnerBotDtos.SECRET_ACTION_CLEAR;

    public record SessionStamp(long epoch, boolean active) { }

    public interface SessionListener { void onSession(SessionStamp stamp); }

    public interface SessionSource {
        MyBotsRepository.Cancellable subscribe(SessionListener listener);
        boolean runIfCurrent(SessionStamp expected, Runnable action);
    }

    /**
     * Receives a fresh credential synchronously on the main executor only while
     * the current owner/session is foreground and a mutation is still current.
     * The listener must take/consume the token immediately (for example into a
     * transient {@code FreshTokenEvent}); the view model clears any remainder
     * and never stores the credential or token in state.
     */
    public interface FreshCredentialListener {
        void onFreshCredential(@NonNull String botId, @NonNull String operationId,
                               @NonNull FreshBotCredentialDto credential);
    }

    public enum Mutation {
        CREATE, UPDATE_PROFILE, REPLACE_COMMANDS, ROTATE_TOKEN, REVOKE_TOKEN,
        DELETE_BOT, PUT_WEBHOOK, DELETE_WEBHOOK
    }

    public record ProfileDraft(@Nullable String displayName, @Nullable String description,
                               @Nullable Boolean enabled) {
        @Nullable public String getDisplayName() { return displayName; }
        @Nullable public String getDescription() { return description; }
        @Nullable public Boolean getEnabled() { return enabled; }
    }

    public record DeliveryDraft(@Nullable String mode, @Nullable String url,
                                @Nullable String secretAction, boolean dropPendingUpdates) {
        @Nullable public String getMode() { return mode; }
        @Nullable public String getUrl() { return url; }
        @Nullable public String getSecretAction() { return secretAction; }
        public boolean isDropPendingUpdates() { return dropPendingUpdates; }
    }

    public record State(
            long sessionEpoch,
            boolean sessionActive,
            boolean foreground,
            List<OwnerBotDto> bots,
            @Nullable String nextCursor,
            boolean loadingList,
            boolean loadingMore,
            @Nullable MyBotsRepository.Failure listError,
            @Nullable String selectedBotId,
            @Nullable OwnerBotDto confirmed,
            boolean loadingDetail,
            @Nullable MyBotsRepository.Failure detailError,
            boolean loadingDelivery,
            @Nullable MyBotsRepository.Failure deliveryError,
            @Nullable ProfileDraft profileDraft,
            @Nullable List<Row> commandsDraft,
            @Nullable List<FieldError> commandErrors,
            @Nullable DeliveryDraft deliveryDraft,
            @Nullable Mutation pendingMutation,
            @Nullable String pendingBotId,
            @Nullable MyBotsRepository.Failure mutationError,
            boolean mutationUncertain,
            @Nullable String uncertainBotId,
            @Nullable String uncertainOperationId,
            boolean createUncertain,
            @Nullable String createOperationId,
            @Nullable String createUsername,
            long metadataRevision,
            @Nullable String metadataChangedBotId) {
        public State {
            bots = bots == null ? List.of() : List.copyOf(bots);
            commandsDraft = commandsDraft == null ? null : copyRows(commandsDraft);
            commandErrors = commandErrors == null ? null : List.copyOf(commandErrors);
        }

        public long getSessionEpoch() { return sessionEpoch; }
        public boolean isSessionActive() { return sessionActive; }
        public boolean isForeground() { return foreground; }
        public List<OwnerBotDto> getBots() { return bots; }
        @Nullable public String getNextCursor() { return nextCursor; }
        public boolean isLoadingList() { return loadingList; }
        public boolean isLoadingMore() { return loadingMore; }
        @Nullable public MyBotsRepository.Failure getListError() { return listError; }
        @Nullable public String getSelectedBotId() { return selectedBotId; }
        @Nullable public OwnerBotDto getConfirmed() { return confirmed; }
        public boolean isLoadingDetail() { return loadingDetail; }
        @Nullable public MyBotsRepository.Failure getDetailError() { return detailError; }
        public boolean isLoadingDelivery() { return loadingDelivery; }
        @Nullable public MyBotsRepository.Failure getDeliveryError() { return deliveryError; }
        @Nullable public ProfileDraft getProfileDraft() { return profileDraft; }
        @Nullable public List<Row> getCommandsDraft() { return commandsDraft; }
        @Nullable public List<FieldError> getCommandErrors() { return commandErrors; }
        @Nullable public DeliveryDraft getDeliveryDraft() { return deliveryDraft; }
        @Nullable public Mutation getPendingMutation() { return pendingMutation; }
        @Nullable public String getPendingBotId() { return pendingBotId; }
        @Nullable public MyBotsRepository.Failure getMutationError() { return mutationError; }
        public boolean isMutationUncertain() { return mutationUncertain; }
        @Nullable public String getUncertainBotId() { return uncertainBotId; }
        @Nullable public String getUncertainOperationId() { return uncertainOperationId; }
        public boolean isCreateUncertain() { return createUncertain; }
        @Nullable public String getCreateOperationId() { return createOperationId; }
        @Nullable public String getCreateUsername() { return createUsername; }
        public long getMetadataRevision() { return metadataRevision; }
        @Nullable public String getMetadataChangedBotId() { return metadataChangedBotId; }
        public boolean isMutating() { return pendingMutation != null; }
        public boolean isReconcileRequired() { return mutationUncertain; }
    }

    private final Object lock = new Object();
    private final MyBotsRepository repository;
    private final SessionSource sessions;
    private final Executor mainExecutor;
    private final MutableLiveData<State> uiState = new MutableLiveData<>();
    private MyBotsRepository.Cancellable sessionRegistration;

    private SessionStamp stamp = new SessionStamp(0L, false);
    private boolean foreground = true;
    private boolean cleared;
    private long version;
    private long sequence;

    // List scope.
    private List<OwnerBotDto> bots = List.of();
    @Nullable private String nextCursor;
    private boolean loadingList;
    private boolean loadingMore;
    @Nullable private MyBotsRepository.Failure listError;
    @Nullable private Request listRequest;
    private long listGeneration;
    private long listQueryGeneration;

    // Detail and delivery-status scopes.
    @Nullable private String selectedBotId;
    @Nullable private OwnerBotDto confirmed;
    private boolean loadingDetail;
    @Nullable private MyBotsRepository.Failure detailError;
    @Nullable private Request detailRequest;
    private long detailGeneration;
    private boolean loadingDelivery;
    @Nullable private MyBotsRepository.Failure deliveryError;
    @Nullable private Request deliveryRequest;
    private long deliveryGeneration;

    // Non-secret drafts and validation errors.
    @Nullable private ProfileDraft profileDraft;
    @Nullable private List<Row> commandsDraft;
    @Nullable private List<FieldError> commandErrors;
    @Nullable private DeliveryDraft deliveryDraft;

    // Mutation scope.
    @Nullable private MutationRequest mutationRequest;
    @Nullable private Mutation pendingMutation;
    @Nullable private String pendingBotId;
    @Nullable private MyBotsRepository.Failure mutationError;
    private boolean mutationUncertain;
    @Nullable private String uncertainBotId;
    @Nullable private String uncertainOperationId;
    private boolean createUncertain;
    @Nullable private String createOperationId;
    @Nullable private String createUsername;
    @Nullable private String createDisplayName;
    @Nullable private String createDescription;
    private long mutationGeneration;
    @Nullable private FreshCredentialListener credentialListener;

    // Owner metadata refresh signal (profile/commands/delivery/token/lifecycle).
    private long metadataRevision;
    @Nullable private String metadataChangedBotId;

    @Inject
    public MyBotsViewModel(MyBotsRepository repository, TokenRefresher refresher) {
        this(repository, new RefresherSessionSource(refresher),
                action -> new Handler(Looper.getMainLooper()).post(action));
    }

    /** Test boundary for ignored cancellation, reordered callbacks and queued publication. */
    public MyBotsViewModel(MyBotsRepository repository, SessionSource sessions,
                           Executor mainExecutor) {
        this.repository = Objects.requireNonNull(repository, "repository");
        this.sessions = Objects.requireNonNull(sessions, "sessions");
        this.mainExecutor = Objects.requireNonNull(mainExecutor, "mainExecutor");
        sessionRegistration = sessions.subscribe(this::sessionChanged);
    }

    public LiveData<State> getUiState() { return uiState; }

    public State getCurrentState() { synchronized (lock) { return snapshot(); } }

    public long getMetadataRevision() { synchronized (lock) { return metadataRevision; } }

    public void setCredentialListener(@Nullable FreshCredentialListener listener) {
        synchronized (lock) {
            if (cleared) return;
            credentialListener = listener;
        }
    }

    // ------------------------------------------------------------ lifecycle

    /** Hook for the owner host/editor while it is visible. */
    public void onHostForeground() {
        boolean changed = false;
        synchronized (lock) {
            if (cleared) return;
            if (!foreground) { foreground = true; changed = true; version++; }
        }
        if (changed) publishSnapshot();
    }

    /**
     * Background/destroy hook: clears receipt listener references and cancels an
     * in-flight webhook-secret mutation as an uncertain result while keeping the
     * non-secret delivery draft. Ordinary read/profile/command mutations are not
     * cancelled by view backgrounding.
     */
    public void onHostBackground() {
        List<MyBotsRepository.Cancellable> cancel = new ArrayList<>();
        boolean changed = false;
        synchronized (lock) {
            if (cleared) return;
            if (foreground) { foreground = false; changed = true; }
            if (credentialListener != null) { credentialListener = null; changed = true; }
            if (mutationRequest != null && mutationRequest.mutation == Mutation.PUT_WEBHOOK) {
                MutationRequest request = mutationRequest;
                mutationRequest = null;
                pendingMutation = null;
                pendingBotId = null;
                request.completed = true;
                if (request.handle != null) {
                    cancel.add(request.handle);
                    request.handle = null;
                }
                WebhookRequest secretRequest = request.webhookRequest;
                request.webhookRequest = null;
                clearSecret(secretRequest);
                mutationGeneration++;
                mutationUncertain = true;
                uncertainBotId = request.botId;
                uncertainOperationId = request.operationId;
                mutationError = MyBotsRepository.Failure.offline(true);
                changed = true;
            }
            if (changed) version++;
        }
        for (MyBotsRepository.Cancellable handle : cancel) cancel(handle);
        if (changed) publishSnapshot();
    }

    public void onHostDestroyed() { onHostBackground(); }

    private void sessionChanged(SessionStamp next) {
        if (next == null) return;
        List<MyBotsRepository.Cancellable> cancel = new ArrayList<>();
        synchronized (lock) {
            if (cleared || stamp.equals(next)) return;
            collectAndDetachAllLocked(cancel);
            stamp = next;
            clearScopesLocked();
            metadataRevision++;
            metadataChangedBotId = null;
            version++;
        }
        for (MyBotsRepository.Cancellable handle : cancel) cancel(handle);
        publishSnapshot();
        if (next.active()) refreshList();
    }

    @Override protected void onCleared() {
        List<MyBotsRepository.Cancellable> cancel = new ArrayList<>();
        synchronized (lock) {
            if (cleared) return;
            cleared = true;
            collectAndDetachAllLocked(cancel);
            clearScopesLocked();
            if (sessionRegistration != null) {
                cancel.add(sessionRegistration);
                sessionRegistration = null;
            }
            version++;
        }
        for (MyBotsRepository.Cancellable handle : cancel) cancel(handle);
        super.onCleared();
    }

    // --------------------------------------------------------------- list

    public void refreshList() {
        List<MyBotsRepository.Cancellable> cancel = new ArrayList<>();
        Request request;
        synchronized (lock) {
            if (cleared || !stamp.active()) return;
            addIfPresent(cancel, detachListLocked());
            listGeneration++;
            listQueryGeneration++;
            loadingList = true;
            loadingMore = false;
            listError = null;
            request = new Request(++sequence, listGeneration, stamp, null);
            request.queryGeneration = listQueryGeneration;
            request.append = false;
            listRequest = request;
            version++;
        }
        for (MyBotsRepository.Cancellable handle : cancel) cancel(handle);
        publishSnapshot();
        startList(request);
    }

    public void loadMore() {
        List<MyBotsRepository.Cancellable> cancel = new ArrayList<>();
        Request request;
        synchronized (lock) {
            if (cleared || !stamp.active() || loadingList || loadingMore || listRequest != null
                    || nextCursor == null || nextCursor.isBlank()) return;
            addIfPresent(cancel, detachListLocked());
            listGeneration++;
            loadingMore = true;
            listError = null;
            request = new Request(++sequence, listGeneration, stamp, null);
            request.queryGeneration = listQueryGeneration;
            request.append = true;
            request.cursor = nextCursor;
            listRequest = request;
            version++;
        }
        for (MyBotsRepository.Cancellable handle : cancel) cancel(handle);
        publishSnapshot();
        startList(request);
    }

    private void startList(Request request) {
        synchronized (lock) { if (!isCurrentList(request)) return; }
        MyBotsRepository.Callback<OwnerBotPageDto> callback = new MyBotsRepository.Callback<>() {
            @Override public void onSuccess(OwnerBotPageDto value) {
                completeList(request, value, null);
            }
            @Override public void onFailure(MyBotsRepository.Failure failure) {
                completeList(request, null, failure == null
                        ? MyBotsRepository.Failure.unknown(false) : failure);
            }
        };
        MyBotsRepository.Cancellable handle;
        try {
            handle = repository.listBots(LIST_LIMIT,
                    request.append ? request.cursor : null, callback);
        } catch (RuntimeException failure) {
            completeList(request, null, MyBotsRepository.Failure.unknown(false));
            return;
        }
        boolean obsolete;
        synchronized (lock) {
            if (isCurrentList(request)) {
                request.handle = handle;
                obsolete = false;
            } else {
                obsolete = !request.completed;
            }
        }
        if (obsolete) cancel(handle);
    }

    private void completeList(Request request, @Nullable OwnerBotPageDto page,
                              @Nullable MyBotsRepository.Failure failure) {
        mainExecutor.execute(() -> sessions.runIfCurrent(request.stamp, () -> {
            List<MyBotsRepository.Cancellable> lateCancel = new ArrayList<>();
            boolean changed = false;
            synchronized (lock) {
                if (!isCurrentList(request)) {
                    if (!request.completed && request.handle != null) {
                        lateCancel.add(request.handle);
                        request.handle = null;
                    }
                } else {
                    request.completed = true;
                    listRequest = null;
                    request.handle = null;
                    loadingList = false;
                    loadingMore = false;
                    OwnerBotPageDto verified = page == null ? null : page.verifiedCopy();
                    MyBotsRepository.Failure effective = failure;
                    if (effective == null && verified == null) {
                        effective = MyBotsRepository.Failure.unknown(false);
                    }
                    if (effective == null) {
                        if (request.append) {
                            bots = mergePage(bots, verified.getItems());
                        } else {
                            bots = List.copyOf(verified.getItems());
                        }
                        nextCursor = verified.getNextCursor();
                        listError = null;
                        reconcileCreateFromListLocked();
                    } else {
                        listError = effective;
                    }
                    version++;
                    changed = true;
                }
            }
            for (MyBotsRepository.Cancellable handle : lateCancel) cancel(handle);
            if (changed) publishSnapshot();
        }));
    }

    // ------------------------------------------------------------- detail

    public boolean selectBot(@Nullable String botId) {
        if (botId == null || botId.isBlank()) return false;
        List<MyBotsRepository.Cancellable> cancel = new ArrayList<>();
        boolean startLoad;
        synchronized (lock) {
            if (cleared || !stamp.active()) return false;
            if (Objects.equals(selectedBotId, botId)) {
                startLoad = confirmed == null && detailRequest == null;
                if (!startLoad) return true;
            } else {
                addIfPresent(cancel, detachDetailLocked());
                addIfPresent(cancel, detachDeliveryLocked());
                addIfPresent(cancel, detachMutationLocked());
                selectedBotId = botId;
                confirmed = null;
                loadingDetail = false;
                detailError = null;
                loadingDelivery = false;
                deliveryError = null;
                profileDraft = null;
                commandsDraft = null;
                commandErrors = null;
                deliveryDraft = null;
                pendingMutation = null;
                pendingBotId = null;
                mutationError = null;
                mutationUncertain = false;
                uncertainBotId = null;
                uncertainOperationId = null;
                detailGeneration++;
                deliveryGeneration++;
                mutationGeneration++;
                version++;
                startLoad = true;
            }
        }
        for (MyBotsRepository.Cancellable handle : cancel) cancel(handle);
        publishSnapshot();
        if (startLoad) loadDetail(botId);
        return true;
    }

    public boolean refreshBot() {
        String botId;
        synchronized (lock) {
            if (cleared || !stamp.active() || selectedBotId == null
                    || pendingMutation != null) return false;
            botId = selectedBotId;
        }
        loadDetail(botId);
        return true;
    }

    private void loadDetail(String botId) {
        List<MyBotsRepository.Cancellable> cancel = new ArrayList<>();
        Request request;
        synchronized (lock) {
            if (cleared || !stamp.active() || !Objects.equals(selectedBotId, botId)
                    || pendingMutation != null) return;
            addIfPresent(cancel, detachDetailLocked());
            detailGeneration++;
            loadingDetail = true;
            detailError = null;
            request = new Request(++sequence, detailGeneration, stamp, botId);
            detailRequest = request;
            version++;
        }
        for (MyBotsRepository.Cancellable handle : cancel) cancel(handle);
        publishSnapshot();
        startDetail(request);
    }

    private void startDetail(Request request) {
        synchronized (lock) { if (!isCurrentDetail(request)) return; }
        MyBotsRepository.Callback<OwnerBotDto> callback = new MyBotsRepository.Callback<>() {
            @Override public void onSuccess(OwnerBotDto value) {
                completeDetail(request, value, null);
            }
            @Override public void onFailure(MyBotsRepository.Failure failure) {
                completeDetail(request, null, failure == null
                        ? MyBotsRepository.Failure.unknown(false) : failure);
            }
        };
        MyBotsRepository.Cancellable handle;
        try {
            handle = repository.getBot(request.botId, callback);
        } catch (RuntimeException failure) {
            completeDetail(request, null, MyBotsRepository.Failure.unknown(false));
            return;
        }
        boolean obsolete;
        synchronized (lock) {
            if (isCurrentDetail(request)) {
                request.handle = handle;
                obsolete = false;
            } else {
                obsolete = !request.completed;
            }
        }
        if (obsolete) cancel(handle);
    }

    private void completeDetail(Request request, @Nullable OwnerBotDto body,
                                @Nullable MyBotsRepository.Failure failure) {
        mainExecutor.execute(() -> sessions.runIfCurrent(request.stamp, () -> {
            List<MyBotsRepository.Cancellable> lateCancel = new ArrayList<>();
            boolean changed = false;
            synchronized (lock) {
                if (!isCurrentDetail(request)) {
                    if (!request.completed && request.handle != null) {
                        lateCancel.add(request.handle);
                        request.handle = null;
                    }
                } else {
                    request.completed = true;
                    detailRequest = null;
                    request.handle = null;
                    loadingDetail = false;
                    OwnerBotDto verified = body == null ? null : body.verifiedCopy();
                    MyBotsRepository.Failure effective = failure;
                    if (effective == null && (verified == null
                            || !Objects.equals(verified.getId(), request.botId))) {
                        effective = MyBotsRepository.Failure.unknown(false);
                    }
                    if (effective == null) {
                        confirmed = verified;
                        detailError = null;
                        upsertListLocked(verified);
                        initializeDraftsLocked();
                        reconcileUncertainLocked(request.botId);
                        addIfPresent(lateCancel, detachDeliveryLocked());
                        deliveryGeneration++;
                        loadingDelivery = false;
                    } else {
                        detailError = effective;
                        if (effective.getKind() == MyBotsRepository.Failure.Kind.NOT_FOUND
                                || effective.getKind()
                                == MyBotsRepository.Failure.Kind.UNAUTHORIZED) {
                            confirmed = null;
                            profileDraft = null;
                            commandsDraft = null;
                            commandErrors = null;
                            deliveryDraft = null;
                            addIfPresent(lateCancel, detachDeliveryLocked());
                            deliveryGeneration++;
                            loadingDelivery = false;
                            deliveryError = null;
                        }
                    }
                    version++;
                    changed = true;
                }
            }
            for (MyBotsRepository.Cancellable handle : lateCancel) cancel(handle);
            if (changed) publishSnapshot();
        }));
    }

    // ------------------------------------------------------------ drafts

    public boolean setProfileDraft(@Nullable String displayName, @Nullable String description,
                                   @Nullable Boolean enabled) {
        synchronized (lock) {
            if (cleared || selectedBotId == null || confirmed == null) return false;
            profileDraft = new ProfileDraft(displayName, description, enabled);
            version++;
        }
        publishSnapshot();
        return true;
    }

    public boolean setCommandsDraft(@Nullable List<Row> rows) {
        synchronized (lock) {
            if (cleared || selectedBotId == null || confirmed == null) return false;
            commandsDraft = rows == null ? List.of() : copyRows(rows);
            commandErrors = null;
            version++;
        }
        publishSnapshot();
        return true;
    }

    public boolean setDeliveryDraft(@Nullable DeliveryDraft draft) {
        synchronized (lock) {
            if (cleared || selectedBotId == null || confirmed == null) return false;
            deliveryDraft = draft;
            version++;
        }
        publishSnapshot();
        return true;
    }

    // ----------------------------------------------------------- mutations

    public boolean saveProfile() {
        MutationStart start = null;
        boolean invalid = false;
        String botId = null;
        PatchBotRequest patch = null;
        synchronized (lock) {
            if (!canMutateSelectedLocked()) return false;
            ProfileDraft draft = profileDraft != null ? profileDraft
                    : new ProfileDraft(confirmed.getDisplayName(),
                    confirmed.getDescription(), confirmed.getEnabled());
            String displayName = draft.displayName();
            String description = draft.description();
            Boolean enabled = draft.enabled() != null ? draft.enabled() : confirmed.getEnabled();
            String field = null;
            if (!OwnerBotDtos.isValidDisplayName(displayName)) field = "displayName";
            else if (!OwnerBotDtos.isValidDescription(description)) field = "description";
            if (field != null) {
                mutationError = MyBotsRepository.Failure.local(
                        MyBotsRepository.Failure.Kind.VALIDATION, 400,
                        "VALIDATION_FAILED", field);
                version++;
                invalid = true;
            } else {
                patch = new PatchBotRequest(displayName, description, enabled);
                botId = selectedBotId;
                start = beginMutationLocked(Mutation.UPDATE_PROFILE, botId, null,
                        null, null, null);
            }
        }
        if (invalid) { publishSnapshot(); return false; }
        List<MyBotsRepository.Cancellable> cancel = new ArrayList<>();
        addIfPresent(cancel, start.oldDetail);
        addIfPresent(cancel, start.oldDelivery);
        for (MyBotsRepository.Cancellable handle : cancel) cancel(handle);
        publishSnapshot();
        startUpdateProfile(start.request, botId, patch);
        return true;
    }

    public boolean saveCommands() {
        MutationStart start = null;
        boolean invalid = false;
        String botId = null;
        CommandsRequest requestBody = null;
        synchronized (lock) {
            if (!canMutateSelectedLocked()) return false;
            List<Row> rows = commandsDraft == null ? List.of() : commandsDraft;
            BotCommandsEditorRules.Result result = BotCommandsEditorRules.validate(rows);
            if (!result.isValid()) {
                commandErrors = result.getErrors();
                FieldError first = result.getErrors().isEmpty() ? null : result.getErrors().get(0);
                mutationError = MyBotsRepository.Failure.local(
                        MyBotsRepository.Failure.Kind.VALIDATION, 400, "VALIDATION_FAILED",
                        first == null ? "commands" : first.field());
                version++;
                invalid = true;
            } else {
                commandErrors = null;
                requestBody = result.getRequest();
                botId = selectedBotId;
                start = beginMutationLocked(Mutation.REPLACE_COMMANDS, botId, null,
                        null, null, null);
            }
        }
        if (invalid) { publishSnapshot(); return false; }
        List<MyBotsRepository.Cancellable> cancel = new ArrayList<>();
        addIfPresent(cancel, start.oldDetail);
        addIfPresent(cancel, start.oldDelivery);
        for (MyBotsRepository.Cancellable handle : cancel) cancel(handle);
        publishSnapshot();
        startCommandsMutation(start.request, botId, requestBody);
        return true;
    }

    public boolean saveDelivery() { return saveDeliveryInternal(null, null); }

    public boolean saveDelivery(@Nullable String secretToken) {
        return saveDeliveryInternal(null, secretToken);
    }

    /**
     * Explicit delivery save using a request already built by the owned
     * transient secret draft. The request secret is cleared on terminal failure,
     * success, cancellation or lifecycle exit; it is never stored in VM state.
     */
    public boolean saveDeliveryRequest(@Nullable WebhookRequest request) {
        if (request == null) return false;
        return saveDeliveryInternal(request, null);
    }

    private boolean saveDeliveryInternal(@Nullable WebhookRequest prebuilt,
                                         @Nullable String secretToken) {
        MutationStart start = null;
        boolean invalid = false;
        String botId = null;
        WebhookRequest requestToSend = null;
        boolean deleteWebhook = false;
        boolean deleteDrop = false;
        synchronized (lock) {
            if (!canMutateSelectedLocked()) {
                if (prebuilt != null) prebuilt.clearSecret();
                return false;
            }
            botId = selectedBotId;
            DeliveryDraft draft = deliveryDraft != null ? deliveryDraft
                    : deliveryDraftFrom(confirmed.getDelivery());
            String mode = draft.mode();
            if (prebuilt != null && mode == null) mode = MODE_WEBHOOK;
            String field = null;
            if (MODE_POLLING.equals(mode)) {
                if (prebuilt != null) {
                    prebuilt.clearSecret();
                    field = "mode";
                } else {
                    deleteWebhook = true;
                    deleteDrop = draft.dropPendingUpdates();
                }
            } else if (MODE_WEBHOOK.equals(mode)) {
                String url = prebuilt != null ? prebuilt.getUrl() : draft.url();
                String action = prebuilt != null ? prebuilt.getSecretAction()
                        : draft.secretAction();
                boolean drop = prebuilt != null
                        ? Boolean.TRUE.equals(prebuilt.getDropPendingUpdates())
                        : draft.dropPendingUpdates();
                String secret = prebuilt != null ? prebuilt.getSecretToken() : secretToken;
                boolean configured = confirmed.getDelivery() != null
                        && confirmed.getDelivery().isSecretConfigured();
                if (!isValidWebhookUrl(url)) {
                    field = "url";
                } else if (!SECRET_ACTION_KEEP.equals(action)
                        && !SECRET_ACTION_REPLACE.equals(action)
                        && !SECRET_ACTION_CLEAR.equals(action)) {
                    field = "secretAction";
                } else if ((SECRET_ACTION_KEEP.equals(action)
                        || SECRET_ACTION_CLEAR.equals(action)) && !configured) {
                    field = "secretAction";
                } else if (SECRET_ACTION_REPLACE.equals(action)
                        && !OwnerBotDtos.isValidWebhookSecret(secret)) {
                    field = "secretToken";
                }
                if (field == null) {
                    if (prebuilt != null) {
                        if (!SECRET_ACTION_REPLACE.equals(action)) prebuilt.clearSecret();
                        requestToSend = prebuilt;
                    } else {
                        requestToSend = new WebhookRequest(url, action,
                                SECRET_ACTION_REPLACE.equals(action) ? secret : null, drop);
                    }
                } else if (prebuilt != null) {
                    prebuilt.clearSecret();
                }
            } else {
                field = "mode";
                if (prebuilt != null) prebuilt.clearSecret();
            }
            if (field != null) {
                mutationError = MyBotsRepository.Failure.local(
                        MyBotsRepository.Failure.Kind.VALIDATION, 400,
                        "VALIDATION_FAILED", field);
                version++;
                invalid = true;
            } else {
                start = beginMutationLocked(deleteWebhook ? Mutation.DELETE_WEBHOOK
                        : Mutation.PUT_WEBHOOK, botId, null, null, null, null);
                if (!deleteWebhook) start.request.webhookRequest = requestToSend;
            }
        }
        if (invalid) { publishSnapshot(); return false; }
        List<MyBotsRepository.Cancellable> cancel = new ArrayList<>();
        addIfPresent(cancel, start.oldDetail);
        addIfPresent(cancel, start.oldDelivery);
        for (MyBotsRepository.Cancellable handle : cancel) cancel(handle);
        publishSnapshot();
        if (deleteWebhook) {
            startDeleteWebhookMutation(start.request, botId, deleteDrop);
        } else {
            startPutWebhookMutation(start.request, botId, requestToSend);
        }
        return true;
    }

    public boolean createBot(@NonNull String username, @NonNull String displayName,
                             @Nullable String description) {
        MutationStart start = null;
        boolean invalid = false;
        synchronized (lock) {
            if (!canCreateLocked()) return false;
            String field = null;
            if (!OwnerBotDtos.isValidUsername(username)) field = "username";
            else if (!OwnerBotDtos.isValidDisplayName(displayName)) field = "displayName";
            else if (!OwnerBotDtos.isValidDescription(description)) field = "description";
            if (field != null) {
                mutationError = MyBotsRepository.Failure.local(
                        MyBotsRepository.Failure.Kind.VALIDATION, 400,
                        "VALIDATION_FAILED", field);
                version++;
                invalid = true;
                start = null;
            } else {
                String operationId = UUID.randomUUID().toString();
                start = beginMutationLocked(Mutation.CREATE, null, operationId,
                        username, displayName, description);
            }
        }
        if (invalid) { publishSnapshot(); return false; }
        cancelStartGetHandles(start);
        publishSnapshot();
        startCreateMutation(start.request, start.request.operationId,
                new CreateBotRequest(username, displayName, description));
        return true;
    }

    /** Explicit retry of the retained uncertain create operation (never automatic). */
    public boolean retryCreate() {
        MutationStart start = null;
        CreateBotRequest body;
        String operationId;
        synchronized (lock) {
            if (cleared || !stamp.active() || pendingMutation != null
                    || mutationRequest != null || !createUncertain
                    || createOperationId == null || createUsername == null) return false;
            operationId = createOperationId;
            body = new CreateBotRequest(createUsername, createDisplayName, createDescription);
            start = beginMutationLocked(Mutation.CREATE, null, operationId,
                    createUsername, createDisplayName, createDescription);
        }
        cancelStartGetHandles(start);
        publishSnapshot();
        startCreateMutation(start.request, operationId, body);
        return true;
    }

    public boolean rotateToken(@Nullable String botId) {
        return rotateToken(botId, UUID.randomUUID().toString());
    }

    public boolean rotateToken(@Nullable String botId, @Nullable String idempotencyKey) {
        MutationStart start = null;
        boolean invalid = false;
        String key = idempotencyKey;
        synchronized (lock) {
            if (!canMutateSelectedLocked()) return false;
            if (botId == null || !Objects.equals(selectedBotId, botId)
                    || confirmed == null || !Objects.equals(confirmed.getId(), botId)) return false;
            if (idempotencyKey == null || idempotencyKey.isBlank()) {
                mutationError = MyBotsRepository.Failure.local(
                        MyBotsRepository.Failure.Kind.VALIDATION, 400,
                        "VALIDATION_FAILED", "Idempotency-Key");
                version++;
                invalid = true;
                start = null;
            } else {
                start = beginMutationLocked(Mutation.ROTATE_TOKEN, botId, key,
                        null, null, null);
            }
        }
        if (invalid) { publishSnapshot(); return false; }
        cancelStartGetHandles(start);
        publishSnapshot();
        startRotateMutation(start.request, botId, key);
        return true;
    }

    public boolean revokeToken(@Nullable String botId) {
        MutationStart start = null;
        synchronized (lock) {
            if (!canMutateSelectedLocked()) return false;
            if (botId == null || !Objects.equals(selectedBotId, botId)
                    || confirmed == null || !Objects.equals(confirmed.getId(), botId)) return false;
            start = beginMutationLocked(Mutation.REVOKE_TOKEN, botId, null,
                    null, null, null);
        }
        cancelStartGetHandles(start);
        publishSnapshot();
        startRevokeMutation(start.request, botId);
        return true;
    }

    public boolean deleteBot(@Nullable String botId) {
        MutationStart start = null;
        synchronized (lock) {
            if (!canMutateSelectedLocked()) return false;
            if (botId == null || !Objects.equals(selectedBotId, botId)
                    || confirmed == null || !Objects.equals(confirmed.getId(), botId)) return false;
            start = beginMutationLocked(Mutation.DELETE_BOT, botId, null,
                    null, null, null);
        }
        cancelStartGetHandles(start);
        publishSnapshot();
        startDeleteMutation(start.request, botId);
        return true;
    }

    // ----------------------------------------------------- mutation starts

    private void startUpdateProfile(MutationRequest request, String botId, PatchBotRequest patch) {
        synchronized (lock) { if (!isCurrentMutation(request)) return; }
        MyBotsRepository.Callback<OwnerBotDto> callback = new MyBotsRepository.Callback<>() {
            @Override public void onSuccess(OwnerBotDto value) {
                completeOwnerMutation(request, value, null, true);
            }
            @Override public void onFailure(MyBotsRepository.Failure failure) {
                completeOwnerMutation(request, null, failure == null
                        ? MyBotsRepository.Failure.unknown(true) : failure, true);
            }
        };
        MyBotsRepository.Cancellable handle;
        try {
            handle = repository.updateBot(botId, patch, callback);
        } catch (RuntimeException failure) {
            completeOwnerMutation(request, null, MyBotsRepository.Failure.unknown(true), true);
            return;
        }
        storeMutationHandle(request, handle);
    }

    private void startCommandsMutation(MutationRequest request, String botId,
                                       CommandsRequest body) {
        synchronized (lock) { if (!isCurrentMutation(request)) return; }
        MyBotsRepository.Callback<CommandsDto> callback = new MyBotsRepository.Callback<>() {
            @Override public void onSuccess(CommandsDto value) {
                completeCommandsMutation(request, value, null);
            }
            @Override public void onFailure(MyBotsRepository.Failure failure) {
                completeCommandsMutation(request, null, failure == null
                        ? MyBotsRepository.Failure.unknown(true) : failure);
            }
        };
        MyBotsRepository.Cancellable handle;
        try {
            handle = repository.replaceCommands(botId, body, callback);
        } catch (RuntimeException failure) {
            completeCommandsMutation(request, null, MyBotsRepository.Failure.unknown(true));
            return;
        }
        storeMutationHandle(request, handle);
    }

    private void startPutWebhookMutation(MutationRequest request, String botId,
                                         WebhookRequest body) {
        synchronized (lock) { if (!isCurrentMutation(request)) return; }
        MyBotsRepository.Callback<DeliveryDto> callback = new MyBotsRepository.Callback<>() {
            @Override public void onSuccess(DeliveryDto value) {
                completeDeliveryMutation(request, value, null);
            }
            @Override public void onFailure(MyBotsRepository.Failure failure) {
                completeDeliveryMutation(request, null, failure == null
                        ? MyBotsRepository.Failure.unknown(true) : failure);
            }
        };
        MyBotsRepository.Cancellable handle;
        try {
            handle = repository.putWebhook(botId, body, callback);
        } catch (RuntimeException failure) {
            completeDeliveryMutation(request, null, MyBotsRepository.Failure.unknown(true));
            return;
        }
        storeMutationHandle(request, handle);
    }

    private void startDeleteWebhookMutation(MutationRequest request, String botId,
                                            boolean dropPendingUpdates) {
        synchronized (lock) { if (!isCurrentMutation(request)) return; }
        MyBotsRepository.Callback<DeliveryDto> callback = new MyBotsRepository.Callback<>() {
            @Override public void onSuccess(DeliveryDto value) {
                completeDeliveryMutation(request, value, null);
            }
            @Override public void onFailure(MyBotsRepository.Failure failure) {
                completeDeliveryMutation(request, null, failure == null
                        ? MyBotsRepository.Failure.unknown(true) : failure);
            }
        };
        MyBotsRepository.Cancellable handle;
        try {
            handle = repository.deleteWebhook(botId, dropPendingUpdates, callback);
        } catch (RuntimeException failure) {
            completeDeliveryMutation(request, null, MyBotsRepository.Failure.unknown(true));
            return;
        }
        storeMutationHandle(request, handle);
    }

    private void startCreateMutation(MutationRequest request, String operationId,
                                     CreateBotRequest body) {
        synchronized (lock) { if (!isCurrentMutation(request)) return; }
        MyBotsRepository.Callback<FreshBotCredentialDto> callback =
                new MyBotsRepository.Callback<>() {
                    @Override public void onSuccess(FreshBotCredentialDto value) {
                        completeCreateMutation(request, value, null);
                    }
                    @Override public void onFailure(MyBotsRepository.Failure failure) {
                        completeCreateMutation(request, null, failure == null
                                ? MyBotsRepository.Failure.unknown(true) : failure);
                    }
                };
        MyBotsRepository.Cancellable handle;
        try {
            handle = repository.createBot(operationId, body, callback);
        } catch (RuntimeException failure) {
            completeCreateMutation(request, null, MyBotsRepository.Failure.unknown(true));
            return;
        }
        storeMutationHandle(request, handle);
    }

    private void startRotateMutation(MutationRequest request, String botId,
                                     String operationId) {
        synchronized (lock) { if (!isCurrentMutation(request)) return; }
        MyBotsRepository.Callback<FreshBotCredentialDto> callback =
                new MyBotsRepository.Callback<>() {
                    @Override public void onSuccess(FreshBotCredentialDto value) {
                        completeRotateMutation(request, value, null);
                    }
                    @Override public void onFailure(MyBotsRepository.Failure failure) {
                        completeRotateMutation(request, null, failure == null
                                ? MyBotsRepository.Failure.unknown(true) : failure);
                    }
                };
        MyBotsRepository.Cancellable handle;
        try {
            handle = repository.rotateToken(botId, operationId, callback);
        } catch (RuntimeException failure) {
            completeRotateMutation(request, null, MyBotsRepository.Failure.unknown(true));
            return;
        }
        storeMutationHandle(request, handle);
    }

    private void startRevokeMutation(MutationRequest request, String botId) {
        synchronized (lock) { if (!isCurrentMutation(request)) return; }
        MyBotsRepository.Callback<OwnerBotDto> callback = new MyBotsRepository.Callback<>() {
            @Override public void onSuccess(OwnerBotDto value) {
                completeOwnerMutation(request, value, null, false);
            }
            @Override public void onFailure(MyBotsRepository.Failure failure) {
                completeOwnerMutation(request, null, failure == null
                        ? MyBotsRepository.Failure.unknown(true) : failure, false);
            }
        };
        MyBotsRepository.Cancellable handle;
        try {
            handle = repository.revokeToken(botId, callback);
        } catch (RuntimeException failure) {
            completeOwnerMutation(request, null, MyBotsRepository.Failure.unknown(true), false);
            return;
        }
        storeMutationHandle(request, handle);
    }

    private void startDeleteMutation(MutationRequest request, String botId) {
        synchronized (lock) { if (!isCurrentMutation(request)) return; }
        MyBotsRepository.CompletionCallback callback = new MyBotsRepository.CompletionCallback() {
            @Override public void onSuccess() { completeDeleteMutation(request, null); }
            @Override public void onFailure(MyBotsRepository.Failure failure) {
                completeDeleteMutation(request, failure == null
                        ? MyBotsRepository.Failure.unknown(true) : failure);
            }
        };
        MyBotsRepository.Cancellable handle;
        try {
            handle = repository.deleteBot(botId, callback);
        } catch (RuntimeException failure) {
            completeDeleteMutation(request, MyBotsRepository.Failure.unknown(true));
            return;
        }
        storeMutationHandle(request, handle);
    }

    private void storeMutationHandle(MutationRequest request,
                                     MyBotsRepository.Cancellable handle) {
        boolean obsolete;
        synchronized (lock) {
            if (isCurrentMutation(request)) {
                request.handle = handle;
                obsolete = false;
            } else {
                obsolete = !request.completed;
            }
        }
        if (obsolete) cancel(handle);
    }

    // ------------------------------------------------- mutation completions

    private void completeOwnerMutation(MutationRequest request, @Nullable OwnerBotDto body,
                                       @Nullable MyBotsRepository.Failure failure,
                                       boolean resetProfileDraft) {
        mainExecutor.execute(() -> sessions.runIfCurrent(request.stamp, () -> {
            List<MyBotsRepository.Cancellable> lateCancel = new ArrayList<>();
            boolean changed = false;
            synchronized (lock) {
                if (!isCurrentMutation(request)) {
                    addLateMutationHandle(request, lateCancel);
                } else {
                    clearSecret(finishMutationLocked(request));
                    OwnerBotDto verified = body == null ? null : body.verifiedCopy();
                    MyBotsRepository.Failure effective = failure;
                    if (effective == null && (verified == null
                            || !Objects.equals(verified.getId(), request.botId))) {
                        effective = MyBotsRepository.Failure.unknown(true);
                    }
                    if (effective == null) {
                        confirmed = verified;
                        upsertListLocked(verified);
                        if (resetProfileDraft) {
                            profileDraft = new ProfileDraft(verified.getDisplayName(),
                                    verified.getDescription(), verified.getEnabled());
                        }
                        initializeDraftsLocked();
                        detailError = null;
                        deliveryError = null;
                        reconcileUncertainLocked(request.botId);
                        addIfPresent(lateCancel, invalidateListGetLocked());
                        detailGeneration++;
                        deliveryGeneration++;
                        metadataRevision++;
                        metadataChangedBotId = request.botId;
                    } else {
                        mutationError = effective;
                        markMutationFailureLocked(request, effective);
                    }
                    version++;
                    changed = true;
                }
            }
            for (MyBotsRepository.Cancellable handle : lateCancel) cancel(handle);
            if (changed) publishSnapshot();
        }));
    }

    private void completeCommandsMutation(MutationRequest request,
                                          @Nullable CommandsDto body,
                                          @Nullable MyBotsRepository.Failure failure) {
        mainExecutor.execute(() -> sessions.runIfCurrent(request.stamp, () -> {
            List<MyBotsRepository.Cancellable> lateCancel = new ArrayList<>();
            boolean changed = false;
            synchronized (lock) {
                if (!isCurrentMutation(request)) {
                    addLateMutationHandle(request, lateCancel);
                } else {
                    clearSecret(finishMutationLocked(request));
                    CommandsDto verified = body == null ? null : body.verifiedCopy();
                    MyBotsRepository.Failure effective = failure;
                    OwnerBotDto old = confirmed;
                    if (effective == null && (verified == null || old == null
                            || !Objects.equals(old.getId(), request.botId))) {
                        effective = MyBotsRepository.Failure.unknown(true);
                    }
                    if (effective == null) {
                        OwnerBotDto updated = new OwnerBotDto(old.getId(), old.getUsername(),
                                old.getDisplayName(), old.getDescription(), old.getEnabled(),
                                verified.getCommands(), verified.getMetadataVersion(),
                                old.getCredentialActive(), old.getCredentialGeneration(),
                                old.getCreatedAt(), old.getDelivery(),
                                old.getAdminDisabled(), old.getAdminDisabledReason());
                        confirmed = updated;
                        upsertListLocked(updated);
                        commandsDraft = rowsFrom(updated.getUsername(), updated.getCommands());
                        commandErrors = null;
                        detailError = null;
                        reconcileUncertainLocked(request.botId);
                        addIfPresent(lateCancel, invalidateListGetLocked());
                        detailGeneration++;
                        deliveryGeneration++;
                        metadataRevision++;
                        metadataChangedBotId = request.botId;
                    } else {
                        mutationError = effective;
                        markMutationFailureLocked(request, effective);
                    }
                    version++;
                    changed = true;
                }
            }
            for (MyBotsRepository.Cancellable handle : lateCancel) cancel(handle);
            if (changed) publishSnapshot();
        }));
    }

    private void completeDeliveryMutation(MutationRequest request,
                                          @Nullable DeliveryDto body,
                                          @Nullable MyBotsRepository.Failure failure) {
        mainExecutor.execute(() -> sessions.runIfCurrent(request.stamp, () -> {
            List<MyBotsRepository.Cancellable> lateCancel = new ArrayList<>();
            boolean changed = false;
            synchronized (lock) {
                if (!isCurrentMutation(request)) {
                    addLateMutationHandle(request, lateCancel);
                } else {
                    clearSecret(finishMutationLocked(request));
                    DeliveryDto verified = body == null ? null : body.verifiedCopy();
                    MyBotsRepository.Failure effective = failure;
                    OwnerBotDto old = confirmed;
                    if (effective == null && (verified == null || old == null
                            || !Objects.equals(old.getId(), request.botId))) {
                        effective = MyBotsRepository.Failure.unknown(true);
                    }
                    if (effective == null) {
                        OwnerBotDto updated = new OwnerBotDto(old.getId(), old.getUsername(),
                                old.getDisplayName(), old.getDescription(), old.getEnabled(),
                                old.getCommands(), old.getMetadataVersion(),
                                old.getCredentialActive(), old.getCredentialGeneration(),
                                old.getCreatedAt(), verified,
                                old.getAdminDisabled(), old.getAdminDisabledReason());
                        confirmed = updated;
                        upsertListLocked(updated);
                        deliveryDraft = deliveryDraftFrom(verified);
                        detailError = null;
                        deliveryError = null;
                        loadingDelivery = false;
                        reconcileUncertainLocked(request.botId);
                        addIfPresent(lateCancel, invalidateListGetLocked());
                        detailGeneration++;
                        deliveryGeneration++;
                        metadataRevision++;
                        metadataChangedBotId = request.botId;
                    } else {
                        mutationError = effective;
                        markMutationFailureLocked(request, effective);
                    }
                    version++;
                    changed = true;
                }
            }
            for (MyBotsRepository.Cancellable handle : lateCancel) cancel(handle);
            if (changed) publishSnapshot();
        }));
    }

    private void completeCreateMutation(MutationRequest request,
                                        @Nullable FreshBotCredentialDto credential,
                                        @Nullable MyBotsRepository.Failure failure) {
        mainExecutor.execute(() -> {
            boolean[] ran = {false};
            ran[0] = sessions.runIfCurrent(request.stamp, () -> {
            List<MyBotsRepository.Cancellable> lateCancel = new ArrayList<>();
            boolean changed = false;
            FreshBotCredentialDto toDeliver = null;
            FreshCredentialListener listener = null;
            String deliveredBotId = null;
            String deliveredOperationId = null;
            synchronized (lock) {
                if (!isCurrentMutation(request)) {
                    addLateMutationHandle(request, lateCancel);
                    if (credential != null) credential.takeToken();
                } else {
                    clearSecret(finishMutationLocked(request));
                    OwnerBotDto bot = null;
                    MyBotsRepository.Failure effective = failure;
                    if (effective == null) {
                        if (credential == null || !credential.isValid()) {
                            if (credential != null) credential.takeToken();
                            effective = MyBotsRepository.Failure.unknown(true);
                        } else {
                            bot = credential.getBot().verifiedCopy();
                            if (bot == null) {
                                credential.takeToken();
                                effective = MyBotsRepository.Failure.unknown(true);
                            }
                        }
                    } else if (credential != null) {
                        credential.takeToken();
                    }
                    if (effective == null) {
                        prependOrReplaceListLocked(bot);
                        createUncertain = false;
                        createOperationId = null;
                        createUsername = null;
                        createDisplayName = null;
                        createDescription = null;
                        if (uncertainBotId == null || uncertainBotId.equals(bot.getId())) {
                            mutationUncertain = false;
                            uncertainBotId = null;
                            uncertainOperationId = null;
                        }
                        addIfPresent(lateCancel, invalidateListGetLocked());
                        metadataRevision++;
                        metadataChangedBotId = bot.getId();
                        if (foreground && credentialListener != null) {
                            listener = credentialListener;
                            toDeliver = credential;
                            deliveredBotId = bot.getId();
                            deliveredOperationId = request.operationId;
                        } else if (credential != null) {
                            credential.takeToken();
                        }
                    } else {
                        mutationError = effective;
                        markMutationFailureLocked(request, effective);
                    }
                    version++;
                    changed = true;
                }
            }
            for (MyBotsRepository.Cancellable handle : lateCancel) cancel(handle);
            if (toDeliver != null) {
                deliverFreshCredential(deliveredBotId, deliveredOperationId, toDeliver, listener);
            }
            if (changed) publishSnapshot();
            });
            if (!ran[0] && credential != null) credential.takeToken();
        });
    }

    private void completeRotateMutation(MutationRequest request,
                                        @Nullable FreshBotCredentialDto credential,
                                        @Nullable MyBotsRepository.Failure failure) {
        mainExecutor.execute(() -> {
            boolean[] ran = {false};
            ran[0] = sessions.runIfCurrent(request.stamp, () -> {
            List<MyBotsRepository.Cancellable> lateCancel = new ArrayList<>();
            boolean changed = false;
            FreshBotCredentialDto toDeliver = null;
            FreshCredentialListener listener = null;
            String deliveredBotId = null;
            String deliveredOperationId = null;
            synchronized (lock) {
                if (!isCurrentMutation(request)) {
                    addLateMutationHandle(request, lateCancel);
                    if (credential != null) credential.takeToken();
                } else {
                    clearSecret(finishMutationLocked(request));
                    OwnerBotDto bot = null;
                    MyBotsRepository.Failure effective = failure;
                    if (effective == null) {
                        if (credential == null || !credential.isValid()) {
                            if (credential != null) credential.takeToken();
                            effective = MyBotsRepository.Failure.unknown(true);
                        } else {
                            bot = credential.getBot().verifiedCopy();
                            if (bot == null || !Objects.equals(bot.getId(), request.botId)) {
                                if (credential != null) credential.takeToken();
                                effective = MyBotsRepository.Failure.unknown(true);
                            }
                        }
                    } else if (credential != null) {
                        credential.takeToken();
                    }
                    if (effective == null) {
                        confirmed = bot;
                        upsertListLocked(bot);
                        initializeDraftsLocked();
                        detailError = null;
                        deliveryError = null;
                        reconcileUncertainLocked(request.botId);
                        addIfPresent(lateCancel, invalidateListGetLocked());
                        detailGeneration++;
                        deliveryGeneration++;
                        metadataRevision++;
                        metadataChangedBotId = request.botId;
                        if (foreground && credentialListener != null) {
                            listener = credentialListener;
                            toDeliver = credential;
                            deliveredBotId = bot.getId();
                            deliveredOperationId = request.operationId;
                        } else {
                            credential.takeToken();
                        }
                    } else {
                        mutationError = effective;
                        markMutationFailureLocked(request, effective);
                    }
                    version++;
                    changed = true;
                }
            }
            for (MyBotsRepository.Cancellable handle : lateCancel) cancel(handle);
            if (toDeliver != null) {
                deliverFreshCredential(deliveredBotId, deliveredOperationId, toDeliver, listener);
            }
            if (changed) publishSnapshot();
            });
            if (!ran[0] && credential != null) credential.takeToken();
        });
    }

    private void completeDeleteMutation(MutationRequest request,
                                        @Nullable MyBotsRepository.Failure failure) {
        mainExecutor.execute(() -> sessions.runIfCurrent(request.stamp, () -> {
            List<MyBotsRepository.Cancellable> lateCancel = new ArrayList<>();
            boolean changed = false;
            synchronized (lock) {
                if (!isCurrentMutation(request)) {
                    addLateMutationHandle(request, lateCancel);
                } else {
                    clearSecret(finishMutationLocked(request));
                    if (failure == null) {
                        removeFromListLocked(request.botId);
                        if (Objects.equals(selectedBotId, request.botId)) {
                            selectedBotId = null;
                            confirmed = null;
                            profileDraft = null;
                            commandsDraft = null;
                            commandErrors = null;
                            deliveryDraft = null;
                            detailError = null;
                            loadingDetail = false;
                            loadingDelivery = false;
                            deliveryError = null;
                        }
                        if (uncertainBotId == null || uncertainBotId.equals(request.botId)) {
                            mutationUncertain = false;
                            uncertainBotId = null;
                            uncertainOperationId = null;
                        }
                        addIfPresent(lateCancel, invalidateListGetLocked());
                        detailGeneration++;
                        deliveryGeneration++;
                        metadataRevision++;
                        metadataChangedBotId = request.botId;
                    } else {
                        mutationError = failure;
                        markMutationFailureLocked(request, failure);
                    }
                    version++;
                    changed = true;
                }
            }
            for (MyBotsRepository.Cancellable handle : lateCancel) cancel(handle);
            if (changed) publishSnapshot();
        }));
    }

    // -------------------------------------------------------- delivery read

    public boolean refreshDelivery() {
        List<MyBotsRepository.Cancellable> cancel = new ArrayList<>();
        Request request;
        String botId;
        synchronized (lock) {
            if (cleared || !stamp.active() || selectedBotId == null || confirmed == null
                    || pendingMutation != null) return false;
            botId = selectedBotId;
            addIfPresent(cancel, detachDeliveryLocked());
            deliveryGeneration++;
            loadingDelivery = true;
            deliveryError = null;
            request = new Request(++sequence, deliveryGeneration, stamp, botId);
            deliveryRequest = request;
            version++;
        }
        for (MyBotsRepository.Cancellable handle : cancel) cancel(handle);
        publishSnapshot();
        startDelivery(request);
        return true;
    }

    private void startDelivery(Request request) {
        synchronized (lock) { if (!isCurrentDelivery(request)) return; }
        MyBotsRepository.Callback<DeliveryDto> callback = new MyBotsRepository.Callback<>() {
            @Override public void onSuccess(DeliveryDto value) {
                completeDelivery(request, value, null);
            }
            @Override public void onFailure(MyBotsRepository.Failure failure) {
                completeDelivery(request, null, failure == null
                        ? MyBotsRepository.Failure.unknown(false) : failure);
            }
        };
        MyBotsRepository.Cancellable handle;
        try {
            handle = repository.getDelivery(request.botId, callback);
        } catch (RuntimeException failure) {
            completeDelivery(request, null, MyBotsRepository.Failure.unknown(false));
            return;
        }
        boolean obsolete;
        synchronized (lock) {
            if (isCurrentDelivery(request)) {
                request.handle = handle;
                obsolete = false;
            } else {
                obsolete = !request.completed;
            }
        }
        if (obsolete) cancel(handle);
    }

    private void completeDelivery(Request request, @Nullable DeliveryDto body,
                                  @Nullable MyBotsRepository.Failure failure) {
        mainExecutor.execute(() -> sessions.runIfCurrent(request.stamp, () -> {
            List<MyBotsRepository.Cancellable> lateCancel = new ArrayList<>();
            boolean changed = false;
            synchronized (lock) {
                if (!isCurrentDelivery(request)) {
                    if (!request.completed && request.handle != null) {
                        lateCancel.add(request.handle);
                        request.handle = null;
                    }
                } else {
                    request.completed = true;
                    deliveryRequest = null;
                    request.handle = null;
                    loadingDelivery = false;
                    DeliveryDto verified = body == null ? null : body.verifiedCopy();
                    MyBotsRepository.Failure effective = failure;
                    OwnerBotDto old = confirmed;
                    if (effective == null && (verified == null || old == null
                            || !Objects.equals(old.getId(), request.botId))) {
                        effective = MyBotsRepository.Failure.unknown(false);
                    }
                    if (effective == null) {
                        OwnerBotDto updated = new OwnerBotDto(old.getId(), old.getUsername(),
                                old.getDisplayName(), old.getDescription(), old.getEnabled(),
                                old.getCommands(), old.getMetadataVersion(),
                                old.getCredentialActive(), old.getCredentialGeneration(),
                                old.getCreatedAt(), verified,
                                old.getAdminDisabled(), old.getAdminDisabledReason());
                        confirmed = updated;
                        upsertListLocked(updated);
                        deliveryError = null;
                    } else {
                        deliveryError = effective;
                    }
                    version++;
                    changed = true;
                }
            }
            for (MyBotsRepository.Cancellable handle : lateCancel) cancel(handle);
            if (changed) publishSnapshot();
        }));
    }

    /**
     * Sends a signed ping probe to the bot's configured webhook without
     * mutating delivery state, pending updates, or mutation reconciliation flags.
     */
    public MyBotsRepository.Cancellable testWebhook(
            @NonNull MyBotsRepository.Callback<OwnerBotDtos.WebhookTestResultDto> callback) {
        Objects.requireNonNull(callback, "callback");
        SessionStamp expected;
        String botId;
        synchronized (lock) {
            if (cleared || !stamp.active() || selectedBotId == null || confirmed == null) {
                callback.onFailure(MyBotsRepository.Failure.unknown(false));
                return () -> { };
            }
            expected = stamp;
            botId = selectedBotId;
        }
        return repository.testWebhook(botId, new MyBotsRepository.Callback<>() {
            @Override public void onSuccess(@NonNull OwnerBotDtos.WebhookTestResultDto value) {
                mainExecutor.execute(() -> sessions.runIfCurrent(expected, () -> {
                    synchronized (lock) {
                        if (cleared || !Objects.equals(selectedBotId, botId)) return;
                    }
                    callback.onSuccess(value);
                }));
            }

            @Override public void onFailure(@NonNull MyBotsRepository.Failure failure) {
                mainExecutor.execute(() -> sessions.runIfCurrent(expected, () -> {
                    synchronized (lock) {
                        if (cleared || !Objects.equals(selectedBotId, botId)) return;
                    }
                    callback.onFailure(failure);
                }));
            }
        });
    }

    // --------------------------------------------------------- scope helpers

    private MutationStart beginMutationLocked(Mutation mutation, @Nullable String botId,
                                              @Nullable String operationId,
                                              @Nullable String createUserName,
                                              @Nullable String createDisplayNameValue,
                                              @Nullable String createDescriptionValue) {
        MyBotsRepository.Cancellable oldDetail = detachDetailLocked();
        MyBotsRepository.Cancellable oldDelivery = detachDeliveryLocked();
        detailGeneration++;
        deliveryGeneration++;
        mutationGeneration++;
        MutationRequest request = new MutationRequest(++sequence, mutationGeneration, stamp,
                botId, mutation);
        request.operationId = operationId;
        mutationRequest = request;
        pendingMutation = mutation;
        pendingBotId = botId;
        mutationError = null;
        if (mutation == Mutation.CREATE) {
            createUncertain = false;
            createOperationId = operationId;
            createUsername = createUserName;
            createDisplayName = createDisplayNameValue;
            createDescription = createDescriptionValue;
        }
        version++;
        return new MutationStart(request, oldDetail, oldDelivery);
    }

    private boolean isCurrentList(Request request) {
        return !cleared && listRequest == request && !request.completed
                && request.generation == listGeneration
                && request.queryGeneration == listQueryGeneration
                && stamp.equals(request.stamp);
    }

    private boolean isCurrentDetail(Request request) {
        return !cleared && detailRequest == request && !request.completed
                && request.generation == detailGeneration && stamp.equals(request.stamp)
                && Objects.equals(selectedBotId, request.botId);
    }

    private boolean isCurrentDelivery(Request request) {
        return !cleared && deliveryRequest == request && !request.completed
                && request.generation == deliveryGeneration && stamp.equals(request.stamp)
                && Objects.equals(selectedBotId, request.botId);
    }

    private boolean isCurrentMutation(MutationRequest request) {
        return !cleared && mutationRequest == request && !request.completed
                && request.generation == mutationGeneration && stamp.equals(request.stamp)
                && pendingMutation == request.mutation
                && (request.botId == null || Objects.equals(selectedBotId, request.botId));
    }

    private boolean canMutateSelectedLocked() {
        if (cleared || !stamp.active() || pendingMutation != null || mutationRequest != null) {
            return false;
        }
        if (selectedBotId == null || confirmed == null
                || !Objects.equals(selectedBotId, confirmed.getId())) return false;
        if (mutationUncertain && Objects.equals(uncertainBotId, selectedBotId)) return false;
        return true;
    }

    private boolean canCreateLocked() {
        return !cleared && stamp.active() && pendingMutation == null
                && mutationRequest == null && !createUncertain;
    }

    private WebhookRequest finishMutationLocked(MutationRequest request) {
        request.completed = true;
        mutationRequest = null;
        pendingMutation = null;
        pendingBotId = null;
        request.handle = null;
        WebhookRequest secret = request.webhookRequest;
        request.webhookRequest = null;
        return secret;
    }

    private void markMutationFailureLocked(MutationRequest request,
                                           MyBotsRepository.Failure failure) {
        boolean reconcile = failure.isUncertain() || failure.requiresReconcile();
        if (reconcile) {
            mutationUncertain = true;
            uncertainBotId = failure.getBotId() != null ? failure.getBotId() : request.botId;
            uncertainOperationId = request.operationId;
            if (request.mutation == Mutation.CREATE) createUncertain = true;
        } else if (request.mutation == Mutation.CREATE) {
            createUncertain = false;
            createOperationId = null;
            createUsername = null;
            createDisplayName = null;
            createDescription = null;
        }
    }

    private void reconcileUncertainLocked(@Nullable String botId) {
        if (botId != null && Objects.equals(uncertainBotId, botId)) {
            mutationUncertain = false;
            uncertainBotId = null;
            uncertainOperationId = null;
        }
    }

    private void reconcileCreateFromListLocked() {
        if (!createUncertain || createUsername == null) return;
        OwnerBotDto found = null;
        for (OwnerBotDto bot : bots) {
            if (bot != null && createUsername.equals(bot.getUsername())) {
                found = bot;
                break;
            }
        }
        if (found == null) return;
        createUncertain = false;
        createOperationId = null;
        createUsername = null;
        createDisplayName = null;
        createDescription = null;
        if (uncertainBotId == null || Objects.equals(uncertainBotId, found.getId())) {
            mutationUncertain = false;
            uncertainBotId = null;
            uncertainOperationId = null;
        }
    }

    private void initializeDraftsLocked() {
        if (confirmed == null) return;
        if (profileDraft == null) {
            profileDraft = new ProfileDraft(confirmed.getDisplayName(),
                    confirmed.getDescription(), confirmed.getEnabled());
        }
        if (commandsDraft == null) {
            commandsDraft = rowsFrom(confirmed.getUsername(), confirmed.getCommands());
        }
        if (deliveryDraft == null) {
            deliveryDraft = deliveryDraftFrom(confirmed.getDelivery());
        }
    }

    private void upsertListLocked(OwnerBotDto bot) {
        if (bot == null || bot.getId() == null) return;
        List<OwnerBotDto> updated = new ArrayList<>(bots.size() + 1);
        boolean replaced = false;
        for (OwnerBotDto existing : bots) {
            if (existing != null && Objects.equals(existing.getId(), bot.getId())) {
                updated.add(bot);
                replaced = true;
            } else if (existing != null) {
                updated.add(existing);
            }
        }
        if (!replaced) updated.add(bot);
        bots = Collections.unmodifiableList(updated);
    }

    private void prependOrReplaceListLocked(OwnerBotDto bot) {
        if (bot == null || bot.getId() == null) return;
        List<OwnerBotDto> updated = new ArrayList<>(bots.size() + 1);
        updated.add(bot);
        for (OwnerBotDto existing : bots) {
            if (existing != null && !Objects.equals(existing.getId(), bot.getId())) {
                updated.add(existing);
            }
        }
        bots = Collections.unmodifiableList(updated);
    }

    private void removeFromListLocked(@Nullable String botId) {
        if (botId == null) return;
        List<OwnerBotDto> updated = new ArrayList<>(bots.size());
        for (OwnerBotDto existing : bots) {
            if (existing != null && !botId.equals(existing.getId())) updated.add(existing);
        }
        bots = Collections.unmodifiableList(updated);
    }

    private MyBotsRepository.Cancellable invalidateListGetLocked() {
        MyBotsRepository.Cancellable old = detachListLocked();
        listGeneration++;
        listQueryGeneration++;
        loadingList = false;
        loadingMore = false;
        return old;
    }

    private void addLateMutationHandle(MutationRequest request,
                                       List<MyBotsRepository.Cancellable> cancel) {
        if (!request.completed && request.handle != null) {
            cancel.add(request.handle);
            request.handle = null;
        }
    }

    private void collectAndDetachAllLocked(List<MyBotsRepository.Cancellable> cancel) {
        addIfPresent(cancel, detachListLocked());
        addIfPresent(cancel, detachDetailLocked());
        addIfPresent(cancel, detachDeliveryLocked());
        addIfPresent(cancel, detachMutationLocked());
    }

    private MyBotsRepository.Cancellable detachListLocked() {
        Request old = listRequest;
        listRequest = null;
        return takeHandle(old);
    }

    private MyBotsRepository.Cancellable detachDetailLocked() {
        Request old = detailRequest;
        detailRequest = null;
        return takeHandle(old);
    }

    private MyBotsRepository.Cancellable detachDeliveryLocked() {
        Request old = deliveryRequest;
        deliveryRequest = null;
        return takeHandle(old);
    }

    private MyBotsRepository.Cancellable detachMutationLocked() {
        MutationRequest old = mutationRequest;
        mutationRequest = null;
        if (old == null) return null;
        old.completed = true;
        WebhookRequest secret = old.webhookRequest;
        old.webhookRequest = null;
        clearSecret(secret);
        MyBotsRepository.Cancellable handle = old.handle;
        old.handle = null;
        return handle;
    }

    private static MyBotsRepository.Cancellable takeHandle(@Nullable Request request) {
        if (request == null) return null;
        MyBotsRepository.Cancellable handle = request.handle;
        request.handle = null;
        request.completed = true;
        return handle;
    }

    private void clearScopesLocked() {
        bots = List.of();
        nextCursor = null;
        loadingList = false;
        loadingMore = false;
        listError = null;
        selectedBotId = null;
        confirmed = null;
        loadingDetail = false;
        detailError = null;
        loadingDelivery = false;
        deliveryError = null;
        profileDraft = null;
        commandsDraft = null;
        commandErrors = null;
        deliveryDraft = null;
        pendingMutation = null;
        pendingBotId = null;
        mutationError = null;
        mutationUncertain = false;
        uncertainBotId = null;
        uncertainOperationId = null;
        createUncertain = false;
        createOperationId = null;
        createUsername = null;
        createDisplayName = null;
        createDescription = null;
        credentialListener = null;
        listGeneration++;
        listQueryGeneration++;
        detailGeneration++;
        deliveryGeneration++;
        mutationGeneration++;
    }

    private void cancelStartGetHandles(MutationStart start) {
        if (start == null) return;
        cancel(start.oldDetail);
        cancel(start.oldDelivery);
    }

    private static void addIfPresent(List<MyBotsRepository.Cancellable> list,
                                     @Nullable MyBotsRepository.Cancellable handle) {
        if (handle != null) list.add(handle);
    }

    private static void cancel(@Nullable MyBotsRepository.Cancellable handle) {
        if (handle != null) handle.cancel();
    }

    private static void clearSecret(@Nullable WebhookRequest request) {
        if (request != null) request.clearSecret();
    }

    private void deliverFreshCredential(@Nullable String botId, @Nullable String operationId,
                                        @NonNull FreshBotCredentialDto credential,
                                        @Nullable FreshCredentialListener listener) {
        if (listener != null && botId != null && operationId != null) {
            try {
                listener.onFreshCredential(botId, operationId, credential);
            } catch (RuntimeException ignored) {
                // Any unconsumed token is cleared below.
            }
        }
        credential.takeToken();
    }

    private static List<OwnerBotDto> mergePage(List<OwnerBotDto> existing,
                                               List<OwnerBotDto> pageItems) {
        List<OwnerBotDto> merged = new ArrayList<>(existing.size() + pageItems.size());
        List<String> seen = new ArrayList<>();
        for (OwnerBotDto bot : existing) {
            if (bot == null || bot.getId() == null || seen.contains(bot.getId())) continue;
            seen.add(bot.getId());
            merged.add(bot);
        }
        for (OwnerBotDto bot : pageItems) {
            if (bot == null || bot.getId() == null || seen.contains(bot.getId())) continue;
            seen.add(bot.getId());
            merged.add(bot);
        }
        return Collections.unmodifiableList(merged);
    }

    private static List<Row> rowsFrom(@Nullable String username,
                                      @Nullable List<CommandDto> commands) {
        if (commands == null || commands.isEmpty()) return List.of();
        List<Row> rows = new ArrayList<>(commands.size());
        for (CommandDto command : commands) {
            rows.add(BotCommandsEditorRules.fromCommand(username, command));
        }
        return Collections.unmodifiableList(rows);
    }

    private static DeliveryDraft deliveryDraftFrom(@Nullable DeliveryDto delivery) {
        String mode = delivery == null || delivery.getMode() == null
                ? MODE_POLLING : delivery.getMode();
        String url = delivery == null ? null : delivery.getUrl();
        String action = delivery != null && delivery.isSecretConfigured()
                ? SECRET_ACTION_KEEP : SECRET_ACTION_REPLACE;
        return new DeliveryDraft(mode, url, action, false);
    }

    private static boolean isValidWebhookUrl(@Nullable String url) {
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

    private static List<Row> copyRows(@Nullable List<Row> rows) {
        if (rows == null) return null;
        return Collections.unmodifiableList(new ArrayList<>(rows));
    }

    private State snapshot() {
        return new State(stamp.epoch(), stamp.active(), foreground, bots, nextCursor,
                loadingList, loadingMore, listError, selectedBotId, confirmed, loadingDetail,
                detailError, loadingDelivery, deliveryError, profileDraft, commandsDraft,
                commandErrors, deliveryDraft, pendingMutation, pendingBotId, mutationError,
                mutationUncertain, uncertainBotId, uncertainOperationId, createUncertain,
                createOperationId, createUsername, metadataRevision, metadataChangedBotId);
    }

    private void publishSnapshot() {
        final State state;
        final SessionStamp expected;
        final long expectedVersion;
        synchronized (lock) {
            state = snapshot();
            expected = stamp;
            expectedVersion = version;
        }
        mainExecutor.execute(() -> sessions.runIfCurrent(expected, () -> {
            synchronized (lock) {
                if (!cleared && version == expectedVersion && stamp.equals(expected)) {
                    uiState.setValue(state);
                }
            }
        }));
    }

    // ------------------------------------------------------------ internals

    private static class Request {
        final long sequence;
        final long generation;
        final SessionStamp stamp;
        @Nullable final String botId;
        long queryGeneration;
        boolean append;
        @Nullable String cursor;
        MyBotsRepository.Cancellable handle;
        boolean completed;

        Request(long sequence, long generation, SessionStamp stamp, @Nullable String botId) {
            this.sequence = sequence;
            this.generation = generation;
            this.stamp = stamp;
            this.botId = botId;
        }
    }

    private static final class MutationRequest extends Request {
        final Mutation mutation;
        @Nullable String operationId;
        @Nullable WebhookRequest webhookRequest;

        MutationRequest(long sequence, long generation, SessionStamp stamp,
                        @Nullable String botId, Mutation mutation) {
            super(sequence, generation, stamp, botId);
            this.mutation = mutation;
        }
    }

    private static final class MutationStart {
        final MutationRequest request;
        @Nullable final MyBotsRepository.Cancellable oldDetail;
        @Nullable final MyBotsRepository.Cancellable oldDelivery;

        MutationStart(MutationRequest request,
                      @Nullable MyBotsRepository.Cancellable oldDetail,
                      @Nullable MyBotsRepository.Cancellable oldDelivery) {
            this.request = request;
            this.oldDetail = oldDetail;
            this.oldDelivery = oldDelivery;
        }
    }

    /** Uses the app's persisted TokenStore admission boundary without main-thread bootstrap IO. */
    private static final class RefresherSessionSource implements SessionSource {
        private final TokenRefresher refresher;
        private SessionStamp current = new SessionStamp(0L, false);

        RefresherSessionSource(TokenRefresher refresher) { this.refresher = refresher; }

        @Override public MyBotsRepository.Cancellable subscribe(SessionListener listener) {
            var subscription = refresher.sessionSignals().subscribe(signal -> {
                synchronized (this) {
                    current = new SessionStamp(signal.epoch(),
                            signal instanceof TokenRefresher.SessionSignal.AdmissionChanged changed
                                    && changed.admitted());
                    listener.onSession(current);
                }
            });
            return subscription::dispose;
        }

        @Override public synchronized boolean runIfCurrent(SessionStamp expected,
                                                           Runnable action) {
            if (!current.equals(expected)) return false;
            if (expected.active()) return refresher.runIfSessionCurrent(expected.epoch(), action);
            action.run();
            return true;
        }
    }
}
