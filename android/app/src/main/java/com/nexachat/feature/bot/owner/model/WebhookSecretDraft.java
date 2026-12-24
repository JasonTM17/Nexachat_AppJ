package com.nexachat.feature.bot.owner.model;


import com.nexachat.feature.bot.owner.repository.MyBotsRepository;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.DeliveryDto;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.WebhookRequest;

/**
 * Explicitly owned transient webhook-secret draft. The secret stays in a
 * dedicated char array (never a generic stable snapshot/DTO), is copied into a
 * {@link WebhookRequest} only on an explicit save, and is overwritten on
 * background/destroy/session/success/failure. Non-secret URL/mode/drop fields
 * live outside this class (for example in the owner delivery draft) and are
 * never cleared by a failed secret save. REPLACE always requires re-entering
 * the secret after any exit; stored server secrets are never refilled.
 */
public final class WebhookSecretDraft {
    public enum Action {
        KEEP(OwnerBotDtos.SECRET_ACTION_KEEP),
        REPLACE(OwnerBotDtos.SECRET_ACTION_REPLACE),
        CLEAR(OwnerBotDtos.SECRET_ACTION_CLEAR);

        private final String wire;

        Action(String wire) { this.wire = wire; }

        public String wireName() { return wire; }

        @Nullable
        public static Action fromWire(@Nullable String wire) {
            if (wire == null) return null;
            for (Action action : values()) {
                if (action.wire.equals(wire)) return action;
            }
            return null;
        }
    }

    private final Object lock = new Object();
    private boolean secretConfigured;
    private Action action;
    @Nullable private char[] secret;
    private boolean saving;
    private long saveSequence;
    private long activeSave;
    @Nullable private MyBotsRepository.Cancellable call;
    @Nullable private WebhookRequest pendingRequest;
    @Nullable private MyBotsRepository.Callback<DeliveryDto> callbackRef;
    @Nullable private MyBotsRepository.Failure lastFailure;

    public WebhookSecretDraft(boolean secretConfigured) {
        this.secretConfigured = secretConfigured;
        this.action = secretConfigured ? Action.KEEP : Action.REPLACE;
    }

    public static WebhookSecretDraft forDelivery(@Nullable DeliveryDto delivery) {
        return new WebhookSecretDraft(delivery != null && delivery.isSecretConfigured());
    }

    public synchronized Action getAction() { return action; }

    public synchronized boolean isSecretConfigured() { return secretConfigured; }

    public synchronized boolean hasSecret() { return secret != null && secret.length > 0; }

    public synchronized int secretLength() { return secret == null ? 0 : secret.length; }

    public synchronized boolean isSaving() { return saving; }

    @Nullable public synchronized MyBotsRepository.Failure getLastFailure() {
        return lastFailure;
    }

    /** KEEP is only valid when a server secret is already confirmed configured. */
    public synchronized boolean chooseKeep() {
        if (saving || !secretConfigured) return false;
        action = Action.KEEP;
        scrubSecretLocked();
        return true;
    }

    /** REPLACE always clears any previous buffer and requires fresh secret input. */
    public synchronized boolean chooseReplace() {
        if (saving) return false;
        action = Action.REPLACE;
        scrubSecretLocked();
        return true;
    }

    /** CLEAR only applies to an existing confirmed secret. */
    public synchronized boolean chooseClear() {
        if (saving || !secretConfigured) return false;
        action = Action.CLEAR;
        scrubSecretLocked();
        return true;
    }

    /**
     * Copies a valid secret into the owned char buffer when REPLACE is selected.
     * The caller's immutable CharSequence is outside this class's erasure claim.
     */
    public synchronized boolean setSecret(@Nullable CharSequence value) {
        if (saving || action != Action.REPLACE || value == null) return false;
        scrubSecretLocked();
        int length = value.length();
        if (length < 1 || length > OwnerBotDtos.MAX_WEBHOOK_SECRET_LENGTH) return false;
        char[] copy = new char[length];
        for (int i = 0; i < length; i++) {
            char c = value.charAt(i);
            if (!isSecretChar(c)) {
                Arrays.fill(copy, '\0');
                return false;
            }
            copy[i] = c;
        }
        secret = copy;
        return true;
    }

