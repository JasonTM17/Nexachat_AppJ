package com.nexachat.feature.feed.ui;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.icu.text.BreakIterator;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.StaticLayout;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.util.AttributeSet;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.widget.AppCompatTextView;
import androidx.core.view.ViewCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import com.nexachat.R;
import java.util.Objects;
import com.nexachat.feature.feed.model.ShortVideoCaptionRules;
/** Two-line preview with a localized inline action. The whole caption is a tap target. */
public final class ShortVideoCaptionView extends AppCompatTextView {
    private String clipId;
    private String body;
    private String preview;
    private int previewWidth;
    private boolean expanded;
    private ShortVideoDetailsView details;

    public ShortVideoCaptionView(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
    }

    public void bind(@Nullable String id, @Nullable String text, @NonNull ShortVideoDetailsView parent) {
        if (details == parent && Objects.equals(id, clipId) && Objects.equals(body, text)) return;
        details = parent;
        clipId = id;
        body = text;
        previewWidth = 0;
        expanded = false;
        details.setCaptionExpanded(false);
        boolean empty = text == null || text.isBlank();
        setVisibility(empty ? GONE : VISIBLE);
        setText(empty ? "" : text);
        setAction(null);
        requestLayout();
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec) - getCompoundPaddingLeft() - getCompoundPaddingRight();
        if (body != null && !body.isBlank() && width > 0 && previewWidth != width) {
            previewWidth = width;
            preview = previewFor(width);
            if (preview == null && expanded) {
                expanded = false;
                details.setCaptionExpanded(false);
            }
            renderCaption();
        }
        super.onMeasure(widthSpec, heightSpec);
    }

    private void renderCaption() {
        if (preview == null) {
            setText(body);
            setAction(null);
            return;
        }
        String label = getResources().getString(expanded
                ? R.string.short_video_show_less : R.string.short_video_show_more);
        setText(withAction(expanded ? body + "  " : preview, label));
        setAction(label);
    }

    private void setAction(@Nullable String label) {
        setOnClickListener(label == null ? null : v -> {
            expanded = !expanded;
            details.setCaptionExpanded(expanded);
            renderCaption();
        });
        setClickable(label != null);
        setFocusable(label != null);
        setMinHeight(label == null ? 0 : getResources().getDimensionPixelSize(R.dimen.min_touch_target));
        ViewCompat.replaceAccessibilityAction(this,
                AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_CLICK, label,
                label == null ? null : (view, args) -> view.performClick());
    }

    private static CharSequence withAction(String prefix, String label) {
        SpannableStringBuilder text = new SpannableStringBuilder(prefix).append(label);
        text.setSpan(new StyleSpan(Typeface.BOLD), prefix.length(), text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        text.setSpan(new ForegroundColorSpan(Color.WHITE), prefix.length(), text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return text;
    }

    private StaticLayout measureText(CharSequence text, int width) {
        // StaticLayout defaults to simple breaks without hyphenation, matching clipCaption.
        return StaticLayout.Builder.obtain(text, 0, text.length(), getPaint(), width)
                .setTextDirection(android.text.TextDirectionHeuristics.FIRSTSTRONG_LTR)
                .setMaxLines(3).build();
    }

    @Nullable
    private String previewFor(int width) {
        if (measureText(body, width).getLineCount() <= 2) return null;
        String flat = body.replaceAll("\\s+", " ").trim();
        StaticLayout lines = measureText(flat, width);

        // Fit the actual styled label, cutting only at grapheme boundaries (emoji, Vietnamese marks).
        String label = getResources().getString(R.string.short_video_show_more);
        BreakIterator chars = BreakIterator.getCharacterInstance(getTextLocale());
        chars.setText(flat);
        int end = lines.getLineEnd(Math.min(1, lines.getLineCount() - 1));
        if (!chars.isBoundary(end)) end = chars.preceding(end);
        while (end > 0) {
            String prefix = flat.substring(0, end).trim();
            if (measureText(withAction(prefix + ShortVideoCaptionRules.previewSuffix(prefix), label), width)
                    .getLineCount() <= 2) {
                // Prefer a complete word, but keep long unbroken names and URLs readable.
                int space = prefix.lastIndexOf(' ');
                if (end < flat.length() && flat.charAt(end) != ' ' && space > 0 && end - space <= 7) {
                    prefix = prefix.substring(0, space);
                }
                return prefix + ShortVideoCaptionRules.previewSuffix(prefix);
            }
            end = chars.preceding(end);
        }
        return ShortVideoCaptionRules.ELLIPSIS_SUFFIX;
    }
}
