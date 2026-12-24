package com.nexachat.core.ui.policy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import com.nexachat.R;
import org.junit.Test;
public final class NotificationNavigationPolicyTest {

    @Test
    public void activityAndShortsRelaunchWithInclusivePopUpAndSingleTop() {
        for (int id : new int[]{R.id.activityFragment, R.id.shortVideoFragment}) {
            assertTrue(NotificationNavigationPolicy.singleTop(id));
            assertEquals(id, NotificationNavigationPolicy.popUpToInclusive(id));
        }
    }

    @Test
    public void otherDestinationsKeepTheirNormalNavigation() {
        for (int id : new int[]{
                R.id.chatFragment, R.id.inboxFragment, R.id.contactsFragment,
                R.id.publicFeedFragment, R.id.postDetailFragment}) {
            assertFalse(NotificationNavigationPolicy.singleTop(id));
            assertEquals(0, NotificationNavigationPolicy.popUpToInclusive(id));
        }
    }
}