    /**
     * Explicit save build. Validates URL/action/secret, creates the wire request
     * with at most one secret copy, scrubs the draft buffer and retains the
     * request reference solely so lifecycle/failure cleanup can clear it.
     */
    @Nullable
    public synchronized WebhookRequest buildRequest(@Nullable String url,
                                                    boolean dropPendingUpdates) {
        if (saving) return null;
        return buildRequestLocked(url, dropPendingUpdates);
    }

    /**
     * Starts one explicit save through the repository. Invalid local input
     * returns false without a request. Late callbacks after cancellation or
     * lifecycle cleanup are suppressed. Non-secret draft fields are untouched;
     * success/failure always clear the secret buffer and request reference.
     */
    public boolean save(@NonNull MyBotsRepository repository, @NonNull String botId,
                        @Nullable String url, boolean dropPendingUpdates,
                        @NonNull MyBotsRepository.Callback<DeliveryDto> callback) {
        Objects.requireNonNull(repository, "repository");
        Objects.requireNonNull(botId, "botId");
        Objects.requireNonNull(callback, "callback");
        final long saveId;
        final WebhookRequest request;
        synchronized (lock) {
            if (saving) return false;
            request = buildRequestLocked(url, dropPendingUpdates);
            if (request == null) return false;
            saveId = ++saveSequence;
            activeSave = saveId;
            saving = true;
            callbackRef = callback;
        }
        AtomicBoolean finished = new AtomicBoolean();
        MyBotsRepository.Callback<DeliveryDto> wrapper = new MyBotsRepository.Callback<>() {
            @Override public void onSuccess(@NonNull DeliveryDto value) {
                completeSaveSuccess(saveId, value, finished);
            }
            @Override public void onFailure(@NonNull MyBotsRepository.Failure failure) {
                completeSaveFailure(saveId, failure, finished);
            }
        };
        MyBotsRepository.Cancellable handle;
        try {
            handle = repository.putWebhook(botId, request, wrapper);
        } catch (RuntimeException failure) {
            completeSaveFailure(saveId, MyBotsRepository.Failure.unknown(true), finished);
            return true;
        }
        boolean cancelHandle = false;
        synchronized (lock) {
            if (saving && activeSave == saveId) {
                call = handle;
            } else if (!finished.get()) {
                cancelHandle = true;
            }
        }
        if (cancelHandle) handle.cancel();
        return true;
    }

    /** Direct-build success cleanup after the caller's save completed. */
    public void onSaveSucceeded(boolean confirmedSecretConfigured) {
        MyBotsRepository.Cancellable toCancel;
        synchronized (lock) {
            toCancel = call;
            call = null;
            saving = false;
            activeSave = 0;
            callbackRef = null;
            clearPendingRequestLocked();
            scrubSecretLocked();
            secretConfigured = confirmedSecretConfigured;
            action = confirmedSecretConfigured ? Action.KEEP : Action.REPLACE;
            lastFailure = null;
        }
        if (toCancel != null) toCancel.cancel();
    }

    /** Direct-build failure cleanup; preserves non-secret fields, REPLACE needs re-entry. */
    public void onSaveFailed() { onSaveFailed(null); }

    public void onSaveFailed(@Nullable MyBotsRepository.Failure failure) {
        MyBotsRepository.Cancellable toCancel;
        synchronized (lock) {
            toCancel = call;
            call = null;
            saving = false;
            activeSave = 0;
            callbackRef = null;
            clearPendingRequestLocked();
            scrubSecretLocked();
            lastFailure = failure;
        }
        if (toCancel != null) toCancel.cancel();
    }

    public void onBackground() { cleanup(false); }

    public void onDestroy() { cleanup(false); }

    public void onSessionChanged() { cleanup(true); }

    private void cleanup(boolean session) {
        MyBotsRepository.Cancellable toCancel;
        synchronized (lock) {
            toCancel = call;
            call = null;
            saving = false;
            activeSave = 0;
            callbackRef = null;
            clearPendingRequestLocked();
            scrubSecretLocked();
            if (session) {
                secretConfigured = false;
                action = Action.REPLACE;
                lastFailure = null;
            }
        }
        if (toCancel != null) toCancel.cancel();
    }

