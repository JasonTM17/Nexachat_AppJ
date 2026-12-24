package com.nexachat.feature.chat;

import org.junit.Test;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import com.nexachat.feature.chat.model.ChatEmptyPolicy;
public final class ChatEmptyStateContractTest {

    @Test
    public void trueEmptyIsDistinctFromLoadingErrorAndCachedRefresh() {
        assertTrue(ChatEmptyPolicy.showEmpty(false, false, false));
        assertFalse(ChatEmptyPolicy.showEmpty(true, false, false));
        assertFalse(ChatEmptyPolicy.showEmpty(false, true, false));
        assertFalse(ChatEmptyPolicy.showEmpty(false, false, true));
        assertTrue(ChatEmptyPolicy.showLoading(true, false, false));
        assertFalse(ChatEmptyPolicy.showLoading(true, false, true));
        assertFalse(ChatEmptyPolicy.showLoading(true, true, false));
        assertTrue(ChatEmptyPolicy.showError(true, false));
        assertFalse(ChatEmptyPolicy.showError(true, true));
        assertFalse(ChatEmptyPolicy.showError(false, false));
    }
}
