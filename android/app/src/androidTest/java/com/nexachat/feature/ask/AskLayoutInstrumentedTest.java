package com.nexachat.feature.ask;

import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.res.Configuration;
import android.util.DisplayMetrics;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.nexachat.R;
import java.util.Locale;
import java.util.concurrent.FutureTask;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public final class AskLayoutInstrumentedTest {
    private static View measure(int layout, int visible, int width, int height, String language)
            throws Exception {
        FutureTask<View> task = new FutureTask<>(() -> measureOnMain(layout, visible, width, height, language));
        InstrumentationRegistry.getInstrumentation().runOnMainSync(task);
        return task.get();
    }

    private static View measureOnMain(int layout, int visible, int width, int height, String language) {
        Context app = ApplicationProvider.getApplicationContext();
        Configuration config = new Configuration(app.getResources().getConfiguration());
        config.setLocale(Locale.forLanguageTag(language));
        config.fontScale = 2f;
        config.densityDpi = DisplayMetrics.DENSITY_DEFAULT;
        Context themed = new ContextThemeWrapper(
                app.createConfigurationContext(config), R.style.Theme_NexaChat);
        View root = LayoutInflater.from(themed).inflate(layout, new FrameLayout(themed), false);
        root.findViewById(visible).setVisibility(View.VISIBLE);
        root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height,
                        height == 0 ? View.MeasureSpec.UNSPECIFIED : View.MeasureSpec.EXACTLY));
        root.layout(0, 0, width, root.getMeasuredHeight());
        return root;
    }

    @Test
    public void answerActionsFitInsideNarrowCardAtLargeType() throws Exception {
        for (String language : new String[]{"vi", "en"}) {
            View turn = measure(R.layout.item_ask_turn, R.id.askTurnAnswerCard, 288, 0, language);
            for (int id : new int[]{R.id.askCopyButton, R.id.askShareButton,
                    R.id.askRegenerateButton, R.id.askFeedbackUp, R.id.askFeedbackDown}) {
                View action = turn.findViewById(id);
                View row = (View) action.getParent();
                String label = action.getContentDescription().toString();
                assertTrue(label, !label.isBlank() && action.getWidth() >= 48 && action.getHeight() >= 48);
                assertTrue(label, action.getLeft() >= 0 && action.getRight() <= row.getWidth());
            }
        }
    }

    @Test
    public void threadHeaderLeavesSpaceForAnswerAtLargeType() throws Exception {
        for (String language : new String[]{"vi", "en"}) {
            View sheet = measure(R.layout.bottom_sheet_ask_chat, R.id.askNewThread, 320, 480, language);
            TextView title = sheet.findViewById(R.id.askTitle);
            assertTrue(language, title.getWidth() >= 144 && title.getLineCount() <= 2);
            assertTrue(language, sheet.findViewById(R.id.askContentScroll).getHeight() >= 180);
        }
    }
}
