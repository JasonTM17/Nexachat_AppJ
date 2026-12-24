package com.nexachat.feature.feed.ui;

import android.animation.ValueAnimator;
import android.content.Context;
import android.util.AttributeSet;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.view.ViewCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat;
import com.nexachat.R;
import java.util.function.IntConsumer;
/** Lets the playback surface handle both clip navigation and taps on player controls. */
public final class ShortVideoStage extends FrameLayout {
    private static final int PREVIOUS = -1;
    private static final int NEXT = 1;
    private static final float SWIPE_DISTANCE_DP = 48f;
    private static final long SETTLE_DURATION_MS = 150L;
    private static final double MIN_RETAINED_VIDEO_AXIS = 0.80;

    public static boolean canFillPortrait(int viewportWidth, int viewportHeight, int videoWidth, int videoHeight,
                                   float pixelAspectRatio) {
        if (viewportWidth <= 0 || viewportHeight <= viewportWidth || videoWidth <= 0 || videoHeight <= 0
                || !Float.isFinite(pixelAspectRatio) || pixelAspectRatio <= 0f) {
            return false;
        }
        double viewportAspect = (double) viewportWidth / viewportHeight;
        double videoAspect = (double) videoWidth / videoHeight * pixelAspectRatio;
        return videoAspect < 1 && Math.min(viewportAspect / videoAspect, videoAspect / viewportAspect)
                >= MIN_RETAINED_VIDEO_AXIS;
    }

    private final int touchSlop;
    private final float swipeDistance;
    private View playbackContent;
    private IntConsumer onMove;
    private boolean previousEnabled;
    private boolean nextEnabled;
    private boolean tracking;
    private boolean dragging;
    private boolean verticalDrag;
    private float downX;
    private float downY;

    public ShortVideoStage(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        swipeDistance = SWIPE_DISTANCE_DP * getResources().getDisplayMetrics().density;
    }

    public void setNavigation(@NonNull View content, @NonNull IntConsumer listener) {
        playbackContent = content;
        onMove = listener;
    }

    /**
     * Connects accessibility scroll actions and directional keys to the pager. Drags are left to
     * the nested ViewPager2 so its native fling rendering handles vertical swipes.
     */
    public void setPagerNavigation(@NonNull IntConsumer listener) {
        playbackContent = null;
        onMove = listener;
    }

    public void setDirections(boolean previous, boolean next) {
        if (previousEnabled != previous) {
            previousEnabled = previous;
            updateAction(AccessibilityActionCompat.ACTION_SCROLL_BACKWARD,
                    R.string.short_video_previous, PREVIOUS, previous);
        }
        if (nextEnabled != next) {
            nextEnabled = next;
            updateAction(AccessibilityActionCompat.ACTION_SCROLL_FORWARD,
                    R.string.short_video_next, NEXT, next);
        }
    }

    private void updateAction(AccessibilityActionCompat action, int label, int direction, boolean enabled) {
        if (enabled) {
            ViewCompat.replaceAccessibilityAction(this, action, getResources().getString(label),
                    (view, args) -> move(direction));
        } else {
            ViewCompat.removeAccessibilityAction(this, action.getId());
        }
    }

    @Override
    public void onInitializeAccessibilityNodeInfo(@NonNull AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.setScrollable(previousEnabled || nextEnabled);
    }

