package com.nexachat.core.ui.components;

import android.content.Context;
import android.view.View;
import androidx.annotation.NonNull;
import androidx.annotation.StringRes;
import com.nexachat.R;

/**
 * Accessibility label contract for a clickable settings row that wraps a
 * {@code MaterialSwitch}.
 *
 * <p>The row is the single focus target: the wrapper layout hides its
 * {@code MaterialSwitch} and its repeating label text from accessibility
 * services, and this helper composes the row's {@code contentDescription}
 * from the visible label and the switch's current on/off state. Callers
 * refresh it from the checked-change listener so TalkBack never announces a
 * stale state or a second focus stop for the inner switch.
 */
public final class SwitchRowAccessibility {

    private SwitchRowAccessibility() {
    }

    @NonNull
    public static CharSequence description(
            @NonNull Context context, @NonNull CharSequence label, boolean checked) {
        return label + ", " + context.getString(
                checked ? R.string.a11y_state_on : R.string.a11y_state_off);
    }

    @NonNull
    public static CharSequence description(
            @NonNull Context context, @StringRes int labelRes, boolean checked) {
        return description(context, context.getString(labelRes), checked);
    }

    public static void describe(
            @NonNull View row, @StringRes int labelRes, boolean checked) {
        row.setContentDescription(description(row.getContext(), labelRes, checked));
    }

    public static void describe(
            @NonNull View row, @NonNull CharSequence label, boolean checked) {
        row.setContentDescription(description(row.getContext(), label, checked));
    }
}
