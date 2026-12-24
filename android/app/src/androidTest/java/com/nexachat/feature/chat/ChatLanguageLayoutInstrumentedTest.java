package com.nexachat.feature.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import android.content.Context;
import android.content.res.Configuration;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.nexachat.R;
import com.nexachat.core.ui.theme.AppPalette;
import com.nexachat.data.model.ChatColor;
import org.junit.Test;
import org.junit.runner.RunWith;
@RunWith(AndroidJUnit4.class)
public final class ChatLanguageLayoutInstrumentedTest {
    @Test
    public void languageRowsWrapAtDoubleFontScaleWithoutLosingTheLastLine() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            Context app = ApplicationProvider.getApplicationContext();
            for (int mode : new int[] { Configuration.UI_MODE_NIGHT_NO, Configuration.UI_MODE_NIGHT_YES }) {
                Configuration config = new Configuration(app.getResources().getConfiguration());
                config.fontScale = 2f;
                config.uiMode = (config.uiMode & ~Configuration.UI_MODE_NIGHT_MASK) | mode;
                Context context = new ContextThemeWrapper(app.createConfigurationContext(config), R.style.Theme_NexaChat);
                AppPalette.apply(context, ChatColor.DEFAULT);
                FrameLayout parent = new FrameLayout(context);
                TextView row = (TextView) LayoutInflater.from(context).inflate(R.layout.item_chat_language, parent, false);
                parent.addView(row);
                float density = context.getResources().getDisplayMetrics().density;
                int width = Math.round(240 * density);
                for (String language : new String[] { "Tiếng Anh", "Tiếng Trung (Phồn thể)", "Portuguese (Brazil)" }) {
                    row.setText(language);
                    parent.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
                    parent.layout(0, 0, width, parent.getMeasuredHeight());
                    assertTrue(row.getHeight() >= Math.round(48 * density));
                    int last = row.getLineCount() - 1;
                    assertEquals(language.length(), row.getLayout().getLineEnd(last));
                    assertEquals(0, row.getLayout().getEllipsisCount(last));
                    assertTrue(row.getLayout().getLineBottom(last) <= row.getHeight()
                            - row.getCompoundPaddingTop() - row.getCompoundPaddingBottom());
                }
            }
        });
    }
}
