package com.nexachat.core.ui.components;

import android.content.Context;
import android.util.AttributeSet;
import android.view.Gravity;
import android.widget.FrameLayout;
import android.widget.TextView;
import androidx.annotation.Nullable;
import com.google.android.material.color.MaterialColors;
import com.nexachat.R;
import java.util.Locale;
/**
 * Uppercase section label for grouped Android View lists.
 */
public class SectionHeaderView extends FrameLayout {

    private final TextView titleView;

    public SectionHeaderView(Context context) {
        this(context, null);
    }

    public SectionHeaderView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        titleView = new TextView(context);
        int h = getResources().getDimensionPixelSize(R.dimen.space_md);
        int v = getResources().getDimensionPixelSize(R.dimen.space_sm);
        titleView.setPadding(h, v, h, v);
        titleView.setTextAppearance(R.style.TextAppearance_NexaChat_LabelMedium);
        titleView.setTextColor(MaterialColors.getColor(
                titleView, com.google.android.material.R.attr.colorSecondary));
        addView(titleView, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.START));
    }

    public void setTitle(CharSequence title) {
        titleView.setText(title == null ? "" : title.toString().toUpperCase(Locale.getDefault()));
    }

    /**
     * Width in px needed to keep the widest word of the current title on one
     * line, including this view's horizontal padding. Adaptive headers stack an
     * adjacent action below the title instead of letting words break letter by
     * letter when the row leaves less than this.
     */
    public int minWidthForLongestWord() {
        int horizontalPadding = titleView.getPaddingLeft() + titleView.getPaddingRight();
        CharSequence title = titleView.getText();
        if (title == null || title.length() == 0) {
            return horizontalPadding;
        }
        android.graphics.Paint paint = titleView.getPaint();
        float letterSpacingPx = Math.max(0f, titleView.getLetterSpacing())
                * titleView.getTextSize();
        float widest = 0f;
        int start = 0;
        for (int i = 0; i <= title.length(); i++) {
            if (i < title.length() && !Character.isWhitespace(title.charAt(i))) {
                continue;
            }
            if (i > start) {
                String word = title.subSequence(start, i).toString();
                float width = paint.measureText(word) + letterSpacingPx * word.length();
                widest = Math.max(widest, width);
            }
            start = i + 1;
        }
        return horizontalPadding + (int) Math.ceil(widest);
    }
}
