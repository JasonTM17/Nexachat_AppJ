package com.nexachat.feature.chat.model;

import android.text.TextUtils;
import android.text.method.ScrollingMovementMethod;
import android.view.View;
import android.widget.TextView;
import androidx.annotation.NonNull;
import com.nexachat.R;
/** Native Android view binders for the composer banners. Sheets live in their own fragments. */
public final class ChatInteractionsViews {

    private ChatInteractionsViews() {}

    public static void bindReplyBanner(@NonNull View root, @NonNull String text, @NonNull Runnable cancel) {
        TextView preview = root.findViewById(R.id.replyPreview);
        // The composer must stay usable above the keyboard, including while
        // editing a long message. Scroll the full text instead of cutting it off.
        if (preview.getMovementMethod() == null) {
            preview.setMovementMethod(ScrollingMovementMethod.getInstance());
        }
        var font = preview.getPaint().getFontMetricsInt();
        preview.setMaxHeight(2 * preview.getLineHeight()
                + (font.ascent - font.top) + (font.bottom - font.descent));
        if (!TextUtils.equals(preview.getText(), text)) {
            preview.setText(text);
            preview.scrollTo(0, 0);
        }
        root.findViewById(R.id.cancelReplyEdit).setContentDescription(root.getContext().getString(R.string.cd_cancel_reply));
        root.findViewById(R.id.cancelReplyEdit).setOnClickListener(v -> cancel.run());
        root.setVisibility(View.VISIBLE);
    }

    /** The banner cycles pins on tap, so it must say which pin is showing. */
    public static void bindPinnedBanner(
            @NonNull View root,
            @NonNull String text,
            int position,
            int total,
            @NonNull Runnable jump) {
        TextView preview = root.findViewById(R.id.pinnedText);
        if (!TextUtils.equals(preview.getText(), text)) {
            preview.setText(text);
            root.findViewById(R.id.pinnedViewport).scrollTo(0, 0);
        }
        // A drag scrolls the preview. A tap still activates the single accessible banner.
        preview.setOnClickListener(v -> root.performClick());
        TextView count = root.findViewById(R.id.pinnedCount);
        View refresh = root.findViewById(R.id.pinnedRefreshIcon);
        String spoken;
        if (total > 1) {
            count.setText(root.getContext().getString(
                    R.string.pinned_count, position + 1, total));
            count.setVisibility(View.VISIBLE);
            if (refresh != null) {
                refresh.setVisibility(View.VISIBLE);
            }
            spoken = root.getContext().getResources().getQuantityString(
                    R.plurals.pinned_position, total, position + 1, total);
        } else {
            count.setVisibility(View.GONE);
            if (refresh != null) {
                refresh.setVisibility(View.GONE);
            }
            spoken = root.getContext().getString(R.string.pinned_title);
        }
        root.setContentDescription(spoken + ", " + text);
        root.setOnClickListener(v -> jump.run());
        root.setVisibility(View.VISIBLE);
    }
}
