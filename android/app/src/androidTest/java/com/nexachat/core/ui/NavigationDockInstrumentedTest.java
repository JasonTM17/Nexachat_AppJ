package com.nexachat.core.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.navigation.NavigationBarView;
import com.nexachat.MainActivity;
import com.nexachat.R;
import com.nexachat.core.network.dto.UserDto;
import com.nexachat.core.ui.components.AvatarView;
import java.lang.reflect.Method;
import org.junit.Test;
import org.junit.runner.RunWith;
import com.nexachat.core.ui.activity.NexaHostActivity;
import com.nexachat.core.ui.theme.DockProfile;
@RunWith(AndroidJUnit4.class)
public final class NavigationDockInstrumentedTest {
    @Test public void profileIdentityIsClearedOnAccountSwitchAndLogout() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                AvatarView avatar = new AvatarView(activity);
                UserDto user = new UserDto("first", null, "Minh Anh");
                DockProfile.bind(avatar, "first", user);
                assertEquals(View.VISIBLE, avatar.getVisibility());
                assertEquals("Minh Anh", avatar.getContentDescription());
                DockProfile.bind(avatar, "second", user);
                assertEquals(View.GONE, avatar.getVisibility());
                assertEquals("", avatar.getContentDescription());
                DockProfile.bind(avatar, null, user);
                assertEquals(View.GONE, avatar.getVisibility());
            });
        }
    }

    @Test public void unreadBadgeAccessibilityDescriptionIncludesCountAndNeverReadsNull() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                BottomNavigationView dock = activity.findViewById(R.id.bottomNav);
                assertNotNull(dock);
                try {
                    Method render = NexaHostActivity.class.getDeclaredMethod(
                            "renderUnreadBadge", int.class);
                    render.setAccessible(true);
                    for (int count : new int[] {0, 5, 120}) {
                        render.invoke(activity, count);
                        View item = dock.findViewById(R.id.inboxFragment);
                        assertNotNull(item);
                        AccessibilityNodeInfo info = AccessibilityNodeInfo.obtain();
                        try {
                            Method init = item.getClass().getMethod(
                                    "onInitializeAccessibilityNodeInfo",
                                    AccessibilityNodeInfo.class);
                            init.setAccessible(true);
                            init.invoke(item, info);
                            String desc = info.getContentDescription() == null
                                    ? "" : info.getContentDescription().toString();
                            String text = info.getText() == null ? "" : info.getText().toString();
                            String combined = desc + " " + text;
                            assertFalse("TalkBack node must not read literal null: " + combined,
                                    combined.toLowerCase(java.util.Locale.ROOT).contains("null"));
                            if (count == 0) {
                                assertNull(dock.getBadge(R.id.inboxFragment));
                            } else {
                                assertNotNull(dock.getBadge(R.id.inboxFragment));
                                if (count <= 99) {
                                    assertTrue("badge description should mention unread count "
                                                    + count + ": " + combined,
                                            combined.contains(String.valueOf(count)));
                                } else {
                                    assertTrue("badge description should announce count or overflow (>99) text: "
                                                    + combined,
                                            combined.contains(String.valueOf(count)) || combined.contains("99"));
                                }
                            }
                        } finally {
                            info.recycle();
                        }
                    }
                    render.invoke(activity, 0);
                } catch (ReflectiveOperationException error) {
                    throw new AssertionError(error);
                }
            });
        }
    }

    @Test public void equalAccessibleTargetsRemainStableWithUnreadBadge() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                BottomNavigationView dock = activity.findViewById(R.id.bottomNav);
                assertEquals(NavigationBarView.LABEL_VISIBILITY_UNLABELED, dock.getLabelVisibilityMode());
                assertFalse(dock.isItemHorizontalTranslationEnabled());
                assertEquals(5, dock.getMenu().size());
                int selected = dock.getItemIconTintList().getColorForState(
                        new int[] {android.R.attr.state_enabled, android.R.attr.state_checked}, 0);
                int unselected = dock.getItemIconTintList().getColorForState(
                        new int[] {android.R.attr.state_enabled}, 0);
                int pill = androidx.core.content.ContextCompat.getColorStateList(
                        activity, R.color.dock_tab_surface).getColorForState(
                        new int[] {android.R.attr.state_checked}, 0);
                int surface = com.google.android.material.color.MaterialColors.getColor(
                        dock, com.google.android.material.R.attr.colorSurface);
                assertTrue("selected and unselected dock icons must differ", selected != unselected);
                assertTrue("selected dock icon must contrast with the pill",
                        androidx.core.graphics.ColorUtils.calculateContrast(selected, pill) >= 3);
                assertTrue("selected dock pill must contrast with the dock surface",
                        androidx.core.graphics.ColorUtils.calculateContrast(pill, surface) >= 3);
                float density = dock.getResources().getDisplayMetrics().density;
                int height = Math.round(64 * density);
                assertEquals(height, dock.getLayoutParams().height);
                dock.setVisibility(View.VISIBLE);
                dock.setOnItemSelectedListener(null);
                dock.setSelectedItemId(R.id.publicFeedFragment);
                dock.getOrCreateBadge(R.id.inboxFragment).setNumber(120);
                dock.getBadge(R.id.inboxFragment).setMaxNumber(99);
                for (int widthDp : new int[] {288, 343, 408}) {
                    int width = Math.round(widthDp * density);
                    dock.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
                    dock.layout(0, 0, width, height);
                    assertTrue(dock.getMenu().findItem(R.id.publicFeedFragment).isChecked());
                    int expected = (width - dock.getPaddingLeft() - dock.getPaddingRight()) / 5;
                    for (int index = 0; index < 5; index++) {
                        var entry = dock.getMenu().getItem(index);
                        View view = dock.findViewById(entry.getItemId());
                        assertTrue(view.isClickable());
                        assertEquals(entry.getTitle(), view.getContentDescription());
                        assertTrue(view.getHeight() >= Math.round(48 * density) - 1);
                        assertTrue(view.getWidth() >= Math.round(48 * density) - 1);
                        assertEquals(expected, view.getWidth(), 1);
                    }
                    if (androidx.test.platform.app.InstrumentationRegistry.getArguments()
                            .getString("captureDock", "false").equals("true")) {
                        capture(dock, widthDp);
                    }
                }
            });
        }
    }

    private static void capture(BottomNavigationView dock, int widthDp) {
        var bitmap = android.graphics.Bitmap.createBitmap(dock.getWidth(), dock.getHeight(),
                android.graphics.Bitmap.Config.ARGB_8888);
        dock.draw(new android.graphics.Canvas(bitmap));
        var file = new java.io.File(dock.getContext().getCacheDir(), "dock-" + widthDp + ".png");
        try (var output = new java.io.FileOutputStream(file)) {
            assertTrue(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output));
        } catch (java.io.IOException error) {
            throw new AssertionError(error);
        } finally {
            bitmap.recycle();
        }
    }
}
