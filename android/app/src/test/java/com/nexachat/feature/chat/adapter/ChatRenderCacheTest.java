package com.nexachat.feature.chat.adapter;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.View;
import androidx.core.content.ContextCompat;
import com.nexachat.R;
import com.nexachat.core.ui.components.MessageGroupPosition;
import com.nexachat.data.model.ChatColor;
import com.nexachat.feature.chat.model.ChatBubbleRules;
import java.text.DateFormat;
import org.junit.Test;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;
/** Cache correctness for theme/night/config/account switches and shared value safety. */
public final class ChatRenderCacheTest {

    private static final int TEST_ATTR = 0x7f010001;

    private static final class Fixture {
        final Context context = mock(Context.class);
        final Resources resources = mock(Resources.class);
        final Resources.Theme theme = mock(Resources.Theme.class);
        final Configuration configuration = mock(Configuration.class);
        final DisplayMetrics metrics = mock(DisplayMetrics.class);

        Fixture() {
            configuration.uiMode = Configuration.UI_MODE_NIGHT_NO;
            configuration.densityDpi = 420;
            configuration.fontScale = 1f;
            metrics.density = 2.625f;
            when(context.getResources()).thenReturn(resources);
            when(context.getTheme()).thenReturn(theme);
            when(resources.getConfiguration()).thenReturn(configuration);
            when(resources.getDisplayMetrics()).thenReturn(metrics);
            try {
                when(theme.resolveAttribute(eq(TEST_ATTR), any(TypedValue.class), eq(true)))
                        .thenReturn(false);
            } catch (RuntimeException ignored) {
            }
        }
    }

    private static void stubThemeMiss(Resources.Theme theme, int attr) {
        when(theme.resolveAttribute(eq(attr), any(TypedValue.class), eq(true))).thenReturn(false);
    }

    @Test
    public void themeColorsResolveOnceWithinABucket() {
        Fixture f = new Fixture();
        stubThemeMiss(f.theme, TEST_ATTR);
        try (MockedConstruction<TypedValue> typedValues = mockConstruction(TypedValue.class);
             MockedStatic<ContextCompat> compat = mockStatic(ContextCompat.class);
             MockedStatic<ColorStateList> csl = mockStatic(ColorStateList.class)) {
            when(ContextCompat.getColor(any(Context.class), anyInt())).thenReturn(0xFF112233);
            ChatRenderCache cache = new ChatRenderCache();
            int first = cache.themeColor(f.context, TEST_ATTR);
            int second = cache.themeColor(f.context, TEST_ATTR);
            assertEquals(0xFF112233, first);
            assertEquals(first, second);
            verify(f.theme, times(1)).resolveAttribute(eq(TEST_ATTR), any(TypedValue.class), eq(true));
            assertEquals(1, typedValues.constructed().size());

            int colorFirst = cache.colorResource(f.context, R.color.bubble_other);
            int colorSecond = cache.colorResource(f.context, R.color.bubble_other);
            assertEquals(colorFirst, colorSecond);
            compat.verify(() -> ContextCompat.getColor(f.context, R.color.bubble_other), times(1));
            assertFalse(cache.isNight(f.context));
        }
    }