    private void completeSaveSuccess(long saveId, @Nullable DeliveryDto value,
                                     AtomicBoolean finished) {
        DeliveryDto verified = value == null ? null : value.verifiedCopy();
        MyBotsRepository.Callback<DeliveryDto> callback;
        MyBotsRepository.Failure failure = null;
        synchronized (lock) {
            if (!saving || activeSave != saveId) return;
            finished.set(true);
            callback = callbackRef;
            callbackRef = null;
            saving = false;
            activeSave = 0;
            call = null;
            clearPendingRequestLocked();
            scrubSecretLocked();
            if (verified == null) {
                failure = MyBotsRepository.Failure.unknown(true);
                lastFailure = failure;
            } else {
                secretConfigured = verified.isSecretConfigured();
                action = secretConfigured ? Action.KEEP : Action.REPLACE;
                lastFailure = null;
            }
        }
        if (callback == null) return;
        if (failure != null) callback.onFailure(failure);
        else callback.onSuccess(verified);
    }

    private void completeSaveFailure(long saveId, @Nullable MyBotsRepository.Failure failure,
                                     AtomicBoolean finished) {
        MyBotsRepository.Failure effective = failure == null
                ? MyBotsRepository.Failure.unknown(true) : failure;
        MyBotsRepository.Callback<DeliveryDto> callback;
        synchronized (lock) {
            if (!saving || activeSave != saveId) return;
            finished.set(true);
            callback = callbackRef;
            callbackRef = null;
            saving = false;
            activeSave = 0;
            call = null;
            clearPendingRequestLocked();
            scrubSecretLocked();
            lastFailure = effective;
            // action stays as chosen; REPLACE now has an empty buffer and requires re-entry.
        }
        if (callback != null) callback.onFailure(effective);
    }

    @Nullable
    private WebhookRequest buildRequestLocked(@Nullable String url, boolean dropPendingUpdates) {
        if (saving) return null;
        if (!isValidHttpsUrl(url)) return null;
        WebhookRequest request;
        switch (action) {
            case KEEP:
                if (!secretConfigured) return null;
                request = new WebhookRequest(url, OwnerBotDtos.SECRET_ACTION_KEEP, null,
                        dropPendingUpdates);
                break;
            case CLEAR:
                if (!secretConfigured) return null;
                request = new WebhookRequest(url, OwnerBotDtos.SECRET_ACTION_CLEAR, null,
                        dropPendingUpdates);
                break;
            case REPLACE:
                if (secret == null || secret.length < 1 || !validSecretArray(secret)) return null;
                request = new WebhookRequest(url, OwnerBotDtos.SECRET_ACTION_REPLACE,
                        new String(secret), dropPendingUpdates);
                break;
            default:
                return null;
        }
        WebhookRequest previous = pendingRequest;
        pendingRequest = request;
        if (previous != null) previous.clearSecret();
        // Secret now lives only in the request copy; overwrite the owned array.
        scrubSecretLocked();
        return request;
    }

    private void clearPendingRequestLocked() {
        WebhookRequest request = pendingRequest;
        pendingRequest = null;
        if (request != null) request.clearSecret();
    }

    private void scrubSecretLocked() {
        if (secret != null) {
            Arrays.fill(secret, '\0');
            secret = null;
        }
    }

    private static boolean isSecretChar(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                || (c >= '0' && c <= '9') || c == '_' || c == '-';
    }

    private static boolean validSecretArray(char[] value) {
        if (value.length < 1 || value.length > OwnerBotDtos.MAX_WEBHOOK_SECRET_LENGTH) {
            return false;
        }
        for (char c : value) {
            if (!isSecretChar(c)) return false;
        }
        return true;
    }

    private static boolean isValidHttpsUrl(@Nullable String url) {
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

    @Override public synchronized String toString() {
        return "WebhookSecretDraft[action=" + action
                + ", secretConfigured=" + secretConfigured
                + ", secret=" + (secret == null ? "<cleared>" : "<redacted>")
                + ", saving=" + saving + "]";
    }
}
