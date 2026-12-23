package com.nexachat.core.common;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * Tracks active {@link AlertDialog} instances bound to a Fragment view or binder so
 * {@code onDestroyView()} dismisses every open dialog cleanly without window leaks or
 * stale callback crashes.
 */
public final class ViewDialogTracker {

    private final List<WeakReference<AlertDialog>> tracked = new ArrayList<>();

    /** Registers and returns {@code dialog} for automatic dismissal in {@link #dismissAll()}. */
    @NonNull
    public <T extends AlertDialog> T track(@NonNull T dialog) {
        purgeDeadOrClosed();
        tracked.add(new WeakReference<>(dialog));
        return dialog;
    }

    /** Dismisses every still-tracked dialog safely and clears the registry. */
    public void dismissAll() {
        for (WeakReference<AlertDialog> ref : tracked) {
            AlertDialog dialog = ref.get();
            if (dialog != null && dialog.isShowing()) {
                try {
                    dialog.dismiss();
                } catch (IllegalArgumentException ignored) {
                    // Window may already be detached during rapid teardown.
                }
            }
        }
        tracked.clear();
    }

    /** Dismisses a single dialog if non-null and currently showing. */
    public static void dismissQuietly(@Nullable AlertDialog dialog) {
        if (dialog != null && dialog.isShowing()) {
            try {
                dialog.dismiss();
            } catch (IllegalArgumentException ignored) {
                // Window may already be detached during rapid teardown.
            }
        }
    }

    private void purgeDeadOrClosed() {
        Iterator<WeakReference<AlertDialog>> it = tracked.iterator();
        while (it.hasNext()) {
            AlertDialog d = it.next().get();
            if (d == null || !d.isShowing()) {
                it.remove();
            }
        }
    }
}
