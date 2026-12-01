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
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.nexachat.R;
import com.nexachat.databinding.FragmentShortVideoBinding;
import java.util.Locale;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public final class ShortVideoDetailsViewInstrumentedTest {
    @Test
    public void compactPreviewShowsTwoLinesOfBothTextsAtLargeTextSize() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            for (Locale locale : new Locale[]{Locale.ENGLISH, Locale.forLanguageTag("vi")}) {
                FragmentShortVideoBinding binding = bindAtLargeTextSize(locale);
                binding.clipAuthor.setText("NexaChat QA\nPublisher PN610203");
                binding.clipCaption.setText(locale.equals(Locale.ENGLISH)
                        ? "Short video\nA caption with details"
                        : "Video ngắn\nMô tả có dấu");
                binding.clipDetails.setTextPreviewHeight(binding.clipAuthor, binding.clipCaption);
                measureDetails(binding.clipDetails);

                assertEquals(2, binding.clipAuthor.getLineCount());
                assertEquals(2, binding.clipCaption.getLineCount());
                assertEquals(binding.clipDetails.getHeight(), binding.clipDetails.getChildAt(0).getHeight());
                assertFalse(binding.clipDetails.canScrollVertically(1));
            }
        });
    }

    @Test
    public void longDetailsStayScrollableInsideTheCompactPreview() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            FragmentShortVideoBinding binding = bindAtLargeTextSize(Locale.forLanguageTag("vi"));
            binding.clipAuthor.setText("NexaChat QA\nPublisher PN610203");
            binding.clipCaption.setText("Mô tả dài\n".repeat(12));
            binding.clipDetails.setTextPreviewHeight(binding.clipAuthor, binding.clipCaption);
            measureDetails(binding.clipDetails);

            assertTrue(binding.clipDetails.canScrollVertically(1));
            assertTrue(binding.clipCaption.getBottom() > binding.clipDetails.getHeight());
            binding.clipDetails.scrollTo(0, binding.clipCaption.getBottom());
            assertEquals(binding.clipCaption.getBottom(),
                    binding.clipDetails.getScrollY() + binding.clipDetails.getHeight());
        });
    }

    private static FragmentShortVideoBinding bindAtLargeTextSize(Locale locale) {
        Context app = ApplicationProvider.getApplicationContext();
        Configuration config = new Configuration(app.getResources().getConfiguration());
        config.setLocales(new LocaleList(locale));
        config.orientation = Configuration.ORIENTATION_PORTRAIT;
        config.screenWidthDp = 320;
        config.screenHeightDp = 660;
        config.smallestScreenWidthDp = 320;
        config.densityDpi = DisplayMetrics.DENSITY_DEFAULT;
        config.fontScale = 2f;
        Context context = new ContextThemeWrapper(app.createConfigurationContext(config), R.style.Theme_NexaChat_Views);
        return FragmentShortVideoBinding.inflate(LayoutInflater.from(context));
    }

    private static void measureDetails(ShortVideoDetailsView details) {
        int inset = details.getResources().getDimensionPixelSize(R.dimen.space_md);
        int width = 320 - 2 * inset;
        details.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        details.layout(0, 0, width, details.getMeasuredHeight());
    }
}
