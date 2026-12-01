package com.nexachat.feature.feed;

import android.content.Context;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.ViewGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/** Lets brief clip details wrap and gives longer details their own scroll area. */
public final class ShortVideoDetailsView extends ScrollView {
    private int heightLimit;

    public ShortVideoDetailsView(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
    }

    void setHeightLimit(int heightLimit) {
        this.heightLimit = heightLimit;
        requestLayout();
    }

    void setTextPreviewHeight(@NonNull TextView author, @NonNull TextView caption) {
        ViewGroup.MarginLayoutParams captionLayout = (ViewGroup.MarginLayoutParams) caption.getLayoutParams();
        setHeightLimit(twoLinesHeight(author) + captionLayout.topMargin + twoLinesHeight(caption));
    }

    private static int twoLinesHeight(TextView text) {
        int padding = text.getCompoundPaddingTop() + text.getCompoundPaddingBottom();
        if (text.getIncludeFontPadding()) {
            Paint.FontMetricsInt metrics = text.getPaint().getFontMetricsInt();
            padding += (metrics.ascent - metrics.top) + (metrics.bottom - metrics.descent);
        }
        return 2 * text.getLineHeight() + padding;
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int mode = MeasureSpec.getMode(heightMeasureSpec);
        if (heightLimit > 0 && mode != MeasureSpec.EXACTLY) {
            int size = mode == MeasureSpec.UNSPECIFIED ? heightLimit
                    : Math.min(heightLimit, MeasureSpec.getSize(heightMeasureSpec));
            heightMeasureSpec = MeasureSpec.makeMeasureSpec(size, MeasureSpec.AT_MOST);
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec);
    }
}
