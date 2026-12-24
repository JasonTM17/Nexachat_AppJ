package com.nexachat.feature.feed;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import android.content.Context;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;
import androidx.test.core.app.ActivityScenario;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.nexachat.MainActivity;
import com.nexachat.R;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.function.Consumer;
import org.junit.Test;
import org.junit.runner.RunWith;
import com.nexachat.feature.feed.ui.ShortVideoStage;
@RunWith(AndroidJUnit4.class)
public final class ShortVideoStageInstrumentedTest {
    private static final AccessibilityNodeInfo.AccessibilityAction FORWARD =
            AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD;
    private static final AccessibilityNodeInfo.AccessibilityAction BACKWARD =
            AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD;

    @Test
    public void slowSwipesFromPlayerAndPlaybackControlMoveExactlyOneClip() throws Exception {
        onMain(fixture -> {
            fixture.stage.setDirections(true, true);
            fixture.drag(160, 200, 160, 115, 1800, MotionEvent.ACTION_UP);
            fixture.drag(70, 130, 70, 215, 1600, MotionEvent.ACTION_UP);

            assertEquals(List.of(1, -1), fixture.moves);
            assertEquals(0, fixture.taps);
        });
    }

    @Test
    public void tapsStillWorkAndHorizontalShortCancelledDragsDoNotNavigate() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            StageFixture[] active = new StageFixture[1];
            scenario.onActivity(activity -> {
                StageFixture fixture = new StageFixture();
                active[0] = fixture;
                activity.addContentView(fixture.stage, new ViewGroup.LayoutParams(
                        fixture.stage.getWidth(), fixture.stage.getHeight()));
                fixture.stage.setDirections(true, true);
                fixture.drag(160, 200, 245, 200, 480, MotionEvent.ACTION_UP);
                fixture.drag(70, 200, 70, 172, 400, MotionEvent.ACTION_UP);
                fixture.drag(160, 200, 160, 115, 500, MotionEvent.ACTION_CANCEL);
            });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            scenario.onActivity(activity -> {
                StageFixture fixture = active[0];
                assertTrue(fixture.moves.isEmpty());
                assertEquals(0, fixture.taps);
                fixture.tap(160, 200);
                fixture.tap(70, 200);
            });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            scenario.onActivity(activity -> assertEquals(2, active[0].taps));
        }
    }

    @Test
    public void accessibilityNodeExposesAndPerformsOnlyAvailableDirections() throws Exception {
        onMain(fixture -> {
            fixture.stage.setDirections(false, true);
            AccessibilityNodeInfo node = fixture.stage.createAccessibilityNodeInfo();
            assertTrue(node.isScrollable());
            assertEquals(List.of(fixture.stage.getResources().getString(R.string.short_video_next)),
                    labels(node, FORWARD));
            assertTrue(labels(node, BACKWARD).isEmpty());
            assertFalse(fixture.stage.performAccessibilityAction(BACKWARD.getId(), Bundle.EMPTY));
            assertTrue(fixture.stage.performAccessibilityAction(FORWARD.getId(), Bundle.EMPTY));

            fixture.stage.setDirections(true, false);
            node = fixture.stage.createAccessibilityNodeInfo();
            assertEquals(List.of(fixture.stage.getResources().getString(R.string.short_video_previous)),
                    labels(node, BACKWARD));
            assertTrue(labels(node, FORWARD).isEmpty());
            assertTrue(fixture.stage.performAccessibilityAction(BACKWARD.getId(), Bundle.EMPTY));

            fixture.stage.setDirections(false, false);
            node = fixture.stage.createAccessibilityNodeInfo();
            assertFalse(node.isScrollable());
            assertTrue(labels(node, BACKWARD).isEmpty());
            assertFalse(fixture.stage.performAccessibilityAction(FORWARD.getId(), Bundle.EMPTY));
            assertEquals(List.of(1, -1), fixture.moves);
        });
    }

    @Test
    public void directionalKeysRespectAvailabilityAndDoNotRepeat() throws Exception {
        onMain(fixture -> {
            fixture.stage.setDirections(false, true);
            fixture.stage.setFocusableInTouchMode(true);
            fixture.playbackControl.setFocusableInTouchMode(true);
            assertTrue(fixture.stage.requestFocus());
            assertFalse(fixture.key(KeyEvent.KEYCODE_DPAD_UP, 0));
            assertTrue(fixture.key(KeyEvent.KEYCODE_DPAD_DOWN, 0));
            assertTrue(fixture.key(KeyEvent.KEYCODE_DPAD_DOWN, 1));
            fixture.stage.setDirections(true, false);
            assertFalse(fixture.key(KeyEvent.KEYCODE_PAGE_DOWN, 0));
            assertTrue(fixture.key(KeyEvent.KEYCODE_PAGE_UP, 0));
            assertTrue(fixture.playbackControl.requestFocus());
            assertFalse(fixture.stage.isFocused());
            assertFalse(fixture.key(KeyEvent.KEYCODE_DPAD_UP, 0));
            assertEquals(List.of(1, -1), fixture.moves);
        });
    }

    private static List<String> labels(AccessibilityNodeInfo node,
            AccessibilityNodeInfo.AccessibilityAction action) {
        return node.getActionList().stream()
                .filter(candidate -> candidate.getId() == action.getId())
                .map(candidate -> candidate.getLabel().toString())
                .toList();
    }

    private static void onMain(Consumer<StageFixture> test) throws Exception {
        FutureTask<Void> work = new FutureTask<>(() -> {
            test.accept(new StageFixture());
            return null;
        });
        InstrumentationRegistry.getInstrumentation().runOnMainSync(work);
        work.get();
    }

    private static final class StageFixture {
        public final ShortVideoStage stage;
        public final View playbackControl;
        public final List<Integer> moves = new ArrayList<>();
        public final float density;
        public int taps;

        public StageFixture() {
            Context context = ApplicationProvider.getApplicationContext();
            density = context.getResources().getDisplayMetrics().density;
            stage = new ShortVideoStage(context, null);
            stage.setFocusable(true);
            stage.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
            stage.setOnClickListener(ignored -> taps++);
            FrameLayout content = new FrameLayout(context);
            stage.addView(content, new FrameLayout.LayoutParams(-1, -1));
            playbackControl = new View(context);
            playbackControl.setFocusable(true);
            playbackControl.setOnClickListener(ignored -> taps++);
            int size = Math.round(48 * density);
            content.addView(playbackControl, new FrameLayout.LayoutParams(size, size, Gravity.CENTER));
            stage.setNavigation(content, moves::add);
            int width = Math.round(320 * density);
            int height = Math.round(400 * density);
            stage.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
            stage.layout(0, 0, width, height);
        }

        public void drag(int fromX, int fromY, int toX, int toY, int duration, int endAction) {
            long start = SystemClock.uptimeMillis();
            touch(start, start, MotionEvent.ACTION_DOWN, fromX, fromY);
            touch(start, start + duration / 2, MotionEvent.ACTION_MOVE,
                    (fromX + toX) / 2, (fromY + toY) / 2);
            touch(start, start + duration, endAction, toX, toY);
        }

        public void tap(int x, int y) {
            long start = SystemClock.uptimeMillis();
            touch(start, start, MotionEvent.ACTION_DOWN, x, y);
            touch(start, start + 30, MotionEvent.ACTION_UP, x, y);
        }

        public void touch(long start, long when, int action, int x, int y) {
            MotionEvent event = MotionEvent.obtain(start, when, action, x * density, y * density, 0);
            try {
                stage.dispatchTouchEvent(event);
            } finally {
                event.recycle();
            }
        }

        public boolean key(int keyCode, int repeat) {
            long now = SystemClock.uptimeMillis();
            return stage.dispatchKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, repeat));
        }
    }
}
