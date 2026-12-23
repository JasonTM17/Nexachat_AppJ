package com.nexachat.feature.chat.adapter;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.text.style.ReplacementSpan;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Rounded, padded tag span for {@code @mention} tokens inside message bubbles.
 * Unlike {@code BackgroundColorSpan}, the pill has corner radius and horizontal
 * breathing room included in {@link #getSize} so adjacent words never touch the
 * tag edge. When {@code drawPill} is false only the bold coloured text is drawn
 * (used for mentions of other people on incoming bubbles).
 */
final class RoundedMentionSpan extends ReplacementSpan {

    private final int backgroundColor;
    private final int foregroundColor;
    private final float cornerRadiusPx;
    private final float horizontalPaddingPx;
    private final float verticalInsetPx;
    private final boolean drawPill;
    @Nullable private Paint fillPaint;

    RoundedMentionSpan(int backgroundColor, int foregroundColor, float cornerRadiusPx,
            float horizontalPaddingPx, float verticalInsetPx, boolean drawPill) {
        this.backgroundColor = backgroundColor;
        this.foregroundColor = foregroundColor;
        this.cornerRadiusPx = cornerRadiusPx;
        this.horizontalPaddingPx = horizontalPaddingPx;
        this.verticalInsetPx = verticalInsetPx;
        this.drawPill = drawPill;
    }

    @Override
    public int getSize(@NonNull Paint paint, CharSequence text, int start, int end,
            @Nullable Paint.FontMetricsInt fm) {
        float width = measureBold(paint, text, start, end);
        int padding = drawPill ? Math.round(2f * horizontalPaddingPx) : 0;
        return Math.round(width) + 1 + padding;
    }

    @Override
    public void draw(@NonNull Canvas canvas, CharSequence text, int start, int end,
            float x, int top, int baseline, int bottom, @NonNull Paint paint) {
        float width = measureBold(paint, text, start, end);
        float textX = x;
        if (drawPill) {
            float pad = horizontalPaddingPx;
            float ascent = paint.ascent();
            float descent = paint.descent();
            if (descent - ascent <= 0f) {
                float size = paint.getTextSize();
                ascent = -0.9f * size;
                descent = 0.25f * size;
            }
            float pillTop = baseline + ascent - verticalInsetPx;
            float pillBottom = baseline + descent + verticalInsetPx;
            if (fillPaint == null) {
                fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            }
            fillPaint.setColor(backgroundColor);
            canvas.drawRoundRect(x, pillTop, x + width + 2f * pad, pillBottom,
                    cornerRadiusPx, cornerRadiusPx, fillPaint);
            textX = x + pad;
        }

        int oldColor = paint.getColor();
        boolean oldFakeBold = paint.isFakeBoldText();
        paint.setColor(foregroundColor);
        paint.setFakeBoldText(true);
        canvas.drawText(text, start, end, textX, baseline, paint);
        paint.setColor(oldColor);
        paint.setFakeBoldText(oldFakeBold);
    }

    private static float measureBold(Paint paint, CharSequence text, int start, int end) {
        boolean prevBold = paint.isFakeBoldText();
        paint.setFakeBoldText(true);
        float width = paint.measureText(text, start, end);
        paint.setFakeBoldText(prevBold);
        return width;
    }
}
