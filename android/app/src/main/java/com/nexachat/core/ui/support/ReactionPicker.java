package com.nexachat.core.ui.support;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.ColorDrawable;
import android.util.TypedValue;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.GridLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.view.ViewCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat;
import androidx.core.widget.TextViewCompat;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.ViewTreeLifecycleOwner;
import com.google.android.material.color.MaterialColors;
import com.nexachat.R;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Predicate;
import com.nexachat.core.ui.policy.ReactionPickerRules;
/** A contextual tray shared by messages, posts, and video pages. One binding per recycled row. */
public final class ReactionPicker implements View.OnTouchListener, View.OnAttachStateChangeListener,
        DefaultLifecycleObserver {
    private static final float TILE_GLYPH_RATIO = 0.58f;

    private final View owner;
    private final Predicate<String> mine;
    private final Consumer<String> onPick;
    @Nullable private final Runnable more;
    private final int slop;
    private final int[] location = new int[2];
    @Nullable private String removalOnly;
    private PopupWindow popup;
    @Nullable private PopupWindow morePopup;
    private HorizontalScrollView strip;
    @Nullable private View moreTile;
    private View highlighted;
    @Nullable private ViewParent heldParent;
    private float startX, startY;
    private boolean held, moved;

    private ReactionPicker(View owner, Predicate<String> mine, Consumer<String> onPick, Runnable more) {
        this.owner = owner;
        this.mine = mine;
        this.onPick = onPick;
        this.more = more;
        slop = ViewConfiguration.get(owner.getContext()).getScaledTouchSlop();
    }

    @NonNull
    public static ReactionPicker bind(@NonNull View owner, @NonNull Predicate<String> mine,
                                      @NonNull Consumer<String> onPick, @Nullable Runnable more) {
        clear(owner);
        ReactionPicker picker = new ReactionPicker(owner, mine, onPick, more);
        owner.setTag(R.id.tag_reaction_picker, picker);
        picker.bindLongPress(owner);
        return picker;
    }

    /** A feed row can include its own nonstandard reaction for undo only. */
    public void offerRemoval(@Nullable String emoji) {
        boolean owned = emoji != null && mine.test(emoji);
        removalOnly = ReactionPickerRules.isRemovalOnly(emoji, owned) ? emoji : null;
    }

    public static void clear(@NonNull View owner) {
        if (owner.getTag(R.id.tag_reaction_picker) instanceof ReactionPicker picker) {
            picker.dismiss();
            owner.setTag(R.id.tag_reaction_picker, null);
            unbindLongPress(owner);
        }
    }

    /** Remove all gesture and accessibility hooks when a media child is recycled. */
    public static void unbindLongPress(@NonNull View target) {
        target.setOnKeyListener(null);
        target.setOnContextClickListener(null);
        target.setContextClickable(false);
        target.setOnLongClickListener(null);
        target.setLongClickable(false);
        target.setOnTouchListener(null);
        ViewCompat.removeAccessibilityAction(target, AccessibilityActionCompat.ACTION_LONG_CLICK.getId());
    }

    @Nullable
    private static ReactionPicker findPicker(View child) {
        View view = child;
        while (view.getTag(R.id.tag_reaction_picker) == null && view.getParent() instanceof View parent) {
            view = parent;
        }
        return view.getTag(R.id.tag_reaction_picker) instanceof ReactionPicker picker ? picker : null;
    }

    /** Let normal taps and dragging (e.g. waveform seeking) pass through to the child. */
    public static boolean trackChildTouch(View child, MotionEvent event) {
        ReactionPicker picker = findPicker(child);
        return picker != null && picker.onTouch(child, event);
    }

    public static boolean openFromChild(@NonNull View child) {
        ReactionPicker picker = findPicker(child);
        return picker != null && picker.open(child);
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    public void bindLongPress(@NonNull View target) {
        target.setOnTouchListener(this);
        target.setOnLongClickListener(this::open);
        target.setOnContextClickListener(this::open);
        target.setOnKeyListener((view, code, event) -> {
            if (code != KeyEvent.KEYCODE_MENU && !(code == KeyEvent.KEYCODE_F10 && event.isShiftPressed())) {
                return false;
            }
            if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) view.performLongClick();
            return true;
        });
        int label = more == null ? R.string.feed_react_cd : R.string.message_reactions_actions;
        ViewCompat.replaceAccessibilityAction(target, AccessibilityActionCompat.ACTION_LONG_CLICK,
                target.getContext().getString(label), (view, arguments) -> view.performLongClick());
    }

    /** Delay only media taps until a double tap is ruled out. Scrolling may still intercept before a hold. */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    public void bindMedia(@NonNull View target, @NonNull Runnable doubleTap) {
        if (target != owner) bindLongPress(target);
        GestureDetector detector = new GestureDetector(target.getContext(),
                new GestureDetector.SimpleOnGestureListener() {
                    @Override public boolean onDown(@NonNull MotionEvent event) { return true; }
                    @Override public void onLongPress(@NonNull MotionEvent event) {
                        if (held && isCurrent(target)) target.performLongClick();
                    }
                    @Override public boolean onSingleTapConfirmed(@NonNull MotionEvent event) {
                        return isCurrent(target) && target.performClick();
                    }
                    @Override public boolean onDoubleTap(@NonNull MotionEvent event) {
                        held = false;
                        if (isCurrent(target)) doubleTap.run();
                        return true;
                    }
                });
        target.setOnTouchListener((view, event) -> {
            onTouch(view, event);
            detector.onTouchEvent(event);
            return true;
        });
    }

    private boolean isCurrent(View target) {
        return target.isShown() && target.isAttachedToWindow() && owner.getTag(R.id.tag_reaction_picker) == this;
    }

    private boolean open(View anchor) {
        if (!isCurrent(anchor)) return false;
        if (popup != null) return true;
        Context context = anchor.getContext();
        int target = context.getResources().getDimensionPixelSize(R.dimen.min_touch_target);
        int padding = context.getResources().getDimensionPixelSize(R.dimen.space_xs);
        int gap = context.getResources().getDimensionPixelSize(R.dimen.space_sm);
        Rect frame = new Rect();
        anchor.getWindowVisibleDisplayFrame(frame);
        if (frame.width() <= gap * 2 || frame.height() < target + 2 * padding) return false;
        // Undo first when present, then the six primary reactions, and the more tile pinned at the end.
        int count = ReactionPickerRules.baseTileCount(removalOnly != null);
        int width = ReactionPickerRules.basePanelWidthPx(
                target, padding, count, frame.width() - 2 * gap);
        int height = target + 2 * padding;
        LinearLayout panel = new LinearLayout(context);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setClipToPadding(false);
        panel.setClipChildren(false);

        LinearLayout tray = new LinearLayout(context);
        tray.setOrientation(LinearLayout.HORIZONTAL);
        tray.setGravity(Gravity.CENTER_VERTICAL);
        tray.setBackgroundResource(R.drawable.bg_feed_reaction_palette);
        tray.setElevation(gap);
        panel.addView(tray, width, height);

        strip = new HorizontalScrollView(context);
        strip.setHorizontalScrollBarEnabled(false);
        strip.setClipToPadding(false);
        ViewCompat.setAccessibilityPaneTitle(strip, context.getString(R.string.feed_react_cd));
        tray.addView(strip, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(padding, padding, 0, padding);
        strip.addView(row);

        if (more != null) {
            TextView actions = new TextView(context);
            actions.setText(R.string.message_actions_title);
            actions.setGravity(Gravity.CENTER);
            actions.setMinHeight(target);
            actions.setFocusable(true);
            actions.setPadding(gap, padding, gap, padding);
            actions.setBackgroundResource(R.drawable.bg_feed_reaction_palette);
            actions.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_more_vert, 0, 0, 0);
            androidx.core.widget.TextViewCompat.setCompoundDrawableTintList(actions, actions.getTextColors());
            actions.setOnClickListener(v -> {
                dismiss();
                more.run();
            });
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(width, -2);
            params.topMargin = padding;
            panel.addView(actions, params);
        }
        // Put undo first, within reach even when a narrow screen requires horizontal scrolling.
        for (int i = removalOnly == null ? 0 : -1; i < ReactionSet.size(); i++) {
            String emoji = i < 0 ? removalOnly : ReactionSet.emoji(i);
            TextView tile = new TextView(context);
            tile.setText(emoji);
            tile.setSelected(mine.test(emoji));
            String label = i < 0 ? emoji : context.getString(ReactionSet.label(i));
            tile.setContentDescription(tile.isSelected()
                    ? context.getString(R.string.feed_remove_reaction, label) : label);
            // Treat emoji as icons so 48dp targets still fit at 200% text size.
            tile.setTextSize(TypedValue.COMPLEX_UNIT_PX, target * TILE_GLYPH_RATIO);
            tile.setIncludeFontPadding(false);
            tile.setGravity(Gravity.CENTER);
            tile.setFocusable(true);
            tile.setBackgroundResource(R.drawable.bg_feed_reaction_choice);
            tile.setOnClickListener(ignored -> {
                dismiss();
                onPick.accept(emoji);
            });
            row.addView(tile, new LinearLayout.LayoutParams(target, target));
        }
        // Kept outside the scrolling row so the expanded picker stays reachable on narrow screens.
        TextView moreButton = new TextView(context);
        moreButton.setText(ReactionPickerRules.MORE_GLYPH);
        moreButton.setContentDescription(context.getString(R.string.reaction_more));
        moreButton.setTextSize(TypedValue.COMPLEX_UNIT_PX, target * TILE_GLYPH_RATIO);
        moreButton.setIncludeFontPadding(false);
        moreButton.setGravity(Gravity.CENTER);
        moreButton.setFocusable(true);
        moreButton.setBackgroundResource(R.drawable.bg_feed_reaction_choice);
        moreButton.setOnClickListener(ignored -> openMore(anchor));
        LinearLayout.LayoutParams moreParams = new LinearLayout.LayoutParams(target, target);
        moreParams.setMarginEnd(padding);
        tray.addView(moreButton, moreParams);
        moreTile = moreButton;

        panel.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        height = panel.getMeasuredHeight();
        popup = new PopupWindow(panel, width, height, true);
        popup.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        popup.setOutsideTouchable(true);
        popup.setElevation(gap);
        LifecycleOwner lifecycleOwner = ViewTreeLifecycleOwner.get(owner);
        popup.setOnDismissListener(() -> {
            if (lifecycleOwner != null) lifecycleOwner.getLifecycle().removeObserver(this);
            owner.removeOnAttachStateChangeListener(this);
            dismissMore();
            highlight(null);
            strip = null;
            moreTile = null;
            popup = null;
            releaseParent();
        });

        // Use the touch point on tall posts and the visible anchor on keyboard or TalkBack opens.
        int[] screen = new int[2];
        int[] window = new int[2];
        anchor.getLocationOnScreen(screen);
        anchor.getLocationInWindow(window);
        int center = held ? Math.round(startX) : screen[0] + anchor.getWidth() / 2;
        int left = Math.max(frame.left + gap, Math.min(center - width / 2, frame.right - gap - width));
        int above = screen[1] - gap;
        int below = screen[1] + anchor.getHeight() + gap;
        if (held && anchor.getHeight() > target * 2) {
            above = Math.round(startY) - target;
            below = Math.round(startY) + target;
        }
        int top = above - height;
        if (top < frame.top + gap) top = Math.min(below, frame.bottom - gap - height);
        top = Math.max(frame.top, top);
        if (lifecycleOwner != null) lifecycleOwner.getLifecycle().addObserver(this);
        owner.addOnAttachStateChangeListener(this);
        popup.showAtLocation(anchor, Gravity.NO_GRAVITY,
                window[0] + left - screen[0], window[1] + top - screen[1]);
        if (held) {
            // Start at the actual touch target so a nested photo pager cannot steal the slide.
            heldParent = anchor.getParent();
            if (heldParent != null) heldParent.requestDisallowInterceptTouchEvent(true);
        }
        return true;
    }

    /**
     * Second focusable layer above the base tray with the curated extra reactions in a wrapped,
     * scrollable grid. Back, Escape and outside taps dismiss this layer first; the base tray stays.
     */
    private void openMore(View anchor) {
        if (popup == null || morePopup != null || !isCurrent(owner)) return;
        Context context = anchor.getContext();
        int target = context.getResources().getDimensionPixelSize(R.dimen.min_touch_target);
        int padding = context.getResources().getDimensionPixelSize(R.dimen.space_xs);
        int gap = context.getResources().getDimensionPixelSize(R.dimen.space_sm);
        int titleInset = context.getResources().getDimensionPixelSize(R.dimen.space_md);
        Rect frame = new Rect();
        anchor.getWindowVisibleDisplayFrame(frame);
        if (frame.width() <= gap * 2 || frame.height() <= gap * 2) return;
        int maxWidth = frame.width() - 2 * gap;
        if (maxWidth < target + 2 * padding) return;
        int columns = ReactionPickerRules.moreColumnCount(maxWidth - 2 * padding, target);
        int width = ReactionPickerRules.morePanelWidthPx(columns, target, padding);

        LinearLayout panel = new LinearLayout(context);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundResource(R.drawable.bg_feed_reaction_more);
        panel.setElevation(gap);
        panel.setClipToPadding(false);
        panel.setClipChildren(false);
        String titleText = context.getString(R.string.reaction_more);
        ViewCompat.setAccessibilityPaneTitle(panel, titleText);
        panel.setOnKeyListener((v, code, event) -> handleMoreKey(code, event));

        TextView title = new TextView(context);
        title.setText(titleText);
        TextViewCompat.setTextAppearance(title, R.style.TextAppearance_NexaChat_TitleMedium);
        title.setTextColor(MaterialColors.getColor(
                title, com.google.android.material.R.attr.colorOnSurface));
        title.setPadding(titleInset, titleInset, titleInset, padding * 2);
        panel.addView(title, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        title.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int titleHeight = title.getMeasuredHeight();

        List<String> extras = ReactionExtraCatalog.all();
        int rows = ReactionPickerRules.moreRowCount(extras.size(), columns);
        int listHeight = ReactionPickerRules.moreListHeightPx(rows, target, padding,
                frame.height() - 2 * gap - titleHeight - 2 * padding);

        ScrollView scroll = new ScrollView(context);
        scroll.setFillViewport(false);
        scroll.setVerticalScrollBarEnabled(rows * target + padding > listHeight);
        scroll.setPadding(padding, 0, padding, padding);
        GridLayout grid = new GridLayout(context);
        grid.setColumnCount(columns);
        grid.setAlignmentMode(GridLayout.ALIGN_BOUNDS);
        grid.setUseDefaultMargins(false);
        View firstTarget = null;
        View selectedTarget = null;
        for (int i = 0; i < extras.size(); i++) {
            TextView tile = buildExtraTile(context, extras.get(i), target);
            GridLayout.LayoutParams params = new GridLayout.LayoutParams(
                    GridLayout.spec(i / columns, 1), GridLayout.spec(i % columns, 1));
            params.width = target;
            params.height = target;
            grid.addView(tile, params);
            if (firstTarget == null) firstTarget = tile;
            if (selectedTarget == null && tile.isSelected()) selectedTarget = tile;
        }
        scroll.addView(grid, new ScrollView.LayoutParams(
                columns * target, ViewGroup.LayoutParams.WRAP_CONTENT));
        panel.addView(scroll, new LinearLayout.LayoutParams(width, listHeight));
        View focusTarget = selectedTarget != null ? selectedTarget : firstTarget;

        int totalHeight = titleHeight + listHeight;
        PopupWindow expanded = new PopupWindow(panel, width, totalHeight, true);
        expanded.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        expanded.setOutsideTouchable(true);
        expanded.setElevation(gap);
        expanded.setOnDismissListener(() -> {
            if (morePopup == expanded) {
                morePopup = null;
                if (popup != null && popup.isShowing() && moreTile != null) moreTile.requestFocus();
            }
        });
        morePopup = expanded;

        int[] screen = new int[2];
        int[] window = new int[2];
        anchor.getLocationOnScreen(screen);
        anchor.getLocationInWindow(window);
        int left = frame.left + Math.max(0, (frame.width() - width) / 2);
        int top = frame.top + Math.max(0, (frame.height() - totalHeight) / 2);
        expanded.showAtLocation(anchor, Gravity.NO_GRAVITY,
                window[0] + left - screen[0], window[1] + top - screen[1]);
        if (focusTarget != null) focusTarget.requestFocus();
    }

    @NonNull
    private TextView buildExtraTile(Context context, String emoji, int target) {
        TextView tile = new TextView(context);
        tile.setText(emoji);
        boolean selected = mine.test(emoji);
        tile.setSelected(selected);
        // The emoji glyph is its own accessible name; a selected extra announces removal.
        tile.setContentDescription(selected
                ? context.getString(R.string.feed_remove_reaction, emoji) : emoji);
        // Treat emoji as icons so 48dp targets still fit at 200% text size.
        tile.setTextSize(TypedValue.COMPLEX_UNIT_PX, target * TILE_GLYPH_RATIO);
        tile.setIncludeFontPadding(false);
        tile.setGravity(Gravity.CENTER);
        tile.setFocusable(true);
        tile.setBackgroundResource(R.drawable.bg_feed_reaction_choice);
        tile.setOnClickListener(ignored -> {
            dismiss();
            onPick.accept(emoji);
        });
        tile.setOnKeyListener((v, code, event) -> handleMoreKey(code, event));
        return tile;
    }

    private boolean handleMoreKey(int code, KeyEvent event) {
        if (code != KeyEvent.KEYCODE_ESCAPE && code != KeyEvent.KEYCODE_BACK) return false;
        if (event.getAction() == KeyEvent.ACTION_UP) closeMore();
        return true;
    }

    /** Dismiss only the expanded layer so its listener can restore focus to the more tile. */
    private void closeMore() {
        PopupWindow open = morePopup;
        if (open != null && open.isShowing()) open.dismiss();
    }

    @Override public void onViewAttachedToWindow(View view) { }

    @Override public void onViewDetachedFromWindow(View view) { dismiss(); }

    @Override public void onPause(@NonNull LifecycleOwner owner) { dismiss(); }

    private void dismiss() {
        held = false;
        dismissMore();
        if (popup != null) popup.dismiss();
    }

    private void dismissMore() {
        PopupWindow open = morePopup;
        morePopup = null;
        if (open != null && open.isShowing()) open.dismiss();
    }

    private void releaseParent() {
        if (heldParent != null) {
            heldParent.requestDisallowInterceptTouchEvent(false);
            heldParent = null;
        }
    }

    @Override public boolean onTouch(View v, MotionEvent event) {
        int action = event.getActionMasked();
        float x = event.getRawX();
        float y = event.getRawY();
        if (action == MotionEvent.ACTION_DOWN) {
            held = true;
            moved = false;
            startX = x;
            startY = y;
        } else if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_POINTER_DOWN) {
            dismiss();
        } else if (held && (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP)) {
            boolean end = action == MotionEvent.ACTION_UP;
            if (end) held = false;
            if (popup != null && morePopup == null) {
                moved |= Math.hypot(x - startX, y - startY) > slop;
                View choice = tileAt(x, y);
                highlight(choice);
                if (end) {
                    releaseParent();
                    if (moved && choice != null) choice.performClick();
                    else if (moved) dismiss();
                }
            }
        }
        return false;
    }

    private View tileAt(float x, float y) {
        if (strip == null || !contains(strip, x, y)) return null;
        LinearLayout row = (LinearLayout) strip.getChildAt(0);
        for (int i = 0; i < row.getChildCount(); i++) {
            View tile = row.getChildAt(i);
            if (contains(tile, x, y)) return tile;
        }
        return null;
    }

    private boolean contains(View v, float x, float y) {
        v.getLocationOnScreen(location);
        return x >= location[0] && x < location[0] + v.getWidth()
                && y >= location[1] && y < location[1] + v.getHeight();
    }

    private void highlight(View next) {
        if (highlighted == next) return;
        if (highlighted != null) {
            highlighted.setPressed(false);
            highlighted.setScaleX(1f);
            highlighted.setScaleY(1f);
        }
        highlighted = next;
        if (next != null) {
            next.setPressed(true);
            next.setScaleX(1.16f);
            next.setScaleY(1.16f);
        }
    }
}
