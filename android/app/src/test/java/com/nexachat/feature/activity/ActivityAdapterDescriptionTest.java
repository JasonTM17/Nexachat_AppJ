package com.nexachat.feature.activity;

import static org.junit.Assert.assertEquals;
import org.junit.Test;
import com.nexachat.feature.activity.adapter.ActivityAdapter;
public final class ActivityAdapterDescriptionTest {

    @Test
    public void rowDescriptionIncludesBodyTimeAndOnlyUnreadLabelWhenUnread() {
        assertEquals("Lan sent a friend request, 2m, Unread",
                ActivityAdapter.rowDescription("Lan sent a friend request", "2m", "Unread"));
        assertEquals("Lan sent a friend request, 2m",
                ActivityAdapter.rowDescription("Lan sent a friend request", "2m", null));
        assertEquals("Body", ActivityAdapter.rowDescription("Body", "", ""));
    }
}
