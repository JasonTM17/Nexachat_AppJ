package com.nexachat.feature.feed;

import android.content.Context;
import android.util.AttributeSet;
import android.widget.ScrollView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/** Lets a short caption wrap while a long caption remains within the video overlay. */
public final class ShortVideoDetailsView extends ScrollView {
    private int heightLimit;

    public ShortVideoDetailsView(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
    }

    void setHeightLimit(int heightLimit) {
        this.heightLimit = heightLimit;
        requestLayout();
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
