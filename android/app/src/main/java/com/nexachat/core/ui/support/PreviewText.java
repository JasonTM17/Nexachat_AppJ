package com.nexachat.core.ui.support;

import android.text.Layout;
import android.text.TextUtils;
import android.view.View;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.core.view.OneShotPreDrawListener;
import com.nexachat.R;
/**
 * Preview rows have a way to reach their full text. Quotes, saved messages and
 * note cards open their source. Scheduled messages can be expanded in place.
 */
public enum PreviewText {
    NOTE_NAME(1, 3),
    QUOTE(3, 5),
    STARRED(2, 4),
    SCHEDULED(2, 4),
    DRAFT(3, 5);

    private final int regular;
    private final int large;

    PreviewText(int regular, int large) {
        this.regular = regular;
        this.large = large;
    }

    public int lines(float fontScale) {
        return fontScale >= 1.3f ? large : regular;
    }

    public void collapse(@NonNull TextView body) {
        body.setMaxLines(lines(body.getResources().getConfiguration().fontScale));
        body.setEllipsize(TextUtils.TruncateAt.END);
    }

    public void bindExpandable(@NonNull TextView body, @NonNull TextView toggle,
                               @NonNull CharSequence text) {
        // Reset both views when RecyclerView reuses an expanded row.
        collapse(body);
        body.setText(text);
        toggle.setText(R.string.preview_show_more);
        toggle.setVisibility(View.GONE);
        toggle.setOnClickListener(v -> {
            if (body.getEllipsize() == null) {
                collapse(body);
                toggle.setText(R.string.preview_show_more);
            } else {
                body.setMaxLines(Integer.MAX_VALUE);
                body.setEllipsize(null);
                toggle.setText(R.string.preview_show_less);
            }
        });
        OneShotPreDrawListener.add(body, () -> {
            Layout layout = body.getLayout();
            if (layout == null || layout.getLineCount() == 0) return;
            int last = Math.min(body.getMaxLines(), layout.getLineCount()) - 1;
            boolean overflow = layout.getEllipsisCount(last) > 0
                    || layout.getLineEnd(last) < body.length();
            toggle.setVisibility(overflow ? View.VISIBLE : View.GONE);
        });
    }
}
