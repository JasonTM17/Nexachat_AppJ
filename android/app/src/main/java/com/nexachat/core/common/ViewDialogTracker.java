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
    private final List<WeakReference<android.widget.PopupMenu>> trackedPlatformPopups =
            new ArrayList<>();
    private final List<WeakReference<androidx.appcompat.widget.PopupMenu>> trackedAppCompatPopups =
            new ArrayList<>();

    /** Registers and returns {@code dialog} for automatic dismissal in {@link #dismissAll()}. */
    @NonNull
    public <T extends AlertDialog> T track(@NonNull T dialog) {
        purgeDeadOrClosed();
        tracked.add(new WeakReference<>(dialog));
        return dialog;
    }

    /** Registers and returns a platform {@link android.widget.PopupMenu} for automatic dismissal. */
    @NonNull
    public android.widget.PopupMenu track(@NonNull android.widget.PopupMenu popup) {
        purgeDeadRefs(trackedPlatformPopups);
        trackedPlatformPopups.add(new WeakReference<>(popup));
        return popup;
    }

    /** Registers and returns an AppCompat {@link androidx.appcompat.widget.PopupMenu} for automatic dismissal. */
    @NonNull
    public androidx.appcompat.widget.PopupMenu track(
            @NonNull androidx.appcompat.widget.PopupMenu popup) {
        purgeDeadRefs(trackedAppCompatPopups);
        trackedAppCompatPopups.add(new WeakReference<>(popup));
        return popup;
    }

    /** Dismisses every still-tracked dialog and popup menu safely and clears the registry. */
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
        for (WeakReference<android.widget.PopupMenu> ref : trackedPlatformPopups) {
            android.widget.PopupMenu popup = ref.get();
            if (popup != null) {
                try {
                    popup.dismiss();
                } catch (IllegalArgumentException ignored) {
                    // Anchor window may already be detached during rapid teardown.
                }
            }
        }
        trackedPlatformPopups.clear();
        for (WeakReference<androidx.appcompat.widget.PopupMenu> ref : trackedAppCompatPopups) {
            androidx.appcompat.widget.PopupMenu popup = ref.get();
            if (popup != null) {
                try {
                    popup.dismiss();
                } catch (IllegalArgumentException ignored) {
                    // Anchor window may already be detached during rapid teardown.
                }
            }
        }
        trackedAppCompatPopups.clear();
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

    private static <T> void purgeDeadRefs(List<WeakReference<T>> refs) {
        Iterator<WeakReference<T>> it = refs.iterator();
        while (it.hasNext()) {
            if (it.next().get() == null) {
                it.remove();
            }
        }
    }
}
