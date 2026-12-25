package com.nexachat.call.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import android.content.Context;
import android.content.res.Configuration;
import android.os.LocaleList;
import android.util.DisplayMetrics;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.nexachat.R;
import java.util.Locale;
import org.junit.Test;
import org.junit.runner.RunWith;
import android.graphics.Rect;
@RunWith(AndroidJUnit4.class)
public final class CallE2eeBadgeInstrumentedTest {
    @Test
    public void e2eeBadgeFitsLargeTextInVoiceAndVideoHeaderLayouts() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            for (String language : new String[] {"en", "vi"}) {
                for (int theme : new int[] {Configuration.UI_MODE_NIGHT_NO,
                        Configuration.UI_MODE_NIGHT_YES}) {
                    check(language, theme, 320, 640);
                    check(language, theme, 640, 320);
                }
            }
        });
    }

    private static void check(String language, int theme, int width, int height) {
        Context app = ApplicationProvider.getApplicationContext();
        Configuration config = new Configuration(app.getResources().getConfiguration());
        config.setLocales(new LocaleList(Locale.forLanguageTag(language)));
        config.orientation = width < height
                ? Configuration.ORIENTATION_PORTRAIT : Configuration.ORIENTATION_LANDSCAPE;
        config.screenWidthDp = width;
        config.screenHeightDp = height;
        config.smallestScreenWidthDp = Math.min(width, height);
        config.densityDpi = DisplayMetrics.DENSITY_DEFAULT;
        config.fontScale = 2f;
        config.uiMode = (config.uiMode & ~Configuration.UI_MODE_NIGHT_MASK) | theme;
        Context context = new ContextThemeWrapper(
                app.createConfigurationContext(config), R.style.Theme_NexaChat_Call);
        View root = LayoutInflater.from(context).inflate(
                R.layout.activity_call, new FrameLayout(context), false);
        String variant = language + " " + theme + " " + width + "x" + height;

        TextView centerBadge = root.findViewById(R.id.call_e2ee_badge_center);
        TextView headerBadge = root.findViewById(R.id.call_e2ee_badge_header);
        View header = root.findViewById(R.id.call_video_header);
        View preview = root.findViewById(R.id.call_local_preview);
        assertEquals(variant + " center badge starts hidden", View.GONE, centerBadge.getVisibility());
        assertEquals(variant + " header badge starts hidden", View.GONE, headerBadge.getVisibility());

        String expected = context.getString(R.string.call_e2ee_badge, "B611-B473");
        // Voice/connecting layout: badge sits below the status/timer and above the dock.
        centerBadge.setText(expected);
        centerBadge.setVisibility(View.VISIBLE);
        measureAndLayout(root, width, height);
        assertEquals(variant + " badge text is complete",
                expected.length(), centerBadge.getLayout().getLineEnd(centerBadge.getLineCount() - 1));
        Rect center = boundsIn((ViewGroup) root, centerBadge);
        Rect dock = boundsIn((ViewGroup) root, root.findViewById(R.id.call_controls_row));
        assertTrue(variant + " center badge stays on screen horizontally: " + center,
                center.left >= 0 && center.right <= width);
        assertTrue(variant + " center badge sits above the controls dock: " + center + " vs " + dock,
                center.bottom <= dock.top);
        assertTrue(variant + " center badge leaves room for the dock inside the viewport",
                dock.bottom <= height || center.bottom <= height);

        // Active video-call header: badge lives inside the scrim and stays clear of the preview.
        centerBadge.setVisibility(View.GONE);
        header.setVisibility(View.VISIBLE);
        preview.setVisibility(View.VISIBLE);
        ((TextView) header.findViewById(R.id.call_video_peer_name)).setText(
                "Nguyễn Phương Linh và tên hiển thị rất dài");
        headerBadge.setText(expected);
        headerBadge.setVisibility(View.VISIBLE);
        measureAndLayout(root, width, height);
        assertEquals(variant + " header badge text is complete without truncation",
                expected.length(), headerBadge.getLayout().getLineEnd(headerBadge.getLineCount() - 1));
        Rect badge = boundsIn((ViewGroup) root, headerBadge);
        Rect previewBounds = boundsIn((ViewGroup) root, preview);
        assertTrue(variant + " header badge leaves a gap before the camera preview: "
                        + badge + " vs " + previewBounds,
                badge.right <= previewBounds.left - 12);
        assertTrue(variant + " header badge stays on screen: " + badge,
                badge.left >= 0 && badge.right <= width && badge.top >= 0 && badge.bottom <= height);
    }

    private static void measureAndLayout(View root, int width, int height) {
        root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        root.layout(0, 0, width, height);
    }

    private static Rect boundsIn(ViewGroup root, View view) {
        Rect bounds = new Rect(0, 0, view.getWidth(), view.getHeight());
        root.offsetDescendantRectToMyCoords(view, bounds);
        return bounds;
    }
}
