package com.nexachat.feature.ui;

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
public final class BoardFormActionsInstrumentedTest {
    @Test
    public void englishBoardFormActionsFitAtLargeTextSize() throws Exception {
        assertActionsFit(Locale.ENGLISH);
    }

    @Test
    public void vietnameseBoardFormActionsFitAtLargeTextSize() throws Exception {
        assertActionsFit(Locale.forLanguageTag("vi"));
    }

    private static void assertActionsFit(Locale locale) throws Exception {
        FutureTask<Void> check = new FutureTask<>(() -> {
            Context app = ApplicationProvider.getApplicationContext();
            Configuration config = new Configuration(app.getResources().getConfiguration());
            config.setLocales(new LocaleList(locale));
            config.orientation = Configuration.ORIENTATION_PORTRAIT;
            config.screenWidthDp = 320;
            config.densityDpi = DisplayMetrics.DENSITY_DEFAULT;
            config.fontScale = 2f;
            Context themed = new ContextThemeWrapper(app.createConfigurationContext(config),
                    R.style.Theme_NexaChat_Views);
            assertActionFit(themed, R.layout.sheet_create_poll, R.id.pollCreateSubmit);
            assertActionFit(themed, R.layout.sheet_reminder_editor, R.id.reminderEditorSave);
            return null;
        });
        InstrumentationRegistry.getInstrumentation().runOnMainSync(check);
        check.get(10, TimeUnit.SECONDS);
    }

    private static void assertActionFit(Context context, int layout, int actionId) {
        View root = LayoutInflater.from(context).inflate(layout, null);
        root.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(330, View.MeasureSpec.AT_MOST));
        root.layout(0, 0, 320, root.getMeasuredHeight());
        TextView action = root.findViewById(actionId);
        String label = action.getText().toString();
        int labelSpace = action.getWidth() - action.getCompoundPaddingLeft() - action.getCompoundPaddingRight();
        assertTrue(label, !label.isEmpty() && action.getPaint().measureText(label) <= labelSpace);
        assertTrue(action.getHeight() >= 48);
        assertEquals(label, 1, action.getLineCount());
        assertEquals(label, 0, action.getLayout().getEllipsisCount(0));
    }
}
