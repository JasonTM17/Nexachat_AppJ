package com.nexachat.feature.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import android.os.Bundle;
import android.view.View;
import androidx.navigation.NavController;
import androidx.navigation.fragment.NavHostFragment;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.nexachat.MainActivity;
import com.nexachat.R;
import java.lang.reflect.Method;
import org.junit.Test;
import org.junit.runner.RunWith;
import com.nexachat.feature.chat.ui.ChatFragment;
@RunWith(AndroidJUnit4.class)
public final class ChatGroupHeaderNavigationInstrumentedTest {
    @Test
    public void rapidGroupHeaderActivationsOpenOneDestination() {
        String groupTitle = "Example group";
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                NavHostFragment host = (NavHostFragment) activity.getSupportFragmentManager()
                        .findFragmentById(R.id.nav_host);
                NavController nav = host.getNavController();
                Bundle args = new Bundle();
                args.putString("conversationId", "7b0c1f5e-1111-2222-3333-444455556666");
                nav.navigate(R.id.chatFragment, args);
                host.getChildFragmentManager().executePendingTransactions();
                ChatFragment chat = (ChatFragment) host.getChildFragmentManager().getPrimaryNavigationFragment();
                bindGroupHeader(chat, groupTitle);
                View toolbar = chat.requireView().findViewById(R.id.chatToolbar);
                assertEquals(groupTitle, toolbar.getContentDescription());
                assertTrue(toolbar.performClick());
                assertTrue(toolbar.performClick());
                assertEquals(R.id.groupDetailFragment, nav.getCurrentDestination().getId());
                assertTrue(nav.popBackStack());
                assertEquals("One Back must return to the original chat",
                        R.id.chatFragment, nav.getCurrentDestination().getId());
            });
        }
    }

    @Test
    public void unchangedHeaderDoesNotRequestLayoutDuringChatUpdates() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                NavHostFragment host = (NavHostFragment) activity.getSupportFragmentManager()
                        .findFragmentById(R.id.nav_host);
                Bundle args = new Bundle();
                args.putString("conversationId", "7b0c1f5e-1111-2222-3333-444455556666");
                host.getNavController().navigate(R.id.chatFragment, args);
                host.getChildFragmentManager().executePendingTransactions();
                ChatFragment chat = (ChatFragment) host.getChildFragmentManager().getPrimaryNavigationFragment();
                View root = chat.requireView();
                View toolbar = root.findViewById(R.id.chatToolbar);
                View avatar = root.findViewById(R.id.chatHeaderAvatar);

                render(chat);
                float density = root.getResources().getDisplayMetrics().density;
                int width = Math.round(320 * density);
                int height = Math.round(700 * density);
                int toolbarRequests = 0;
                int avatarRequests = 0;
                for (int update = 0; update < 6; update++) {
                    root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
                    root.layout(0, 0, width, height);
                    assertFalse("Toolbar starts the update with its layout complete", toolbar.isLayoutRequested());
                    boolean avatarVisible = avatar.isShown();
                    if (avatarVisible) {
                        assertFalse("Avatar starts the update with its layout complete", avatar.isLayoutRequested());
                    }
                    render(chat);
                    if (toolbar.isLayoutRequested()) toolbarRequests++;
                    if (avatarVisible && avatar.isLayoutRequested()) avatarRequests++;
                }
                assertEquals("Toolbar layout requests across six unchanged updates", 0, toolbarRequests);
                assertEquals("Avatar layout requests across six unchanged updates", 0, avatarRequests);
            });
        }
    }

    private static void render(ChatFragment chat) {
        try {
            Method render = ChatFragment.class.getDeclaredMethod("render");
            render.setAccessible(true);
            render.invoke(chat);
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError(failure);
        }
    }

    private static void bindGroupHeader(ChatFragment chat, String groupTitle) {
        try {
            Method bind = ChatFragment.class.getDeclaredMethod(
                    "bindGroupInfoShortcut", boolean.class, String.class);
            bind.setAccessible(true);
            bind.invoke(chat, true, groupTitle);
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError(failure);
        }
    }
}