    @Override
    public boolean dispatchKeyEvent(@NonNull KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN && event.hasNoModifiers()) {
            int direction = switch (event.getKeyCode()) {
                case KeyEvent.KEYCODE_PAGE_UP -> PREVIOUS;
                case KeyEvent.KEYCODE_PAGE_DOWN -> NEXT;
                case KeyEvent.KEYCODE_DPAD_UP -> isFocused() ? PREVIOUS : 0;
                case KeyEvent.KEYCODE_DPAD_DOWN -> isFocused() ? NEXT : 0;
                default -> 0;
            };
            if (direction != 0 && canMove(direction)) {
                if (event.getRepeatCount() == 0) move(direction);
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    public boolean onInterceptTouchEvent(@NonNull MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> beginGesture(event);
            case MotionEvent.ACTION_MOVE, MotionEvent.ACTION_POINTER_DOWN -> {
                if (recognizeDrag(event)) return true;
            }
            case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> endGesture();
            default -> { }
        }
        return super.onInterceptTouchEvent(event);
    }

    // Only drags are consumed here. FrameLayout handles taps via super.onTouchEvent,
    // and TalkBack exposes the equivalent previous/next scroll actions.
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(@NonNull MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> {
                return super.onTouchEvent(event) || tracking;
            }
            case MotionEvent.ACTION_MOVE, MotionEvent.ACTION_POINTER_DOWN -> {
                boolean dragStarted = dragging;
                if (recognizeDrag(event)) {
                    // The stage itself can receive the down event when no control was tapped.
                    if (!dragStarted) cancelStageTap(event);
                    if (verticalDrag) offsetContent(event.getY() - downY);
                    return true;
                }
            }
            case MotionEvent.ACTION_UP -> {
                if (dragging) {
                    float dy = event.getY() - downY;
                    float dx = event.getX() - downX;
                    boolean swipe = verticalDrag && Math.abs(dy) >= swipeDistance
                            && Math.abs(dy) > Math.abs(dx);
                    endGesture();
                    if (swipe) move(dy < 0 ? NEXT : PREVIOUS);
                    return true;
                }
                endGesture();
            }
            case MotionEvent.ACTION_CANCEL -> {
                boolean consumed = dragging;
                endGesture();
                if (consumed) return true;
            }
            default -> { }
        }
        return super.onTouchEvent(event);
    }

    private void beginGesture(MotionEvent event) {
        // Pager mode (playbackContent == null) never intercepts drags: ViewPager2 owns swipe gestures.
        tracking = playbackContent != null && (previousEnabled || nextEnabled || isClickable());
        dragging = false;
        verticalDrag = false;
        if (!tracking) return;
        downX = event.getX();
        downY = event.getY();
        // A compact layout may scroll outside the player. A drag that starts here changes clips.
        if ((previousEnabled || nextEnabled) && getParent() != null) {
            getParent().requestDisallowInterceptTouchEvent(true);
        }
        if (playbackContent != null) {
            playbackContent.animate().cancel();
            playbackContent.setTranslationY(0f);
        }
    }

    private boolean recognizeDrag(MotionEvent event) {
        if (!tracking) return false;
        if (event.getActionMasked() == MotionEvent.ACTION_POINTER_DOWN) {
            dragging = true;
            verticalDrag = false;
            settleContent();
        } else if (!dragging) {
            float horizontal = Math.abs(event.getX() - downX);
            float vertical = Math.abs(event.getY() - downY);
            dragging = Math.max(horizontal, vertical) > touchSlop;
            verticalDrag = dragging && vertical > horizontal;
        }
        return dragging;
    }

    private void cancelStageTap(MotionEvent event) {
        MotionEvent cancel = MotionEvent.obtain(event);
        cancel.setAction(MotionEvent.ACTION_CANCEL);
        super.onTouchEvent(cancel);
        cancel.recycle();
    }

    private void offsetContent(float dy) {
        if (playbackContent == null || !ValueAnimator.areAnimatorsEnabled()) return;
        float max = canMove(dy < 0 ? NEXT : PREVIOUS) ? swipeDistance : swipeDistance / 4f;
        playbackContent.setTranslationY(Math.max(-max, Math.min(max, dy * .25f)));
    }

    private void settleContent() {
        if (playbackContent == null || playbackContent.getTranslationY() == 0f) return;
        playbackContent.animate().translationY(0f).setDuration(SETTLE_DURATION_MS).start();
    }

    private void endGesture() {
        tracking = false;
        dragging = false;
        verticalDrag = false;
        settleContent();
    }

    private boolean canMove(int direction) {
        return direction == PREVIOUS ? previousEnabled : nextEnabled;
    }

    private boolean move(int direction) {
        if (onMove == null || !canMove(direction)) return false;
        onMove.accept(direction);
        return true;
    }
}
