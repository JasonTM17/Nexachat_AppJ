package com.nexachat.feature.feed;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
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
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Locale;
import org.junit.Test;
import org.junit.runner.RunWith;
import com.nexachat.feature.feed.ui.ShortVideoCaptionView;
import com.nexachat.feature.feed.ui.ShortVideoDetailsView;
@RunWith(AndroidJUnit4.class)
public final class ShortVideoDetailsViewInstrumentedTest {
    @Test
    public void disclosureFitsTwoLinesAndResetsOnlyWhenClipChanges() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            for (Locale locale : new Locale[]{Locale.ENGLISH, Locale.forLanguageTag("vi")}) {
                for (float scale : new float[]{1f, 2f}) {
                    FragmentShortVideoBinding binding = bindAtTextSize(locale, scale);
                    ShortVideoCaptionView caption = binding.clipCaption;
                    ShortVideoDetailsView details = binding.clipDetails;
                    String body = "Cuối tuần đi đâu? 👩‍👩‍👦 🌸 Cùng khám phá Đà Lạt!\n".repeat(15);
                    String more = locale.equals(Locale.ENGLISH) ? "Show more" : "Xem thêm";
                    String less = locale.equals(Locale.ENGLISH) ? "Show less" : "Thu gọn";
                    binding.clipAuthor.setText("NexaChat QA");
                    details.setTextPreviewHeight(binding.clipAuthor, caption);
                    caption.bind("a", body, details);
                    measureDetails(details);
                    assertEquals(2, caption.getLineCount());
                    String preview = caption.getText().toString();
                    boolean ellipsisEnd = preview.endsWith("…\u00a0" + more);
                    boolean punctEnd = preview.endsWith("\u00a0" + more);
                    assertTrue(preview, ellipsisEnd || punctEnd);
                    String suffix = ellipsisEnd ? "…\u00a0" + more : "\u00a0" + more;
                    String shownPrefix = preview.substring(0, preview.length() - suffix.length());
                    char lastShown = shownPrefix.charAt(shownPrefix.length() - 1);
                    boolean prefixEndsSentence = lastShown == '.' || lastShown == '…'
                            || lastShown == '!' || lastShown == '?';
                    if (ellipsisEnd) {
                        assertFalse("no doubled ellipsis before Show more: " + preview,
                                prefixEndsSentence);
                    } else {
                        assertTrue("punctuation-ending prefix keeps just a spacer: " + preview,
                                prefixEndsSentence);
                    }
                    assertEquals(1, caption.getLayout().getLineForOffset(preview.lastIndexOf(more)));
                    capture(details, locale.getLanguage() + "-" + scale + "-preview");
                    assertTrue(caption.isFocusable() && caption.performClick());
                    caption.bind("a", body, details);
                    measureDetails(details);
                    assertEquals(body + "  " + less, caption.getText().toString());
                    assertTrue(details.canScrollVertically(1));
                    details.scrollTo(0, caption.getBottom());
                    assertFalse(details.canScrollVertically(1));
                    capture(details, locale.getLanguage() + "-" + scale + "-full");
                    assertTrue(caption.performClick());
                    measureDetails(details);
                    assertEquals(preview, caption.getText().toString());
                    assertEquals(0, details.getScrollY());
                    assertTrue(caption.performClick());
                    caption.bind("b", body, details);
                    measureDetails(details);
                    assertEquals(preview, caption.getText().toString());
                    caption.bind("c", "Video 🎵", details);
                    measureDetails(details);
                    assertEquals("Video 🎵", caption.getText().toString());
                    assertFalse(caption.isClickable() || caption.isFocusable());
                    caption.bind(null, null, details);
                    assertEquals(View.GONE, caption.getVisibility());
                }
            }
        });
    }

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
    public void longAuthorRemainsReadableAtDoubleFontSize() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            FragmentShortVideoBinding binding = bindAtLargeTextSize(Locale.forLanguageTag("vi"));
            binding.clipAuthor.setText("Người đăng\nNexaChat\nNhóm cộng đồng\nĐà Lạt\nViệt Nam");
            binding.clipCaption.setText("Video");
            binding.clipDetails.setTextPreviewHeight(binding.clipAuthor, binding.clipCaption);
            measureDetails(binding.clipDetails);
            assertTrue(binding.clipAuthor.getLineCount() >= 5);
            assertTrue(binding.clipDetails.canScrollVertically(1));
            binding.clipDetails.scrollTo(0, binding.clipCaption.getBottom());
            assertFalse(binding.clipDetails.canScrollVertically(1));
            assertTrue(binding.clipAuthor.getBottom() <= binding.clipDetails.getScrollY()
                    + binding.clipDetails.getHeight());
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
        return bindAtTextSize(locale, 2f);
    }

    private static FragmentShortVideoBinding bindAtTextSize(Locale locale, float scale) {
        Context app = ApplicationProvider.getApplicationContext();
        Configuration config = new Configuration(app.getResources().getConfiguration());
        config.setLocales(new LocaleList(locale));
        config.orientation = Configuration.ORIENTATION_PORTRAIT;
        config.screenWidthDp = 320;
        config.screenHeightDp = 660;
        config.smallestScreenWidthDp = 320;
        config.densityDpi = DisplayMetrics.DENSITY_DEFAULT;
        config.fontScale = scale;
        Context context = new ContextThemeWrapper(app.createConfigurationContext(config), R.style.Theme_NexaChat_Views);
        return FragmentShortVideoBinding.inflate(LayoutInflater.from(context));
    }

    private static void capture(ShortVideoDetailsView details, String name) {
        if (!"true".equals(InstrumentationRegistry.getArguments().getString("captureShorts"))) return;
        Bitmap bitmap = Bitmap.createBitmap(details.getWidth(), details.getHeight(), Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        canvas.drawColor(details.getContext().getColor(R.color.nexa_short_video_surface));
        canvas.translate(0, -details.getScrollY());
        details.draw(canvas);
        File file = new File(details.getContext().getCacheDir(), "shorts-" + name + ".png");
        try (FileOutputStream output = new FileOutputStream(file)) {
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output));
        } catch (IOException error) {
            throw new AssertionError(error);
        } finally {
            bitmap.recycle();
        }
    }

    private static void measureDetails(ShortVideoDetailsView details) {
        int inset = details.getResources().getDimensionPixelSize(R.dimen.space_md);
        int width = 320 - 2 * inset;
        details.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        details.layout(0, 0, width, details.getMeasuredHeight());
    }
}
