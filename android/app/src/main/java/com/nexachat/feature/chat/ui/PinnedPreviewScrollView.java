package com.nexachat.feature.chat.ui;

import android.content.Context;
import android.util.AttributeSet;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
/** Keep the thread visible while letting the reader scroll the entire pinned message. */
public final class PinnedPreviewScrollView extends ScrollView {
    public PinnedPreviewScrollView(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        TextView preview = (TextView) getChildAt(0);
        var font = preview.getPaint().getFontMetricsInt();
        int limit = 2 * preview.getLineHeight() + font.ascent - font.top + font.bottom - font.descent
                + preview.getCompoundPaddingTop() + preview.getCompoundPaddingBottom();
        if (MeasureSpec.getMode(heightSpec) != MeasureSpec.UNSPECIFIED) {
            limit = Math.min(limit, MeasureSpec.getSize(heightSpec));
        }
        super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST));
    }
}
