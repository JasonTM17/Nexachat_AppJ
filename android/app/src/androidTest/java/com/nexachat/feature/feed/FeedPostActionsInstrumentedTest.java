package com.nexachat.feature.feed;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.res.Configuration;
import android.os.LocaleList;
import android.util.DisplayMetrics;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.TextView;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.nexachat.R;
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
