package com.nexachat.feature.bot.owner.support;


import com.nexachat.feature.bot.owner.repository.MyBotsRepository;
import com.nexachat.feature.bot.owner.model.WebhookSecretDraft;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.WebhookRequest;
import java.util.Objects;

/**
 * Explicit safety guard for the native webhook-secret editor. The guard binds
 * the real secret field/container to the current scoped transient
 * {@link WebhookSecretDraft}, acquires an owned {@link TokenWindowGuard} secure
 * lease before the field is configured or secret text is bound, disables
 * saved-state/freezing/parent restoration and autofill/suggestions/personalized
 * learning, and clears the editor, transient draft and request references on
 * every exit: tab exit, background, destroy view, session invalidation, save
 * success and save failure. Stored server secrets are never refilled.
 */
public final class WebhookSecretEditorGuard {
    /** View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS, kept JVM-safe. */
    public static final int IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS = 0x4;
    /** InputType.TYPE_CLASS_TEXT. */
    public static final int TYPE_TEXT = 0x00000001;
    /** InputType.TYPE_TEXT_VARIATION_PASSWORD. */
    public static final int TYPE_TEXT_VARIATION_PASSWORD = 0x00000080;
    /** InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS. */
    public static final int TYPE_TEXT_FLAG_NO_SUGGESTIONS = 0x00080000;
    /** EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING. */
    public static final int IME_FLAG_NO_PERSONALIZED_LEARNING = 0x01000000;

    public enum CloseReason { TAB_EXIT, BACKGROUND, DESTROY, SESSION, SUCCESS, FAILURE }

    /** Minimal EditText seam; the Android adapter forwards to TextInputEditText. */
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

    /** Minimal container seam; the Android adapter forwards to TextInputLayout. */
    public interface ContainerPort {
        void setSaveFromParentEnabled(boolean enabled);
        void setImportantForAutofill(int mode);
    }

    private final Object lock = new Object();
    private final TokenWindowGuard windowGuard;
    private final TokenWindowGuard.SecureWindow window;
    private final EditorPort editor;
    private final ContainerPort container;
    @Nullable private TokenWindowGuard.Lease lease;
    @Nullable private WebhookSecretDraft draft;
    private boolean active;

    public WebhookSecretEditorGuard(@NonNull TokenWindowGuard windowGuard,
                                    @NonNull TokenWindowGuard.SecureWindow window,
                                    @NonNull EditorPort editor,
                                    @NonNull ContainerPort container) {
        this.windowGuard = Objects.requireNonNull(windowGuard, "windowGuard");
        this.window = Objects.requireNonNull(window, "window");
        this.editor = Objects.requireNonNull(editor, "editor");
        this.container = Objects.requireNonNull(container, "container");
    }

    /**
     * Acquires the owned secure lease first, then configures the field and
     * container flags, clears any previous text and binds only this in-memory
     * draft while the editor is visible. Never refills a stored secret.
     */
    public boolean open(@NonNull WebhookSecretDraft draft) {
        Objects.requireNonNull(draft, "draft");
        synchronized (lock) {
            if (active) cleanupLocked(CloseReason.TAB_EXIT, null);
            TokenWindowGuard.Lease acquired;
            try {
                acquired = windowGuard.acquire(window);
            } catch (RuntimeException failure) {
                return false;
            }
            try {
                editor.setSaveEnabled(false);
                editor.setFreezesText(false);
                editor.setSaveFromParentEnabled(false);
                editor.setImportantForAutofill(IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
                editor.setAutofillHints(new String[0]);
                editor.setInputType(TYPE_TEXT | TYPE_TEXT_VARIATION_PASSWORD
                        | TYPE_TEXT_FLAG_NO_SUGGESTIONS);
                editor.setImeOptions(IME_FLAG_NO_PERSONALIZED_LEARNING);
                container.setSaveFromParentEnabled(false);
                container.setImportantForAutofill(IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
                editor.clearText();
                editor.clearFocus();
            } catch (RuntimeException failure) {
                acquired.release();
                return false;
            }
            lease = acquired;
            this.draft = draft;
            active = true;
            return true;
        }
    }

    public boolean isActive() {
        synchronized (lock) { return active; }
    }

    @Nullable
    public WebhookSecretDraft.Action action() {
        synchronized (lock) {
            return active && draft != null ? draft.getAction() : null;
        }
    }

    public boolean hasSecret() {
        synchronized (lock) {
            return active && draft != null && draft.hasSecret();
        }
    }

    public boolean chooseAction(@NonNull WebhookSecretDraft.Action action) {
        Objects.requireNonNull(action, "action");
        synchronized (lock) {
            if (!active || draft == null) return false;
            boolean chosen = switch (action) {
                case KEEP -> draft.chooseKeep();
                case REPLACE -> draft.chooseReplace();
                case CLEAR -> draft.chooseClear();
            };
            if (chosen) {
                editor.clearText();
                editor.clearFocus();
            }
            return chosen;
        }
    }

    public boolean setSecret(@Nullable CharSequence value) {
        synchronized (lock) {
            if (!active || draft == null) return false;
            return draft.setSecret(value);
        }
    }

    @Nullable
    public WebhookRequest buildRequest(@Nullable String url, boolean dropPendingUpdates) {
        synchronized (lock) {
            if (!active || draft == null) return null;
            return draft.buildRequest(url, dropPendingUpdates);
        }
    }

    /** Save completion clears the editor/draft/request refs and releases the lease. */
    public void onSaveSucceeded(boolean confirmedSecretConfigured) {
        synchronized (lock) {
            WebhookSecretDraft current = draft;
            draft = null;
            if (current != null) current.onSaveSucceeded(confirmedSecretConfigured);
            cleanupLocked(CloseReason.SUCCESS, null);
        }
    }

    /**
     * Failure cleanup scrubs secret text/draft/request and releases the lease;
     * non-secret URL/mode/drop drafts live outside this guard and are untouched.
     * REPLACE remains selected with an empty buffer and requires re-entry.
     */
    public void onSaveFailed(@Nullable MyBotsRepository.Failure failure) {
        synchronized (lock) {
            WebhookSecretDraft current = draft;
            draft = null;
            if (current != null) current.onSaveFailed(failure);
            cleanupLocked(CloseReason.FAILURE, null);
        }
    }

    /** Cleans the editor/draft/request refs and releases the owned lease. */
    public void close(@NonNull CloseReason reason) {
        Objects.requireNonNull(reason, "reason");
        synchronized (lock) {
            cleanupLocked(reason, null);
        }
    }

    private void cleanupLocked(CloseReason reason, @Nullable MyBotsRepository.Failure failure) {
        WebhookSecretDraft current = draft;
        draft = null;
        if (current != null) {
            switch (reason) {
                case SESSION -> current.onSessionChanged();
                case DESTROY -> current.onDestroy();
                case FAILURE -> current.onSaveFailed(failure);
                default -> current.onBackground();
            }
        }
        try {
            editor.clearText();
            editor.clearFocus();
        } finally {
            TokenWindowGuard.Lease currentLease = lease;
            lease = null;
            active = false;
            if (currentLease != null) currentLease.release();
        }
    }

    @Override public String toString() {
        synchronized (lock) {
            return "WebhookSecretEditorGuard[active=" + active
                    + ", action=" + (draft == null ? "<none>" : draft.getAction())
                    + ", secret=" + (draft == null || !draft.hasSecret()
                    ? "<cleared>" : "<redacted>") + "]";
        }
    }
}
