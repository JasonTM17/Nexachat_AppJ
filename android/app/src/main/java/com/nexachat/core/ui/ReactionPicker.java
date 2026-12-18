package com.nexachat.core.ui;

import android.content.Context;
import android.graphics.Rect;
import android.util.TypedValue;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewParent;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.view.ViewCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.ViewTreeLifecycleOwner;
import com.nexachat.R;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** A contextual tray shared by messages, posts, and video pages. One binding per recycled row. */
public final class ReactionPicker implements View.OnTouchListener, View.OnAttachStateChangeListener,
        DefaultLifecycleObserver {
    private final View owner;
    private final Predicate<String> mine;
    private final Consumer<String> onPick;
    @Nullable private final Runnable more;
    private final int slop;
    private final int[] location = new int[2];
    @Nullable private String removalOnly;
    private PopupWindow popup;
    private HorizontalScrollView strip;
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
        removalOnly = emoji != null && mine.test(emoji) && ReactionSet.indexOf(emoji) < 0 ? emoji : null;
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
        int count = ReactionSet.size() + (removalOnly == null ? 0 : 1);
        int width = Math.min(target * count + 2 * padding, frame.width() - 2 * gap);
        int height = target + 2 * padding;
        LinearLayout panel = new LinearLayout(context);
        panel.setOrientation(LinearLayout.VERTICAL);
        strip = new HorizontalScrollView(context);
        strip.setBackgroundResource(R.drawable.bg_feed_reaction_palette);
        strip.setElevation(gap);
        panel.setClipToPadding(false);
        panel.setClipChildren(false);
        panel.addView(strip, width, height);
        strip.setHorizontalScrollBarEnabled(false);
        ViewCompat.setAccessibilityPaneTitle(strip, context.getString(R.string.feed_react_cd));
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(padding, padding, padding, padding);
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
            tile.setTextSize(TypedValue.COMPLEX_UNIT_PX, target * 0.58f);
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

        panel.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        height = panel.getMeasuredHeight();
        popup = new PopupWindow(panel, width, height, true);
        popup.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT));
        popup.setOutsideTouchable(true);
        popup.setElevation(gap);
        LifecycleOwner lifecycleOwner = ViewTreeLifecycleOwner.get(owner);
        popup.setOnDismissListener(() -> {
            if (lifecycleOwner != null) lifecycleOwner.getLifecycle().removeObserver(this);
            owner.removeOnAttachStateChangeListener(this);
            highlight(null);
            strip = null;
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

    @Override public void onViewAttachedToWindow(View view) { }

    @Override public void onViewDetachedFromWindow(View view) { dismiss(); }

    @Override public void onPause(@NonNull LifecycleOwner owner) { dismiss(); }

    private void dismiss() {
        held = false;
        if (popup != null) popup.dismiss();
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
            if (popup != null) {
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
        if (!contains(strip, x, y)) return null;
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
