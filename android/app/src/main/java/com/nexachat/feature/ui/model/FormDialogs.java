package com.nexachat.feature.ui.model;

import android.content.Context;
import android.content.ContextWrapper;
import android.app.Activity;
import android.graphics.Rect;
import android.os.Build;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Display;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.ScrollView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import com.google.android.material.color.MaterialColors;
/**
 * Shared chrome for programmatic alert dialogs: a scrolling body so tall
 * forms never push the button bar off the dialog band, an IME-resized window
 * so fields stay visible above the keyboard, and an error-coloured positive
 * button so destructive confirmations read as destructive.
 */
public final class FormDialogs {

    private FormDialogs() {
    }

    /**
     * Context for views built in code and hosted in a dialog: the dialog theme overlay
     * re-points the text-input style so fields read against the dialog surface.
     */
    @NonNull
    public static android.content.Context dialogContext(@NonNull android.content.Context base) {
        return new android.view.ContextThemeWrapper(
                base, com.nexachat.R.style.ThemeOverlay_NexaChat_MaterialAlertDialog);
    }

    /** Wraps a form body so it scrolls inside the dialog instead of overflowing. */
    @NonNull
    public static View scrollableBody(@NonNull View form) {
        ScrollView scroll = new ScrollView(form.getContext());
        scroll.setContentDescription(form.getContext().getString(
                com.nexachat.R.string.cd_clickable_scrollable_content));
        scroll.addView(form, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return scroll;
    }

    /**
     * Lifts the dialog window above the IME by resizing the window instead of
     * padding the decor — decor padding pushed titles and button bars out of
     * the visible band.
     */
    public static void resizeAboveIme(@Nullable AlertDialog dialog) {
        if (dialog == null) {
            return;
        }
        Window window = dialog.getWindow();
        if (window != null) {
            // Never let a dialog window opt out of the IME: a field inside a
            // non-IME-focusable dialog shows no keyboard when tapped.
            window.clearFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM);
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                    | WindowManager.LayoutParams.SOFT_INPUT_STATE_UNSPECIFIED);
        }
    }

    /**
     * Keeps an alert dialog's scrollable custom view inside the available
     * window height so the title and every action button stay reachable when
     * the content grows (for example a note photo preview). The height is
     * recalculated after the IME resizes the window.
     */
    public static void fitScrollableContent(@Nullable AlertDialog dialog, @Nullable View scrollBody) {
        if (dialog == null || !(scrollBody instanceof ViewGroup) || dialog.getWindow() == null) {
            return;
        }
        View decor = dialog.getWindow().getDecorView();
        View hostDecor = activityDecor(dialog);
        final ViewTreeObserver.OnGlobalLayoutListener listener =
                new ViewTreeObserver.OnGlobalLayoutListener() {
                    @Override public void onGlobalLayout() {
                        fitOnce(dialog, (ViewGroup) scrollBody);
                    }
                };
        decor.getViewTreeObserver().addOnGlobalLayoutListener(listener);
        if (hostDecor != null) {
            hostDecor.getViewTreeObserver().addOnGlobalLayoutListener(listener);
        }
        decor.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(@NonNull View view) {
            }

            @Override public void onViewDetachedFromWindow(@NonNull View view) {
                view.getViewTreeObserver().removeOnGlobalLayoutListener(listener);
                if (hostDecor != null) {
                    hostDecor.getViewTreeObserver().removeOnGlobalLayoutListener(listener);
                }
                view.removeOnAttachStateChangeListener(this);
            }
        });
    }

    @Nullable
    private static View activityDecor(@NonNull AlertDialog dialog) {
        Context context = dialog.getContext();
        while (context instanceof ContextWrapper) {
            if (context instanceof Activity) {
                Window window = ((Activity) context).getWindow();
                return window == null ? null : window.getDecorView();
            }
            Context base = ((ContextWrapper) context).getBaseContext();
            if (base == null || base == context) {
                break;
            }
            context = base;
        }
        if (context instanceof Activity) {
            Window window = ((Activity) context).getWindow();
            return window == null ? null : window.getDecorView();
        }
        return null;
    }

    private static void fitOnce(@NonNull AlertDialog dialog, @NonNull ViewGroup scrollBody) {
        if (!dialog.isShowing()) {
            return;
        }
        View positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        if (positive == null || positive.getParent() == null
                || positive.getParent().getParent() == null) {
            return;
        }
        View buttonBar = (View) positive.getParent();
        View buttonPanel = (View) buttonBar.getParent();
        if (buttonPanel.getParent() == null || !(buttonPanel.getParent() instanceof ViewGroup)) {
            return;
        }
        ViewGroup parent = (ViewGroup) buttonPanel.getParent();
        View customBranch = scrollBody;
        while (customBranch.getParent() != null
                && customBranch.getParent() != parent
                && customBranch.getParent() instanceof View) {
            customBranch = (View) customBranch.getParent();
        }
        if (customBranch.getParent() != parent) {
            return;
        }
        int reserved = 0;
        for (int i = 0; i < parent.getChildCount(); i++) {
            View child = parent.getChildAt(i);
            if (child == customBranch || child == buttonPanel
                    || child.getVisibility() != View.VISIBLE) {
                continue;
            }
            reserved += child.getHeight();
        }
        int buttonHeight = ((ViewGroup) buttonPanel).getChildCount() > 0
                ? ((ViewGroup) buttonPanel).getChildAt(0).getHeight()
                : buttonPanel.getHeight();
        if (reserved <= 0 || buttonHeight <= 0) {
            return;
        }
        int maxScroll = maximumDialogContentHeight(dialog)
                - reserved - buttonHeight;
        if (maxScroll <= 0 || scrollBody.getChildCount() == 0) {
            return;
        }
        int natural = scrollBody.getChildAt(0).getHeight()
                + scrollBody.getPaddingTop() + scrollBody.getPaddingBottom();
        if (natural <= 0) {
            return;
        }
        int target = Math.min(natural, maxScroll);
        ViewGroup.LayoutParams params = scrollBody.getLayoutParams();
        if (params != null && params.height != target) {
            params.height = target;
            scrollBody.setLayoutParams(params);
        }
    }

    /**
     * Available height for the alert dialog panel. This comes from window /
     * display metrics, not from the panel's current height, so the dialog can
     * grow again after the IME closes. Material's alert background reserves
     * 80dp top and bottom; those insets are read from the dialog theme.
     */
    private static int maximumDialogContentHeight(@NonNull AlertDialog dialog) {
        Context context = dialog.getContext();
        int screenHeight = 0;
        WindowManager windowManager = context.getSystemService(WindowManager.class);
        if (windowManager != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                screenHeight = windowManager.getMaximumWindowMetrics().getBounds().height();
            } else {
                Display display = windowManager.getDefaultDisplay();
                if (display != null) {
                    DisplayMetrics metrics = new DisplayMetrics();
                    display.getRealMetrics(metrics);
                    screenHeight = metrics.heightPixels;
                }
            }
        }
        if (screenHeight <= 0) {
            screenHeight = context.getResources().getDisplayMetrics().heightPixels;
        }
        Window window = dialog.getWindow();
        if (window == null) {
            return 0;
        }
        View decor = window.getDecorView();
        View hostDecor = activityDecor(dialog);
        View insetSource = hostDecor != null ? hostDecor : decor;
        int barTop = 0;
        int bottomInset = 0;
        WindowInsetsCompat insets = ViewCompat.getRootWindowInsets(insetSource);
        if (insets != null) {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            Insets ime = insets.getInsets(WindowInsetsCompat.Type.ime());
            barTop = bars.top;
            bottomInset = Math.max(bars.bottom, ime.bottom);
        }
        int usable = screenHeight - barTop - bottomInset;
        Rect visibleFrame = new Rect();
        insetSource.getWindowVisibleDisplayFrame(visibleFrame);
        if (visibleFrame.height() > 0) {
            usable = Math.min(usable, visibleFrame.height());
        }
        int fallbackInset = Math.round(80f * context.getResources().getDisplayMetrics().density);
        int backgroundTop = themeDimension(context,
                com.google.android.material.R.attr.backgroundInsetTop, fallbackInset);
        int backgroundBottom = themeDimension(context,
                com.google.android.material.R.attr.backgroundInsetBottom, fallbackInset);
        return usable - backgroundTop - backgroundBottom;
    }

    private static int themeDimension(@NonNull Context context, int attr, int fallback) {
        TypedValue value = new TypedValue();
        if (context.getTheme().resolveAttribute(attr, value, true)
                && value.type == TypedValue.TYPE_DIMENSION) {
            return TypedValue.complexToDimensionPixelSize(
                    value.data, context.getResources().getDisplayMetrics());
        }
        return fallback;
    }

    /**
     * Paints the positive button in the error colour for destructive
     * confirmations. Call on the dialog returned by {@code show()}.
     */
    @NonNull
    public static AlertDialog markDestructive(@NonNull AlertDialog dialog) {
        Button positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        if (positive != null) {
            positive.setTextColor(MaterialColors.getColor(
                    positive, androidx.appcompat.R.attr.colorError));
        }
        return dialog;
    }
}
