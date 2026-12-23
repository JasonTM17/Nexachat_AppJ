package com.nexachat.core.ui.components;

import android.content.Context;
import android.content.res.ColorStateList;
import android.util.AttributeSet;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.annotation.DrawableRes;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.color.MaterialColors;
import com.nexachat.R;

/**
 * Full-surface empty-state placeholder for Android XML layouts.
 */
public class EmptyStateView extends FrameLayout {

    private final LinearLayout contentColumn;
    private final ImageView iconView;
    private final TextView titleView;
    private final TextView messageView;
    private final MaterialButton actionButton;
    private boolean hasIcon;
    private boolean compact;

    public EmptyStateView(Context context) {
        this(context, null);
    }

    public EmptyStateView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        LayoutInflater.from(context).inflate(R.layout.view_empty_state, this, true);
        contentColumn = findViewById(R.id.emptyContentColumn);
        iconView = findViewById(R.id.emptyIcon);
        titleView = findViewById(R.id.emptyTitle);
        messageView = findViewById(R.id.emptyMessage);
        actionButton = findViewById(R.id.emptyAction);
    }

    public void setTitle(CharSequence title) {
        boolean hasTitle = title != null && title.length() > 0;
        titleView.setText(title);
        titleView.setVisibility(hasTitle ? VISIBLE : GONE);
    }

    public void setMessage(CharSequence message) {
        boolean hasMessage = message != null && message.length() > 0;
        messageView.setText(message);
        messageView.setVisibility(hasMessage ? VISIBLE : GONE);
    }

    public void setIcon(@DrawableRes int iconRes) {
        hasIcon = true;
        iconView.setImageResource(iconRes);
        // Single-colour glyphs sit in a soft tonal badge; the multi-colour illustration keeps its palette.
        if (iconRes == R.drawable.ic_empty_chat) {
            iconView.setBackground(null);
            iconView.setPadding(0, 0, 0, 0);
            iconView.setImageTintList(null);
        } else {
            iconView.setBackgroundResource(R.drawable.bg_state_icon_empty);
            int pad = getResources().getDimensionPixelSize(R.dimen.space_md);
            iconView.setPadding(pad, pad, pad, pad);
            iconView.setImageTintList(ColorStateList.valueOf(MaterialColors.getColor(
                    iconView, com.google.android.material.R.attr.colorOnPrimaryContainer)));
        }
        iconView.setVisibility(compact ? GONE : VISIBLE);
    }

    /**
     * Switches between spacious centered layout and a compact top-aligned layout
     * when an expanded collapsing header leaves limited vertical height.
     */
    public void setCompact(boolean compact) {
        if (this.compact == compact) {
            return;
        }
        this.compact = compact;
        iconView.setVisibility(!compact && hasIcon ? VISIBLE : GONE);
        if (contentColumn != null) {
            contentColumn.setGravity(compact
                    ? (Gravity.TOP | Gravity.CENTER_HORIZONTAL)
                    : Gravity.CENTER);
            int topPad = getResources().getDimensionPixelSize(
                    compact ? R.dimen.space_md : R.dimen.space_xs);
            int bottomPad = getResources().getDimensionPixelSize(
                    compact ? R.dimen.space_sm : R.dimen.space_xs);
            contentColumn.setPaddingRelative(
                    contentColumn.getPaddingStart(),
                    topPad,
                    contentColumn.getPaddingEnd(),
                    bottomPad);
        }
    }

    public boolean isCompact() {
        return compact;
    }

    public void setAction(@StringRes int labelRes, Runnable onClick) {
        actionButton.setText(labelRes);
        actionButton.setVisibility(VISIBLE);
        actionButton.setOnClickListener(v -> onClick.run());
    }

    public void clearAction() {
        actionButton.setVisibility(GONE);
        actionButton.setOnClickListener(null);
    }
}
