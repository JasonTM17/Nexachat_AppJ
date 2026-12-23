package com.nexachat.feature.auth;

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
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public final class AuthModeLabelsInstrumentedTest {

    @Test
    public void phoneRendersBothModeLabelsAtLargeText() throws Exception {
        onUiThread(() -> {
            for (Locale locale : new Locale[] {Locale.forLanguageTag("vi"), Locale.ENGLISH}) {
                for (int theme : new int[] {Configuration.UI_MODE_NIGHT_YES, Configuration.UI_MODE_NIGHT_NO}) {
                    assertModeSwitches(locale, theme, 320, 2f);
                }
            }
        });
    }

    @Test
    public void tabletUsesOneLineForBothModeLabelsAtNormalText() throws Exception {
        onUiThread(() -> {
            for (Locale locale : new Locale[] {Locale.forLanguageTag("vi"), Locale.ENGLISH}) {
                assertModeSwitches(locale, Configuration.UI_MODE_NIGHT_NO, 800, 1f);
            }
        });
    }

    private static void onUiThread(Runnable action) throws Exception {
        FutureTask<Void> task = new FutureTask<>(action, null);
        InstrumentationRegistry.getInstrumentation().runOnMainSync(task);
        task.get();
    }

    private static void assertModeSwitches(Locale locale, int theme, int width, float fontScale) {
        Context application = ApplicationProvider.getApplicationContext();
        Configuration config = new Configuration(application.getResources().getConfiguration());
        config.setLocales(new LocaleList(locale));
        config.uiMode = (config.uiMode & ~Configuration.UI_MODE_NIGHT_MASK) | theme;
        config.densityDpi = DisplayMetrics.DENSITY_DEFAULT;
        config.fontScale = fontScale;
        config.screenWidthDp = width;
        config.smallestScreenWidthDp = width;
        Context context = new ContextThemeWrapper(application.createConfigurationContext(config), R.style.Theme_NexaChat_Views);

        for (int layout : new int[] {R.layout.fragment_login, R.layout.fragment_register}) {
            View root = LayoutInflater.from(context).inflate(layout, null);
            root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY));
            root.layout(0, 0, width, 900);
            if (layout == R.layout.fragment_login) {
                TextView identifier = root.findViewById(R.id.identifierLabel);
                assertEquals(R.id.phoneInput, identifier.getLabelFor());
                assertUnclipped(identifier);
                TextView input = root.findViewById(R.id.phoneInput);
                int available = input.getWidth() - input.getCompoundPaddingLeft() - input.getCompoundPaddingRight();
                assertTrue("Phone example wraps underneath the keyboard",
                        input.getPaint().measureText(context.getString(R.string.auth_phone_placeholder)) <= available);
            }
            TextView login = root.findViewById(R.id.authModeLogin);
            TextView register = root.findViewById(R.id.authModeRegister);
            for (TextView button : new TextView[] {login, register}) {
                assertUnclipped(button);
                Layout label = button.getLayout();
                for (int line = 1; line < label.getLineCount(); line++) {
                    int start = label.getLineStart(line);
                    assertTrue("Word broken across lines in " + button.getText(),
                            Character.isWhitespace(label.getText().charAt(start - 1)));
                }
                assertTrue(button.getText() + " needs a 48dp touch target",
                        button.getHeight() >= 48 && button.getWidth() >= 48);
                if (fontScale == 1f) assertEquals(1, button.getLayout().getLineCount());
            }
            assertEquals("Segments should fill the same height", login.getHeight(), register.getHeight());
        }
    }

    private static void assertUnclipped(TextView view) {
        Layout layout = view.getLayout();
        assertNotNull(layout);
        CharSequence text = view.getText();
        for (int line = 0; line < layout.getLineCount(); line++) {
            assertEquals(text + " is ellipsized", 0, layout.getEllipsisCount(line));
        }
        assertEquals(text + " has hidden characters", text.length(), layout.getLineEnd(layout.getLineCount() - 1));
        assertTrue(text + " is vertically clipped",
                layout.getHeight() + view.getCompoundPaddingTop() + view.getCompoundPaddingBottom() <= view.getHeight());
    }
}
