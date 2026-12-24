package com.nexachat.feature.contacts;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import android.content.Context;
import android.content.res.Configuration;
import android.os.LocaleList;
import android.text.Layout;
import android.util.DisplayMetrics;
import android.view.ContextThemeWrapper;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;
import androidx.core.view.ViewCompat;
import androidx.recyclerview.widget.RecyclerView;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.nexachat.R;
import com.nexachat.feature.contacts.adapter.ContactListAdapter;
import java.util.Collections;
import java.util.Locale;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import com.nexachat.feature.contacts.model.ContactSections;
@RunWith(AndroidJUnit4.class)
public final class ContactSectionLabelInstrumentedTest {
    @Test
    public void sectionLetterFitsAtNormalTextSize() throws Exception {
        assertSectionLettersFit(1f, Locale.ENGLISH, Configuration.UI_MODE_NIGHT_NO);
    }

    @Test
    public void sectionLetterFitsAtLargeTextSize() throws Exception {
        assertSectionLettersFit(2f, Locale.forLanguageTag("vi"), Configuration.UI_MODE_NIGHT_YES);
    }

    private static void assertSectionLettersFit(float fontScale, Locale locale, int nightMode)
            throws Exception {
        FutureTask<Void> check = new FutureTask<>(() -> {
            Context app = ApplicationProvider.getApplicationContext();
            Configuration config = new Configuration(app.getResources().getConfiguration());
            config.setLocales(new LocaleList(locale));
            config.screenWidthDp = 320;
            config.densityDpi = DisplayMetrics.DENSITY_DEFAULT;
            config.fontScale = fontScale;
            config.uiMode = (config.uiMode & ~Configuration.UI_MODE_NIGHT_MASK) | nightMode;
            Context themed = new ContextThemeWrapper(app.createConfigurationContext(config),
                    R.style.Theme_NexaChat_Views);
            for (String letter : new String[] {"B", "W", "#"}) {
                ContactListAdapter adapter = new ContactListAdapter(ignored -> {});
                adapter.submitList(Collections.singletonList(new ContactSections.Row.Header(letter)));
                RecyclerView.ViewHolder holder = adapter.onCreateViewHolder(
                        new FrameLayout(themed), adapter.getItemViewType(0));
                adapter.onBindViewHolder(holder, 0);
                View header = holder.itemView;
                TextView label = header.findViewById(R.id.sectionLetter);
                assertEquals(letter, label.getText().toString());
                header.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
                header.layout(0, 0, 320, header.getMeasuredHeight());
                Layout text = label.getLayout();
                int availableHeight = label.getHeight()
                        - label.getCompoundPaddingTop() - label.getCompoundPaddingBottom();
                int availableWidth = label.getWidth()
                        - label.getCompoundPaddingLeft() - label.getCompoundPaddingRight();
                assertEquals(letter, 1, text.getLineCount());
                assertTrue(letter + " needs " + text.getHeight() + " px of height, has " + availableHeight,
                        text.getHeight() <= availableHeight);
                assertTrue(letter + " does not fit the badge width",
                        label.getPaint().measureText(letter) <= availableWidth);
                assertTrue(ViewCompat.isAccessibilityHeading(label));
            }
            return null;
        });
        InstrumentationRegistry.getInstrumentation().runOnMainSync(check);
        check.get(10, TimeUnit.SECONDS);
    }
}
