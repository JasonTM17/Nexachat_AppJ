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
import com.nexachat.core.ui.support.ReactionPicker;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import com.nexachat.feature.feed.adapter.PostAdapter;
import com.nexachat.feature.feed.repository.FeedRepository;
@RunWith(AndroidJUnit4.class)
public final class FeedPostActionsInstrumentedTest {
    @Test
    public void commentsAndCoversFitNarrowScreens() throws Exception {
        FutureTask<Void> check = new FutureTask<>(() -> {
            for (Locale locale : List.of(Locale.ENGLISH, Locale.forLanguageTag("vi"))) {
                Context context = measurePost(locale, 2f, 320).getContext();
                int widthPx = dpToPx(context, 320);
                int touchTargetPx = dpToPx(context, 48);
                View row = LayoutInflater.from(context).inflate(R.layout.item_feed_comment, null);
                TextView target = row.findViewById(R.id.commentParent);
                target.setText(context.getString(R.string.feed_comment_parent, "Minh An"));
                target.setVisibility(View.VISIBLE);
                row.measure(View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
                row.layout(0, 0, widthPx, row.getMeasuredHeight());
                for (int action : new int[]{R.id.commentLike, R.id.commentReply}) {
                    TextView label = row.findViewById(action);
                    assertTrue(label.getWidth() >= touchTargetPx
                            && label.getHeight() >= touchTargetPx);
                    assertTrue(label.getLineCount() > 0);
                    for (int line = 0; line < label.getLineCount(); line++) {
                        assertEquals(0, label.getLayout().getEllipsisCount(line));
                        assertTrue(label.getLayout().getLineWidth(line) <= label.getLayout().getWidth() + 1);
                    }
                }
                View profile = LayoutInflater.from(context).inflate(R.layout.fragment_profile, null);
                View cover = profile.findViewById(R.id.profileCover);
                cover.setVisibility(View.VISIBLE);
                cover.measure(View.MeasureSpec.makeMeasureSpec(dpToPx(context, 300), View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
                assertEquals(dpToPx(context, 100), cover.getMeasuredHeight());
                assertTrue(profile.findViewById(R.id.editProfile).isClickable());
                View sheet = LayoutInflater.from(context).inflate(R.layout.sheet_profile_edit, null);
                sheet.measure(View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
                sheet.layout(0, 0, widthPx, sheet.getMeasuredHeight());
                for (int id : new int[]{R.id.editName, R.id.editBio, R.id.editCover, R.id.editAvatar}) {
                    TextView action = sheet.findViewById(id);
                    assertTrue(action.isClickable());
                    assertTrue(action.getHeight() >= touchTargetPx);
                    assertTrue(action.getLineCount() > 0);
                    for (int line = 0; line < action.getLineCount(); line++) {
                        assertEquals(0, action.getLayout().getEllipsisCount(line));
                    }
                }
            }
            return null;
        });
        InstrumentationRegistry.getInstrumentation().runOnMainSync(check);
        check.get(10, TimeUnit.SECONDS);
    }

    @Test
    public void actionsWrapWithoutBreakingLabelsAtLargeVietnameseTextSize() throws Exception {
        FutureTask<Void> check = new FutureTask<>(() -> {
            View post = measurePost(Locale.forLanguageTag("vi"), 2f, 320);
            int touchTargetPx = dpToPx(post.getContext(), 48);
            TextView like = post.findViewById(R.id.postLike);
            assertEquals("Thích", like.getText().toString());
            assertEquals(1, like.getLineCount());
            assertTrue(like.getHeight() >= touchTargetPx);
            TextView share = post.findViewById(R.id.postShare);
            TextView comments = post.findViewById(R.id.postComments);
            assertTrue(comments.getBottom() <= share.getTop());
            assertEquals(1, share.getLineCount());
            assertEquals(1, comments.getLineCount());
            assertTrue(share.getHeight() >= touchTargetPx);
            assertTrue(comments.getHeight() >= touchTargetPx);
            return null;
        });
        InstrumentationRegistry.getInstrumentation().runOnMainSync(check);
        check.get(10, TimeUnit.SECONDS);
    }

    @Test
    public void actionsStayOnTheSameRowWhenLabelsFit() throws Exception {
        FutureTask<Void> check = new FutureTask<>(() -> {
            View post = measurePost(Locale.ENGLISH, 1f, 360);
            TextView like = post.findViewById(R.id.postLike);
            TextView share = post.findViewById(R.id.postShare);
            TextView comments = post.findViewById(R.id.postComments);
            assertEquals(like.getTop(), comments.getTop());
            assertTrue(like.getRight() <= comments.getLeft());
            assertEquals(share.getTop(), comments.getTop());
            assertTrue(comments.getRight() <= share.getLeft());
            assertEquals(1, share.getLineCount());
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
                @Override public void onOpenPost(FeedRepository.Post post) { actions.add("open"); }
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
            assertTrue(holder.itemView.isLongClickable());
            assertTrue(holder.authorHeader.isLongClickable());
            holder.itemView.performClick();
            assertEquals(List.of("edit", "delete", "open"), actions);
            assertTrue(taps.isEmpty());
            assertTrue(holder.like.isLongClickable());
            assertTrue(holder.like.isSelected());
            assertTrue(holder.like.getIcon() != null);
            holder.like.performClick();
            assertEquals(List.of("👍"), taps);

            FeedRepository.Post loved = new FeedRepository.Post("post", author, "Test post",
                    null, null, 0, List.of(new FeedRepository.Reaction("👍", 2, false),
                    new FeedRepository.Reaction("❤️", 1, true)), false);
            adapter.submitList(null);
            adapter.submitList(List.of(loved));
            adapter.onBindViewHolder(holder, 0);
            assertTrue(holder.like.isSelected());
            assertTrue(holder.like.getIcon() == null);
            assertTrue(holder.like.getText().toString().contains(context.getString(R.string.reaction_love)));
            holder.like.performClick();
            assertEquals(List.of("👍", "❤️"), taps);

            FeedRepository.Post noReactions = new FeedRepository.Post("post", author, "Test post",
                    null, null, 0, List.of(), false);
            adapter.submitList(null);
            adapter.submitList(List.of(noReactions));
            adapter.onBindViewHolder(holder, 0);
            assertEquals(View.GONE, holder.quickEdit.getVisibility());
            assertEquals(View.GONE, holder.quickDelete.getVisibility());
            holder.quickDelete.performClick();
            assertEquals(List.of("edit", "delete", "open"), actions);
            assertEquals(View.GONE, strip.getVisibility());
            assertEquals(0, reactions.getChildCount());
            assertTrue(holder.itemView.isLongClickable());
            holder.itemView.performClick();
            assertEquals(List.of("edit", "delete", "open", "open"), actions);
            assertFalse(holder.like.isSelected());
            assertTrue(holder.like.getIcon() != null);
            assertEquals(context.getString(R.string.reaction_like), holder.like.getText().toString());
            holder.like.performClick();
            assertEquals(List.of("👍", "❤️", "👍"), taps);
            adapter.onViewRecycled(holder);
            assertFalse(holder.itemView.isLongClickable());
            return null;
        });
        InstrumentationRegistry.getInstrumentation().runOnMainSync(check);
        check.get(10, TimeUnit.SECONDS);
    }

    @Test
    public void restrictedPostAudienceBadgeMatchesWireAudience() throws Exception {
        FutureTask<Void> check = new FutureTask<>(() -> {
            Context context = new ContextThemeWrapper(ApplicationProvider.getApplicationContext(),
                    R.style.Theme_NexaChat_Views);
            PostAdapter adapter = new PostAdapter(new PostAdapter.Listener() {
                @Override public void onOpenPost(FeedRepository.Post post) { }
                @Override public void onPostMenu(FeedRepository.Post post, View anchor) { }
                @Override public void onReactionTap(FeedRepository.Post post, String emoji) { }
                @Override public void onReactionPeople(FeedRepository.Post post, String emoji) { }
            });
            PostAdapter.Holder holder = adapter.onCreateViewHolder(new FrameLayout(context), 0);
            FeedRepository.Author author = new FeedRepository.Author("author", "Test author", null);
            String[] audiences = new String[]{null, "EVERYONE", "FRIENDS", "ONLY_ME", "CUSTOM"};
            List<FeedRepository.Post> posts = new ArrayList<>();
            for (String audience : audiences) {
                posts.add(new FeedRepository.Post(
                        "post-" + audience, author, "body", null, List.of(), null, null, null,
                        0, List.of(), true, audience));
            }
            adapter.submitList(posts);
            for (int index = 0; index < audiences.length; index++) {
                String audience = audiences[index];
                adapter.onBindViewHolder(holder, index);
                int expected = "FRIENDS".equals(audience) ? R.string.feed_audience_friends
                        : "ONLY_ME".equals(audience) ? R.string.feed_audience_only_me : 0;
                if (expected == 0) {
                    assertEquals(View.GONE, holder.audience.getVisibility());
                } else {
                    assertEquals(View.VISIBLE, holder.audience.getVisibility());
                    assertEquals(context.getString(expected), holder.audience.getText().toString());
                }
            }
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
                int size = activity.getResources().getDimensionPixelSize(R.dimen.min_touch_target);
                activity.addContentView(anchor, new FrameLayout.LayoutParams(size, size,
                        Gravity.CENTER_VERTICAL | Gravity.LEFT));
                anchor.setOnClickListener(v -> choices.add("tap"));
                ReactionPicker.bind(anchor, emoji -> false, choices::add, null);
            });
            instrumentation.waitForIdleSync();
            scenario.onActivity(activity -> button[0].getLocationOnScreen(location));
            var resources = button[0].getResources();
            int target = resources.getDimensionPixelSize(R.dimen.min_touch_target);
            int gap = resources.getDimensionPixelSize(R.dimen.space_sm);
            int padding = resources.getDimensionPixelSize(R.dimen.space_xs);
            float x = gap + padding + 1.5f * target;
            float y = location[1] - gap - padding - target / 2f;
            for (boolean cancel : new boolean[]{false, true}) {
                long down = SystemClock.uptimeMillis();
                send(down, MotionEvent.ACTION_DOWN, location[0] + target / 2f, location[1] + target / 2f);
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

    private static int dpToPx(Context context, float dp) {
        return Math.round(dp * context.getResources().getDisplayMetrics().density);
    }

    private static View measurePost(Locale locale, float fontScale, int widthDp) {
        Context app = ApplicationProvider.getApplicationContext();
        Configuration config = new Configuration(app.getResources().getConfiguration());
        config.setLocales(new LocaleList(locale));
        config.orientation = Configuration.ORIENTATION_PORTRAIT;
        config.screenWidthDp = widthDp;
        config.densityDpi = DisplayMetrics.DENSITY_DEFAULT;
        config.fontScale = fontScale;
        Context context = new ContextThemeWrapper(app.createConfigurationContext(config),
                R.style.Theme_NexaChat_Views);
        int widthPx = dpToPx(context, widthDp);
        View post = LayoutInflater.from(context).inflate(R.layout.item_feed_post, null);
        TextView comments = post.findViewById(R.id.postComments);
        comments.setText(R.string.feed_comment_count_zero);
        post.measure(View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        post.layout(0, 0, widthPx, post.getMeasuredHeight());
        return post;
    }
}
