package com.nexachat.feature.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.res.Configuration;
import android.os.LocaleList;
import android.text.Layout;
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
import java.util.function.Consumer;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Exercise real Android text measurement at a narrow width with enlarged type. */
@RunWith(AndroidJUnit4.class)
public final class SocialActionsLayoutInstrumentedTest {
    private static final int WIDTH = 320;

    @Test
    public void groupActionFitsBelowScrollableContactsWithKeyboardHeight() throws Exception {
        forEachConfiguration(context -> {
            View root = LayoutInflater.from(context).inflate(R.layout.fragment_create_group, null);
            View form = root.findViewById(R.id.groupForm);
            form.setVisibility(View.VISIBLE);
            root.findViewById(R.id.memberPickerList).setMinimumHeight(1300);
            TextView action = root.findViewById(R.id.createButton);
            for (int count : new int[] {0, 1, 12}) {
                action.setText(context.getResources().getQuantityString(
                        R.plurals.group_create_selection, count, count));
                assertTrue(action.getText().toString().contains(Integer.toString(count)));
                measure(root, 400);
                assertReadable(action);
                assertTrue("Submit button falls below viewport", form.getTop() + action.getBottom() <= 400);
                assertTrue("No space left for contacts", action.getTop() >= 96);
            }
        });
    }

    @Test
    public void notificationActionFitsAndLeavesRoomForMessages() throws Exception {
        forEachConfiguration(context -> {
            View root = LayoutInflater.from(context).inflate(R.layout.fragment_activity, null);
            TextView action = root.findViewById(R.id.activityMarkAllRead);
            action.setVisibility(View.VISIBLE);
            measure(root, 560);
            assertReadable(action);
            assertTrue(root.findViewById(R.id.activityRefresh).getTop() >= action.getBottom());
        });
    }

    @Test
    public void profileSaveAndCancelAreBothReachable() throws Exception {
        forEachConfiguration(context -> {
            View root = LayoutInflater.from(context).inflate(R.layout.fragment_profile, null);
            root.findViewById(R.id.profileIdentity).setVisibility(View.VISIBLE);
            root.findViewById(R.id.nameActions).setVisibility(View.VISIBLE);
            root.findViewById(R.id.bioActions).setVisibility(View.VISIBLE);
            measure(root, 640);
            for (int id : new int[] {R.id.cancelName, R.id.saveName, R.id.cancelBio, R.id.saveBio}) {
                assertReadable(root.findViewById(id));
            }
        });
    }

    private static void measure(View root, int height) {
        root.measure(View.MeasureSpec.makeMeasureSpec(WIDTH, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        root.layout(0, 0, WIDTH, height);
    }

    private static void assertReadable(TextView button) {
        Layout layout = button.getLayout();
        String label = button.getText().toString();
        assertNotNull(label, layout);
        assertTrue(label + " needs a 48dp touch target", button.getWidth() >= 48 && button.getHeight() >= 48);
        assertTrue(label + " outside parent", button.getLeft() >= 0
                && button.getRight() <= ((View) button.getParent()).getWidth());
        for (int line = 0; line < layout.getLineCount(); line++) {
            assertEquals(label + " truncated", 0, layout.getEllipsisCount(line));
            assertTrue(label + " too wide", layout.getLineMax(line) <= layout.getWidth() + 1);
        }
        assertEquals(label + " missing text", label.length(), layout.getLineEnd(layout.getLineCount() - 1));
        assertTrue(label + " vertically clipped", layout.getHeight() + button.getCompoundPaddingTop()
                + button.getCompoundPaddingBottom() <= button.getHeight());
    }

    private static void forEachConfiguration(Consumer<Context> check) throws Exception {
        FutureTask<Void> task = new FutureTask<>(() -> {
            Context app = ApplicationProvider.getApplicationContext();
            for (String language : new String[] {"vi", "en"}) {
                for (int theme : new int[] {Configuration.UI_MODE_NIGHT_NO, Configuration.UI_MODE_NIGHT_YES}) {
                    Configuration config = new Configuration(app.getResources().getConfiguration());
                    config.setLocales(new LocaleList(Locale.forLanguageTag(language)));
                    config.uiMode = (config.uiMode & ~Configuration.UI_MODE_NIGHT_MASK) | theme;
                    config.densityDpi = DisplayMetrics.DENSITY_DEFAULT;
                    config.fontScale = 2f;
                    config.smallestScreenWidthDp = WIDTH;
                    config.screenWidthDp = WIDTH;
                    Context context = new ContextThemeWrapper(app.createConfigurationContext(config),
                            R.style.Theme_NexaChat_Views);
                    check.accept(context);
                }
            }
        }, null);
        InstrumentationRegistry.getInstrumentation().runOnMainSync(task);
        task.get();
    }
}