    @Test
    public void nightConfigDensityThemeAndResourceSwitchesDropCachedColors() {
        Fixture f = new Fixture();
        stubThemeColor(f.theme, TEST_ATTR, 0xFF112233);
        try (MockedConstruction<TypedValue> typedValues = mockConstruction(TypedValue.class);
             MockedStatic<ContextCompat> compat = mockStatic(ContextCompat.class);
             MockedStatic<ColorStateList> csl = mockStatic(ColorStateList.class)) {
            when(ContextCompat.getColor(any(Context.class), anyInt())).thenReturn(0xFF445566);
            ChatRenderCache cache = new ChatRenderCache();
            assertEquals(0xFF112233, cache.themeColor(f.context, TEST_ATTR));
            verify(f.theme, times(1)).resolveAttribute(eq(TEST_ATTR), any(TypedValue.class), eq(true));

            // Night mode flips through the same Resources object and must invalidate.
            f.configuration.uiMode = Configuration.UI_MODE_NIGHT_YES;
            assertTrue(cache.isNight(f.context));
            assertEquals(0xFF112233, cache.themeColor(f.context, TEST_ATTR));
            verify(f.theme, times(2)).resolveAttribute(eq(TEST_ATTR), any(TypedValue.class), eq(true));

            // Font scale / density configuration change invalidates.
            f.configuration.fontScale = 1.3f;
            cache.themeColor(f.context, TEST_ATTR);
            verify(f.theme, times(3)).resolveAttribute(eq(TEST_ATTR), any(TypedValue.class), eq(true));

            // A new theme instance invalidates.
            Resources.Theme secondTheme = mock(Resources.Theme.class);
            stubThemeColor(secondTheme, TEST_ATTR, 0xFF778899);
            when(f.context.getTheme()).thenReturn(secondTheme);
            assertEquals(0xFF778899, cache.themeColor(f.context, TEST_ATTR));
            verify(secondTheme, times(1)).resolveAttribute(eq(TEST_ATTR), any(TypedValue.class), eq(true));

            // A new Resources instance (config recreation) invalidates.
            Resources secondResources = mock(Resources.class);
            Configuration secondConfig = mock(Configuration.class);
            secondConfig.uiMode = Configuration.UI_MODE_NIGHT_NO;
            secondConfig.densityDpi = 480;
            secondConfig.fontScale = 1f;
            when(secondResources.getConfiguration()).thenReturn(secondConfig);
            when(secondResources.getDisplayMetrics()).thenReturn(f.metrics);
            when(f.context.getResources()).thenReturn(secondResources);
            int first = cache.colorResource(f.context, R.color.colorErrorContainer);
            int second = cache.colorResource(f.context, R.color.colorErrorContainer);
            assertEquals(first, second);
            compat.verify(() -> ContextCompat.getColor(f.context, R.color.colorErrorContainer), times(1));

            cache.invalidate();
            cache.colorResource(f.context, R.color.colorErrorContainer);
            compat.verify(() -> ContextCompat.getColor(f.context, R.color.colorErrorContainer), times(2));
        }
    }

    private static void stubThemeColor(Resources.Theme theme, int attr, int argb) {
        when(theme.resolveAttribute(eq(attr), any(TypedValue.class), eq(true))).thenAnswer(inv -> {
            TypedValue value = inv.getArgument(1);
            value.resourceId = 0;
            value.data = argb;
            return true;
        });
    }

    @Test
    public void colorStateListsAreReusedImmutableValues() {
        Fixture f = new Fixture();
        ColorStateList listOne = mock(ColorStateList.class);
        ColorStateList listTwo = mock(ColorStateList.class);
        try (MockedConstruction<TypedValue> typedValues = mockConstruction(TypedValue.class);
             MockedStatic<ColorStateList> csl = mockStatic(ColorStateList.class)) {
            when(ColorStateList.valueOf(anyInt()))
                    .thenAnswer(inv -> (int) inv.getArgument(0) == 0xFF102030 ? listOne : listTwo);
            ChatRenderCache cache = new ChatRenderCache();
            ColorStateList first = cache.colorStateList(0xFF102030);
            ColorStateList second = cache.colorStateList(0xFF102030);
            assertSame(first, second);
            assertNotSame(first, cache.colorStateList(0xFF102031));
            csl.verify(() -> ColorStateList.valueOf(0xFF102030), times(1));
            csl.verify(() -> ColorStateList.valueOf(0xFF102031), times(1));
        }
    }

