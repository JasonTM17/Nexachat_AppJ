package com.nexachat.feature.bot.owner.support;


import com.nexachat.feature.bot.owner.model.FreshTokenEvent;
import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.Window;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.nexachat.R;
import java.util.Arrays;

/**
 * Foreground-only, non-restorable Material receipt for a freshly issued bot
 * token. A consumed {@link FreshTokenEvent} is taken once for the exact
 * session/bot/operation scope, the receipt's window holds an owned
 * {@link TokenWindowGuard} lease before the token is bound to the view, and
 * every exit (dismiss, background, destroy, session change) clears the text,
 * listeners and lease. No token or sticky state is stored in arguments,
 * SavedState, fields, logs or {@code toString}; losing the receipt requires an
 * explicit token rotate.
 */
public final class BotTokenReceipt {
    public static final String TAG = "bot_token_receipt";

    /** UI seam implemented by the Material dialog host and JVM test fakes. */
    public interface Host {
        @NonNull TokenWindowGuard.SecureWindow secureWindow();
        void setActions(@Nullable Runnable onCopy, @Nullable Runnable onClose);
        void setToken(@Nullable CharSequence token);
        @Nullable CharSequence getToken();
        void setCopyEnabled(boolean enabled);
        void showCopyFeedback(boolean copied);
        void show();
        void dismiss();
        void showLossNotice();
    }

    private final Object lock = new Object();
    private final TokenWindowGuard windowGuard;
    private final TokenClipboardGuard clipboardGuard;
    private final Host host;
    @Nullable private TokenWindowGuard.Lease lease;
    @Nullable private FreshTokenEvent.Scope boundScope;
    private boolean active;

    public BotTokenReceipt(@NonNull TokenWindowGuard windowGuard,
                           @NonNull TokenClipboardGuard clipboardGuard,
                           @NonNull Host host) {
        this.windowGuard = java.util.Objects.requireNonNull(windowGuard, "windowGuard");
        this.clipboardGuard = java.util.Objects.requireNonNull(clipboardGuard, "clipboardGuard");
        this.host = java.util.Objects.requireNonNull(host, "host");
    }

    /** Builds the native Material dialog host with shared window/clipboard guards. */
    @NonNull
    public static BotTokenReceipt create(@NonNull Context context) {
        return create(context, TokenWindowGuard.shared(), TokenClipboardGuard.forSystem(context));
    }

    @NonNull
    public static BotTokenReceipt create(@NonNull Context context,
                                         @NonNull TokenWindowGuard windowGuard,
                                         @NonNull TokenClipboardGuard clipboardGuard) {
        return new BotTokenReceipt(windowGuard, clipboardGuard,
                new AndroidHost(java.util.Objects.requireNonNull(context, "context")));
    }

    /**
     * Consumes {@code event} once and shows the token only when the owner is
     * foreground, the session is active and the exact scope matches. Invalid,
     * stale or lost events never reveal a token; consumed/lost receipts show
     * the explicit rotate guidance instead.
     */
    public boolean show(@Nullable FreshTokenEvent event,
                        @Nullable FreshTokenEvent.Scope currentScope,
                        boolean foreground, boolean sessionActive) {
        if (event == null) {
            return false;
        }
        if (currentScope == null) {
            event.dismiss();
            return false;
        }
        if (!foreground || !sessionActive) {
            event.onBackground();
            return false;
        }
        if (!event.getScope().equals(currentScope)) {
            event.dismiss();
            return false;
        }
        synchronized (lock) {
            if (active) {
                return false;
            }
            char[] token = event.take(currentScope);
            if (token == null) {
                host.showLossNotice();
                return false;
            }
            TokenWindowGuard.Lease acquired;
            try {
                acquired = windowGuard.acquire(host.secureWindow());
            } catch (RuntimeException failure) {
                Arrays.fill(token, '\0');
                host.showLossNotice();
                return false;
            }
            try {
                host.setActions(this::handleCopyClick, this::handleCloseClick);
                host.setCopyEnabled(true);
                host.setToken(new String(token));
            } catch (RuntimeException failure) {
                host.setActions(null, null);
                host.setCopyEnabled(false);
                host.setToken(null);
                acquired.release();
                host.showLossNotice();
                return false;
            } finally {
                Arrays.fill(token, '\0');
            }
            lease = acquired;
            boundScope = event.getScope();
            active = true;
            try {
                host.show();
            } catch (RuntimeException failure) {
                cleanupLocked(true);
                return false;
            }
            return true;
        }
    }

    /** Copies the bound token only while this receipt is still active. */
    public boolean copy() {
        synchronized (lock) {
            return copyLocked();
        }
    }

    /**
     * Copies only when the receipt is active, foreground and still bound to the
     * exact current session/bot/operation scope.
     */
    public boolean copy(@Nullable FreshTokenEvent.Scope currentScope,
                        boolean foreground, boolean sessionActive) {
        synchronized (lock) {
            if (!active || !foreground || !sessionActive || currentScope == null
                    || !currentScope.equals(boundScope)) {
                return false;
            }
            return copyLocked();
        }
    }

    private boolean copyLocked() {
        if (!active) {
            return false;
        }
        CharSequence token = host.getToken();
        if (isEmpty(token)) {
            return false;
        }
        return clipboardGuard.copy(token);
    }

    private void handleCopyClick() {
        boolean copied;
        synchronized (lock) {
            copied = copyLocked();
            if (!active) {
                return;
            }
        }
        host.showCopyFeedback(copied);
    }

    private void handleCloseClick() {
        dismiss();
    }

