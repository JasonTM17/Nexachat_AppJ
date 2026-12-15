package com.nexachat.feature.feed;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.res.Configuration;
import android.os.LocaleList;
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
            PostAdapter adapter = new PostAdapter(new PostAdapter.Listener() {
                @Override public void onOpenPost(FeedRepository.Post post) { }
                @Override public void onPostMenu(FeedRepository.Post post, View anchor) { }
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
            assertTrue(holder.react.isSelected());
            assertTrue(holder.react.isLongClickable());
            assertEquals(context.getString(R.string.feed_liked), holder.react.getText().toString());
            holder.react.performClick();
            assertEquals(List.of("👍"), taps);

            FeedRepository.Post noReactions = new FeedRepository.Post("post", author, "Test post",
                    null, null, 0, List.of(), true);
            adapter.submitList(null);
            adapter.submitList(List.of(noReactions));
            adapter.onBindViewHolder(holder, 0);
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
