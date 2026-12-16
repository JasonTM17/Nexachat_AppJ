package com.nexachat.feature.feed;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.res.Configuration;
import android.os.LocaleList;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import androidx.test.core.app.ActivityScenario;
import com.nexachat.MainActivity;
import android.util.DisplayMetrics;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.nexachat.R;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public final class FeedPostActionsInstrumentedTest {
    @Test
    public void actionsWrapWithoutBreakingLabelsAtLargeVietnameseTextSize() throws Exception {
        FutureTask<Void> check = new FutureTask<>(() -> {
            View post = measurePost(Locale.forLanguageTag("vi"), 2f, 320);
            TextView react = post.findViewById(R.id.postReact);
            TextView comments = post.findViewById(R.id.postComments);
            assertTrue(react.getBottom() <= comments.getTop());
            assertEquals(1, react.getLineCount());
            assertEquals(1, comments.getLineCount());
            assertTrue(react.getHeight() >= 48);
            assertTrue(comments.getHeight() >= 48);
            return null;
        });
        InstrumentationRegistry.getInstrumentation().runOnMainSync(check);
        check.get(10, TimeUnit.SECONDS);
    }

    @Test
    public void actionsStayOnTheSameRowWhenLabelsFit() throws Exception {
        FutureTask<Void> check = new FutureTask<>(() -> {
            View post = measurePost(Locale.ENGLISH, 1f, 360);
            TextView react = post.findViewById(R.id.postReact);
            TextView comments = post.findViewById(R.id.postComments);
            assertEquals(react.getTop(), comments.getTop());
            assertTrue(react.getRight() <= comments.getLeft());
            assertEquals(1, react.getLineCount());
            assertEquals(1, comments.getLineCount());
            return null;
        });
        InstrumentationRegistry.getInstrumentation().runOnMainSync(check);
        check.get(10, TimeUnit.SECONDS);
    }

    @Test
    public void firstReactionBindsAndLastRemovalClearsTheReusedRow() throws Exception {
        FutureTask<Void> check = new FutureTask<>(() -> {
            Context context = new ContextThemeWrapper(ApplicationProvider.getApplicationContext(),
                    R.style.Theme_NexaChat_Views);
            List<String> taps = new ArrayList<>();
            List<String> people = new ArrayList<>();
            List<String> actions = new ArrayList<>();
            PostAdapter adapter = new PostAdapter(new PostAdapter.Listener() {
                @Override public void onOpenPost(FeedRepository.Post post) { }
                @Override public void onPostMenu(FeedRepository.Post post, View anchor) { }
                @Override public void onReactionPeople(FeedRepository.Post post, String emoji) {
                    people.add(emoji);
                }
                @Override public void onEditPost(FeedRepository.Post post) { actions.add("edit"); }
                @Override public void onDeletePost(FeedRepository.Post post) { actions.add("delete"); }
                @Override public void onReactionTap(FeedRepository.Post post, String emoji) {
                    taps.add(emoji);
                }
            });
            PostAdapter.Holder holder = adapter.onCreateViewHolder(new FrameLayout(context), 0);
            LinearLayout reactions = holder.itemView.findViewById(R.id.postReactions);
            View strip = (View) reactions.getParent();

            FeedRepository.Author author = new FeedRepository.Author("author", "Test author", null);
            FeedRepository.Post withReaction = new FeedRepository.Post("post", author, "Test post",
                    null, null, 0, List.of(new FeedRepository.Reaction("👍", 1, true)), true);
            adapter.submitList(List.of(withReaction));
            adapter.onBindViewHolder(holder, 0);
            assertEquals(View.VISIBLE, strip.getVisibility());
            assertEquals(1, reactions.getChildCount());
            assertTrue(((TextView) reactions.getChildAt(0)).getText().toString().contains("👍"));
            reactions.getChildAt(0).performClick();
            assertEquals(List.of("👍"), people);
            assertTrue(taps.isEmpty());
            assertEquals(View.GONE, holder.quickEdit.getVisibility());
            adapter.setManagingOwnPosts(true);
            adapter.onBindViewHolder(holder, 0);
            assertEquals(View.VISIBLE, holder.quickEdit.getVisibility());
            holder.quickEdit.performClick();
            holder.quickDelete.performClick();
            assertEquals(List.of("edit", "delete"), actions);
            assertTrue(holder.react.isSelected());
            assertTrue(holder.react.isLongClickable());
            assertEquals(context.getString(R.string.feed_liked), holder.react.getText().toString());
            holder.react.performClick();
            assertEquals(List.of("👍"), taps);

            FeedRepository.Post noReactions = new FeedRepository.Post("post", author, "Test post",
                    null, null, 0, List.of(), false);
            adapter.submitList(null);
            adapter.submitList(List.of(noReactions));
            adapter.onBindViewHolder(holder, 0);
            assertEquals(View.GONE, holder.quickEdit.getVisibility());
            assertEquals(View.GONE, holder.quickDelete.getVisibility());
            holder.quickDelete.performClick();
            assertEquals(List.of("edit", "delete"), actions);
            assertEquals(View.GONE, strip.getVisibility());
            assertEquals(0, reactions.getChildCount());
            assertFalse(holder.react.isSelected());
            assertEquals(context.getString(R.string.reaction_like), holder.react.getText().toString());
            holder.react.performClick();
            assertEquals(List.of("👍", "👍"), taps);
            return null;
        });
        InstrumentationRegistry.getInstrumentation().runOnMainSync(check);
        check.get(10, TimeUnit.SECONDS);
    }

    @Test public void longPressSlideToHeartCommitsOnceAndDragAwayCancels() {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        List<String> choices = new ArrayList<>();
        int[] location = new int[2];
        View[] button = new View[1];
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                View anchor = new android.widget.Button(activity);
                button[0] = anchor;
                activity.addContentView(anchor, new FrameLayout.LayoutParams(200, 120,
                        Gravity.CENTER_VERTICAL | Gravity.LEFT));
                var slide = new FeedReactionPicker.Slide(anchor);
                anchor.setOnClickListener(v -> choices.add("tap"));
                anchor.setOnTouchListener(slide);
                anchor.setOnLongClickListener(v -> {
                    slide.open(List.of(), choices::add);
                    return true;
                });
            });
            instrumentation.waitForIdleSync();
            scenario.onActivity(activity -> button[0].getLocationOnScreen(location));
            var resources = button[0].getResources();
            int target = resources.getDimensionPixelSize(R.dimen.min_touch_target);
            int gap = resources.getDimensionPixelSize(R.dimen.space_sm);
            int padding = resources.getDimensionPixelSize(R.dimen.space_xs);
            float x = Math.max(location[0], gap) + padding + 1.5f * target;
            float y = location[1] - gap - padding - target / 2f;
            for (boolean cancel : new boolean[]{false, true}) {
                long down = SystemClock.uptimeMillis();
                send(down, MotionEvent.ACTION_DOWN, location[0] + 70, location[1] + 60);
                SystemClock.sleep(ViewConfiguration.getLongPressTimeout() + 250);
                instrumentation.waitForIdleSync();
                send(down, MotionEvent.ACTION_MOVE, x, y);
                send(down, MotionEvent.ACTION_UP, x, cancel ? y - target * 2 : y);
                instrumentation.waitForIdleSync();
                assertEquals(List.of("❤️"), choices);
            }
        }
    }

    private static void send(long down, int action, float x, float y) {
        MotionEvent event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0);
        try {
            InstrumentationRegistry.getInstrumentation().sendPointerSync(event);
        } finally {
            event.recycle();
        }
    }

    private static View measurePost(Locale locale, float fontScale, int width) {
        Context app = ApplicationProvider.getApplicationContext();
        Configuration config = new Configuration(app.getResources().getConfiguration());
        config.setLocales(new LocaleList(locale));
        config.orientation = Configuration.ORIENTATION_PORTRAIT;
        config.screenWidthDp = width;
        config.densityDpi = DisplayMetrics.DENSITY_DEFAULT;
        config.fontScale = fontScale;
        Context context = new ContextThemeWrapper(app.createConfigurationContext(config),
                R.style.Theme_NexaChat_Views);
        View post = LayoutInflater.from(context).inflate(R.layout.item_feed_post, null);
        TextView comments = post.findViewById(R.id.postComments);
        comments.setText(R.string.feed_comment_count_zero);
        post.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        post.layout(0, 0, width, post.getMeasuredHeight());
        return post;
    }
}
