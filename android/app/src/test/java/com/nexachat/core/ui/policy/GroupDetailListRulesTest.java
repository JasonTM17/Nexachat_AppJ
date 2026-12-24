package com.nexachat.core.ui.policy;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import org.junit.Test;
public final class GroupDetailListRulesTest {

    @Test
    public void showLoadError_whenTheLoadFailedAndTheListIsEmpty() {
        assertTrue(GroupDetailListRules.showLoadError(false, true, true));
    }

    @Test
    public void showLoadError_notWhileLoadingOrWhenMembersExist() {
        assertFalse(GroupDetailListRules.showLoadError(true, true, true));
        assertFalse(GroupDetailListRules.showLoadError(false, false, true));
        assertFalse(GroupDetailListRules.showLoadError(false, true, false));
    }

    @Test
    public void showAddMemberEmptyState_onlyAfterTheContactsLoadFinished() {
        assertFalse(GroupDetailListRules.showAddMemberEmptyState(false, true));
        assertFalse(GroupDetailListRules.showAddMemberEmptyState(false, false));
        assertTrue(GroupDetailListRules.showAddMemberEmptyState(true, true));
        assertFalse(GroupDetailListRules.showAddMemberEmptyState(true, false));
    }
}
