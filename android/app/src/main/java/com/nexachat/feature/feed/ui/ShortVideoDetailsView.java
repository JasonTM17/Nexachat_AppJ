package com.nexachat.feature.feed.ui;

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
    private boolean expanded;

    public ShortVideoDetailsView(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
    }

    public void setHeightLimit(int heightLimit) {
        this.heightLimit = heightLimit;
        requestLayout();
    }

    public void setCaptionExpanded(boolean expanded) {
        this.expanded = expanded;
        scrollTo(0, 0);
        requestLayout();
    }

    public void setTextPreviewHeight(@NonNull TextView author, @NonNull TextView caption) {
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
        int limit = heightLimit;
        if (expanded && limit > 0) {
            int viewport = Math.round(getResources().getConfiguration().screenHeightDp
                    * getResources().getDisplayMetrics().density);
            limit = Math.max(limit, viewport / 3);
        }
        if (limit > 0 && mode != MeasureSpec.EXACTLY) {
            int size = mode == MeasureSpec.UNSPECIFIED ? limit
                    : Math.min(limit, MeasureSpec.getSize(heightMeasureSpec));
            heightMeasureSpec = MeasureSpec.makeMeasureSpec(size, MeasureSpec.AT_MOST);
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec);
    }
}