    /** Close action: clears the receipt and dismisses the dialog; clipboard is left for paste. */
    public void dismiss() {
        synchronized (lock) {
            cleanupLocked(true);
        }
    }

    /** Dialog was dismissed externally (back/outside/cancel): scrub without re-dismissing. */
    public void onDismiss() {
        synchronized (lock) {
            cleanupLocked(false);
        }
    }

    /**
     * Background scrubs the visible token and drops the secure lease, but leaves
     * the owned clipboard for paste into an external client.
     */
    public void onBackground() {
        synchronized (lock) {
            cleanupLocked(true);
        }
    }

    /** Destroy view/lifecycle exit clears everything the same way. */
    public void onDestroy() {
        synchronized (lock) {
            cleanupLocked(true);
        }
    }

    /** Session change clears the receipt and drops/clears only this copy's owned clip. */
    public void onSessionChanged() {
        synchronized (lock) {
            cleanupLocked(true);
        }
        clipboardGuard.onSessionChanged();
    }

    /** Host resume: retries a due owned-clip cleanup when clipboard reads are allowed. */
    public void onResume() {
        clipboardGuard.onResume();
    }

    public boolean isActive() {
        synchronized (lock) {
            return active;
        }
    }

    private void cleanupLocked(boolean dismissDialog) {
        boolean hadContent = active || lease != null;
        active = false;
        boundScope = null;
        TokenWindowGuard.Lease currentLease = lease;
        lease = null;
        if (hadContent) {
            host.setCopyEnabled(false);
            host.setActions(null, null);
            host.setToken(null);
            if (dismissDialog) {
                host.dismiss();
            }
        }
        if (currentLease != null) {
            currentLease.release();
        }
    }

    @Override
    public String toString() {
        synchronized (lock) {
            return "BotTokenReceipt[active=" + active
                    + ", scope=" + (boundScope == null ? "<none>" : boundScope) + "]";
        }
    }

    private static boolean isEmpty(@Nullable CharSequence value) {
        return value == null || value.length() == 0;
    }

    /**
     * Native Material dialog implementation. The token TextView and container
     * disable saving/text freezing/autofill, the token wraps and stays
     * selectable without ellipsis, and all text comes from localized resources.
     */
    private static final class AndroidHost implements Host {
        private final Context context;
        private final TextView tokenView;
        private final TextView feedback;
        private final MaterialButton copyButton;
        private final MaterialButton closeButton;
        private final AlertDialog dialog;
        @Nullable private Runnable onCopy;
        @Nullable private Runnable onClose;

        AndroidHost(@NonNull Context context) {
            this.context = context;
            View content = LayoutInflater.from(context)
                    .inflate(R.layout.dialog_bot_token, null, false);
            tokenView = content.findViewById(R.id.botTokenText);
            feedback = content.findViewById(R.id.botTokenFeedback);
            copyButton = content.findViewById(R.id.botTokenCopyButton);
            closeButton = content.findViewById(R.id.botTokenCloseButton);

            content.setSaveFromParentEnabled(false);
            content.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
            tokenView.setSaveEnabled(false);
            tokenView.setFreezesText(false);
            tokenView.setEllipsize(null);
            tokenView.setTextIsSelectable(true);
            tokenView.setSaveFromParentEnabled(false);
            tokenView.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);

            dialog = new MaterialAlertDialogBuilder(context)
                    .setTitle(R.string.bot_token_title)
                    .setView(content)
                    .create();
            dialog.setOnDismissListener(ignored -> {
                Runnable action = onClose;
                if (action != null) {
                    action.run();
                }
            });
        }

        @NonNull
        @Override
        public TokenWindowGuard.SecureWindow secureWindow() {
            Window window = dialog.getWindow();
            if (window == null) {
                throw new IllegalStateException("Receipt dialog window unavailable");
            }
            return TokenWindowGuard.forWindow(window);
        }

        @Override
        public void setActions(@Nullable Runnable onCopy, @Nullable Runnable onClose) {
            this.onCopy = onCopy;
            this.onClose = onClose;
            copyButton.setOnClickListener(onCopy == null ? null : ignored -> {
                Runnable action = this.onCopy;
                if (action != null) {
                    action.run();
                }
            });
            closeButton.setOnClickListener(onClose == null ? null : ignored -> {
                Runnable action = this.onClose;
                if (action != null) {
                    action.run();
                }
            });
        }

        @Override
        public void setToken(@Nullable CharSequence token) {
            if (isEmpty(token)) {
                tokenView.setText("");
            } else {
                tokenView.setText(token);
                feedback.setText("");
                feedback.setVisibility(View.GONE);
            }
        }

        @Nullable
        @Override
        public CharSequence getToken() {
            CharSequence text = tokenView.getText();
            return isEmpty(text) ? null : text;
        }

        @Override
        public void setCopyEnabled(boolean enabled) {
            copyButton.setEnabled(enabled);
        }

        @Override
        public void showCopyFeedback(boolean copied) {
            if (copied) {
                feedback.setText(context.getString(R.string.bot_token_copied));
                feedback.setVisibility(View.VISIBLE);
            } else {
                feedback.setText("");
                feedback.setVisibility(View.GONE);
            }
        }

        @Override
        public void show() {
            dialog.show();
        }

        @Override
        public void dismiss() {
            if (dialog.isShowing()) {
                dialog.dismiss();
            }
        }

        @Override
        public void showLossNotice() {
            new MaterialAlertDialogBuilder(context)
                    .setTitle(R.string.bot_token_title)
                    .setMessage(R.string.bot_token_lost)
                    .setPositiveButton(R.string.bot_token_close, null)
                    .show();
        }
    }
}
