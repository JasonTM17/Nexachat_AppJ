package com.nexachat.feature.bot.owner.model;


import com.nexachat.feature.bot.owner.dto.FreshBotCredentialDto;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.Arrays;
import java.util.Objects;

/**
 * Single-use fresh-token event held only in RAM and bound to the current owner
 * session, bot and operation. It is never LiveData/SavedState/Bundle/
 * preferences/Room/cache/log/toString: the token lives in an owned char array,
 * {@link #take(Scope)} consumes it exactly once, and background/dismiss/
 * destroy/session changes overwrite the buffer. Lost tokens require an explicit
 * new rotate operation; nothing here can replay a consumed receipt.
 */
public final class FreshTokenEvent {
    /** Non-secret binding checked at consume time. */
    public record Scope(long sessionEpoch, @NonNull String botId,
                        @NonNull String operationId) {
        public Scope {
            Objects.requireNonNull(botId, "botId");
            Objects.requireNonNull(operationId, "operationId");
        }
    }

    private final Object lock = new Object();
    private final Scope scope;
    @Nullable private final Long credentialGeneration;
    @Nullable private char[] token;
    private boolean consumed;
    private boolean cleared;

    /**
     * Takes ownership of {@code ownedToken}; callers must not retain or reuse
     * the array afterward.
     */
    public FreshTokenEvent(@NonNull Scope scope, @Nullable Long credentialGeneration,
                           @Nullable char[] ownedToken) {
        this.scope = Objects.requireNonNull(scope, "scope");
        this.credentialGeneration = credentialGeneration;
        if (ownedToken == null || ownedToken.length == 0) {
            this.token = null;
            this.consumed = true;
            this.cleared = true;
        } else {
            this.token = ownedToken;
        }
    }

    public FreshTokenEvent(@NonNull Scope scope, @Nullable char[] ownedToken) {
        this(scope, null, ownedToken);
    }

    /**
     * Consumes the raw token from a fresh credential DTO into an owned char
     * buffer. Returns null when the credential is invalid, already consumed or
     * empty; the DTO token reference is always cleared.
     */
    @Nullable
    public static FreshTokenEvent fromCredential(@NonNull Scope scope,
                                                 @Nullable FreshBotCredentialDto credential) {
        Objects.requireNonNull(scope, "scope");
        if (credential == null) return null;
        boolean valid = credential.isValid();
        String raw = credential.takeToken();
        if (!valid || raw == null || raw.isEmpty()) return null;
        char[] buffer = raw.toCharArray();
        return new FreshTokenEvent(scope, credential.getCredentialGeneration(), buffer);
    }

    public Scope getScope() { return scope; }

    @Nullable public Long getCredentialGeneration() { return credentialGeneration; }

    public boolean isConsumed() { synchronized (lock) { return consumed; } }

    public boolean isCleared() { synchronized (lock) { return cleared; } }

    /**
     * Consumes the token once when {@code current} matches this event's
     * session/bot/operation scope. A mismatch (or null scope) scrubs the event
     * so a stale screen/session can never consume it later.
     */
    @Nullable
    public char[] take(@Nullable Scope current) {
        synchronized (lock) {
            if (cleared || consumed || token == null) return null;
            if (current == null || !scope.equals(current)) {
                scrubLocked();
                return null;
            }
            char[] value = token;
            token = null;
            consumed = true;
            cleared = true;
            return value;
        }
    }

    @Nullable
    public char[] take(long sessionEpoch, @Nullable String botId,
                       @Nullable String operationId) {
        if (botId == null || operationId == null) {
            synchronized (lock) { scrubLocked(); }
            return null;
        }
        return take(new Scope(sessionEpoch, botId, operationId));
    }

    public void dismiss() { synchronized (lock) { scrubLocked(); } }

    public void onBackground() { synchronized (lock) { scrubLocked(); } }

    public void onDestroy() { synchronized (lock) { scrubLocked(); } }

    public void onSessionChanged() { synchronized (lock) { scrubLocked(); } }

    private void scrubLocked() {
        if (token != null) {
            Arrays.fill(token, '\0');
            token = null;
        }
        consumed = true;
        cleared = true;
    }

    @Override public String toString() {
        synchronized (lock) {
            return "FreshTokenEvent[scope=" + scope + ", token="
                    + (token == null ? "<cleared>" : "<redacted>")
                    + ", consumed=" + consumed + ", cleared=" + cleared + "]";
        }
    }
}
