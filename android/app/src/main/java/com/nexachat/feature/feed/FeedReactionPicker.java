package com.nexachat.feature.feed;

import android.content.Context;
import android.graphics.Rect;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.core.view.ViewCompat;
import com.nexachat.R;
import com.nexachat.core.ui.ReactionSet;
import java.util.List;
import java.util.function.Consumer;

/** A long press opens the same anchored reaction palette on feed and detail cards. */
final class FeedReactionPicker {
    private FeedReactionPicker() { }

    @NonNull
    static PopupWindow show(@NonNull View anchor, @NonNull List<FeedRepository.Reaction> reactions,
                            @NonNull Consumer<String> onPick) {
        Context context = anchor.getContext();
        int target = context.getResources().getDimensionPixelSize(R.dimen.min_touch_target);
        int padding = context.getResources().getDimensionPixelSize(R.dimen.space_xs);
        int gap = context.getResources().getDimensionPixelSize(R.dimen.space_sm);
        Rect frame = new Rect();
        anchor.getWindowVisibleDisplayFrame(frame);
        int width = Math.min(target * ReactionSet.size() + 2 * padding, frame.width() - 2 * gap);
        int height = target + 2 * padding;
        HorizontalScrollView strip = new HorizontalScrollView(context);
        strip.setHorizontalScrollBarEnabled(false);
        ViewCompat.setAccessibilityPaneTitle(strip, context.getString(R.string.feed_react_cd));
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(padding, padding, padding, padding);
        strip.addView(row);

        PopupWindow popup = new PopupWindow(strip, width, height, true);
        popup.setBackgroundDrawable(ContextCompat.getDrawable(context, R.drawable.bg_feed_reaction_palette));
        popup.setElevation(gap);
        popup.setOutsideTouchable(true);
        for (int i = 0; i < ReactionSet.size(); i++) {
            String emoji = ReactionSet.emoji(i);
            TextView tile = new TextView(context);
            tile.setText(emoji);
            tile.setContentDescription(context.getString(ReactionSet.label(i)));
            // Treat emoji as icons. Keep all six 48dp targets visible even at 200% text size.
            tile.setTextSize(TypedValue.COMPLEX_UNIT_PX, target * 0.58f);
            tile.setIncludeFontPadding(false);
            tile.setGravity(Gravity.CENTER);
            tile.setFocusable(true);
            tile.setBackgroundResource(R.drawable.bg_feed_reaction_choice);
            tile.setSelected(mine(reactions, emoji));
            tile.setOnClickListener(ignored -> {
                popup.dismiss();
                onPick.accept(emoji);
            });
            row.addView(tile, new LinearLayout.LayoutParams(target, target));
        }

        // Clamp to the visible window and flip below the anchor near the top edge.
        int[] screen = new int[2];
        int[] window = new int[2];
        anchor.getLocationOnScreen(screen);
        anchor.getLocationInWindow(window);
        int left = Math.max(frame.left + gap, Math.min(screen[0], frame.right - gap - width));
        int top = screen[1] - height - gap;
        if (top < frame.top + gap) {
            top = Math.min(screen[1] + anchor.getHeight() + gap, frame.bottom - gap - height);
        }
        popup.showAtLocation(anchor, Gravity.NO_GRAVITY,
                window[0] + left - screen[0], window[1] + top - screen[1]);
        return popup;
    }

    static boolean mine(List<FeedRepository.Reaction> reactions, String emoji) {
        for (FeedRepository.Reaction reaction : reactions) {
            if (reaction.mine() && emoji.equals(reaction.emoji())) return true;
        }
        return false;
    }
}