    @Test
    public void bubbleRadiiAreCachedPerBucketAndNeverMutated() {
        Fixture f = new Fixture();
        try (MockedConstruction<TypedValue> typedValues = mockConstruction(TypedValue.class)) {
            ChatRenderCache cache = new ChatRenderCache();
            float[] first = cache.bubbleRadii(
                    f.context, MessageGroupPosition.FIRST, true, 24f, 8f, 5f);
            float[] second = cache.bubbleRadii(
                    f.context, MessageGroupPosition.FIRST, true, 24f, 8f, 5f);
            assertSame("same position and tail share one immutable radii array", first, second);
            assertArrayEquals(new float[] {24f, 24f, 24f, 24f, 8f, 8f, 24f, 24f}, first, 0.001f);
            float[] otherTail = cache.bubbleRadii(
                    f.context, MessageGroupPosition.FIRST, false, 24f, 8f, 5f);
            assertNotSame(first, otherTail);
            assertArrayEquals("incoming tail merges the bottom-left corner",
                    new float[] {24f, 24f, 24f, 24f, 24f, 24f, 8f, 8f}, otherTail, 0.001f);
            // LAST carries the subtler tail corner on the sender side (bottom-right for LTR own).
            assertArrayEquals(new float[] {24f, 24f, 8f, 8f, 5f, 5f, 24f, 24f},
                    cache.bubbleRadii(f.context, MessageGroupPosition.LAST, true, 24f, 8f, 5f), 0.001f);
            assertArrayEquals(new float[] {24f, 24f, 24f, 24f, 24f, 24f, 5f, 5f},
                    cache.bubbleRadii(f.context, MessageGroupPosition.SINGLE, false, 24f, 8f, 5f), 0.001f);

            f.configuration.uiMode = Configuration.UI_MODE_NIGHT_YES;
            float[] afterConfig = cache.bubbleRadii(
                    f.context, MessageGroupPosition.FIRST, true, 24f, 8f, 5f);
            assertNotSame("config change drops cached radii", first, afterConfig);
            assertArrayEquals(first, afterConfig, 0.001f);
            assertArrayEquals("reading the cached array again stays intact",
                    new float[] {24f, 24f, 24f, 24f, 8f, 8f, 24f, 24f}, second, 0.001f);
        }
    }

    @Test
    public void rowDrawablesArePerRowWhileTypefacesAreCachedPerRow() {
        View rootOne = mock(View.class);
        View rootTwo = mock(View.class);
        for (View root : new View[] {rootOne, rootTwo}) {
            when(root.getTag(anyInt())).thenReturn(null);
            when(root.findViewById(anyInt())).thenReturn(null);
        }
        try (MockedConstruction<GradientDrawable> drawables =
                     mockConstruction(GradientDrawable.class)) {
            MessageRowViews first = MessageRowViews.of(rootOne);
            GradientDrawable shapeOne = first.bubbleShape();
            assertSame("one row reuses its own shape drawable", shapeOne, first.bubbleShape());
            MessageRowViews second = MessageRowViews.of(rootTwo);
            GradientDrawable shapeTwo = second.bubbleShape();
            assertNotSame("separate rows must never share a mutable drawable", shapeOne, shapeTwo);
            assertEquals(2, drawables.constructed().size());
        }

        Typeface base = mock(Typeface.class);
        Typeface italic = mock(Typeface.class);
        try (MockedStatic<Typeface> typefaces = mockStatic(Typeface.class)) {
            when(Typeface.create(base, Typeface.ITALIC)).thenReturn(italic);
            MessageRowViews views = MessageRowViews.of(mockRoot());
            assertSame(italic, views.italicTypefaceFor(base));
            assertSame("a second bind reuses the cached italic typeface",
                    italic, views.italicTypefaceFor(base));
            typefaces.verify(() -> Typeface.create(base, Typeface.ITALIC), times(1));
        }
    }

    @Test
    public void binderAccountAndChatColorChangesInvalidateThemeCache() {
        Fixture f = new Fixture();
        try (MockedConstruction<TypedValue> typedValues = mockConstruction(TypedValue.class);
             MockedStatic<ContextCompat> compat = mockStatic(ContextCompat.class);
             MockedStatic<ColorStateList> csl = mockStatic(ColorStateList.class)) {
            when(ContextCompat.getColor(any(Context.class), anyInt())).thenReturn(0xFF112233);
            MessageBubbleBinder binder = new MessageBubbleBinder(mock(DateFormat.class), null, null);
            ChatRenderCache cache = binder.renderCacheForTest();
            cache.colorResource(f.context, R.color.bubble_other);
            cache.colorResource(f.context, R.color.bubble_other);
            compat.verify(() -> ContextCompat.getColor(f.context, R.color.bubble_other), times(1));

            binder.setCurrentUserId("account-2");
            cache.colorResource(f.context, R.color.bubble_other);
            compat.verify(() -> ContextCompat.getColor(f.context, R.color.bubble_other), times(2));

            binder.setChatColor(ChatColor.BLUE);
            cache.colorResource(f.context, R.color.bubble_other);
            compat.verify(() -> ContextCompat.getColor(f.context, R.color.bubble_other), times(3));
        }
    }

    private static View mockRoot() {
        View root = mock(View.class);
        when(root.getTag(anyInt())).thenReturn(null);
        when(root.findViewById(anyInt())).thenReturn(null);
        return root;
    }
}
