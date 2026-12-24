package com.nexachat.feature.safety.ui;

import android.view.View;
import android.widget.TextView;
import androidx.annotation.Nullable;
import com.nexachat.feature.safety.model.SafetyGuidance;
/** Device-only warnings. Always clear recycled rows and restored drafts. */
public final class SafetyWarningView {
    private SafetyWarningView() {}

    public static void bind(@Nullable TextView view, @Nullable String text) {
        if (view == null) return;
        var locale = view.getResources().getConfiguration().getLocales().get(0);
        var warning = SafetyGuidance.retrieve(text, "vi".equals(locale.getLanguage()), null);
        String advice = warning == null ? "" : warning.advice();
        if (!advice.contentEquals(view.getText())) view.setText(advice);
        view.setVisibility(warning == null ? View.GONE : View.VISIBLE);
    }
}
