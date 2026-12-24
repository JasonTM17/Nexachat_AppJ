package com.nexachat.core.ui.policy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import com.nexachat.summary.model.SummaryItem;
import com.nexachat.summary.model.SummaryError;
import com.nexachat.summary.model.SummaryLanguage;
import com.nexachat.summary.dto.SummaryResponse;
import com.nexachat.summary.model.SummaryScope;
import com.nexachat.summary.viewmodel.SummaryUiState;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import org.junit.Test;
public class SummaryUiRulesTest {

    @Test
    public void shouldShowBanner_returnsFalseWhenUnderMinUnread() {
        assertFalse(SummaryUiRules.shouldShowBanner(19, null, 100L));
        assertFalse(SummaryUiRules.shouldShowBanner(0, null, 100L));
    }

    @Test
    public void shouldShowBanner_returnsTrueWhenAtOrAboveMinUnreadAndNotDismissed() {
        assertTrue(SummaryUiRules.shouldShowBanner(20, null, 100L));
        assertTrue(SummaryUiRules.shouldShowBanner(50, null, 100L));
    }

    @Test
    public void shouldShowBanner_returnsFalseWhenDismissedForCurrentSeq() {
        assertFalse(SummaryUiRules.shouldShowBanner(25, 100L, 100L));
        assertFalse(SummaryUiRules.shouldShowBanner(25, 105L, 100L));
    }

    @Test
    public void shouldShowBanner_returnsTrueWhenNewMessagesArrivedAfterDismissal() {
        assertTrue(SummaryUiRules.shouldShowBanner(22, 100L, 101L));
        assertTrue(SummaryUiRules.shouldShowBanner(25, 100L, 120L));
    }

    @Test
    public void chatFragmentStoresDismissalWatermarkAcrossInboxEmissionsAndRecreation() throws Exception {
        java.nio.file.Path path = null;
        for (String prefix : new String[] {"", "android/app/", "app/"}) {
            java.nio.file.Path candidate = java.nio.file.Path.of(
                    prefix + "src/main/java/com/nexachat/feature/chat/ui/ChatFragment.java");
            if (java.nio.file.Files.isRegularFile(candidate)) {
                path = candidate;
                break;
            }
        }
        assertTrue("ChatFragment source located", path != null);
        String source = new String(java.nio.file.Files.readAllBytes(path),
                java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(source.contains("dismissedUnreadForSeq = lastSeq;"));
        assertTrue(source.contains("SummaryUiRules.shouldShowBanner(unread, dismissedUnreadForSeq, lastSeq)"));
        assertTrue(source.contains("outState.putLong(SAVED_UNREAD_DISMISSED_SEQ, dismissedUnreadForSeq)"));
        assertTrue(source.contains("dismissedUnreadForSeq = savedInstanceState.getLong(SAVED_UNREAD_DISMISSED_SEQ)"));
    }

    @Test
    public void isLlmGenerated_identifiesLlmCorrectly() {
        assertTrue(SummaryUiRules.isLlmGenerated("LLM"));
        assertTrue(SummaryUiRules.isLlmGenerated("llm"));
        assertFalse(SummaryUiRules.isLlmGenerated("LOCAL"));
        assertFalse(SummaryUiRules.isLlmGenerated(null));
        assertFalse(SummaryUiRules.isLlmGenerated(""));
    }

    @Test
    public void shouldShowEngineBadge_onlyWhenAnEngineIsNamed() {
        assertTrue(SummaryUiRules.shouldShowEngineBadge("LOCAL"));
        assertTrue(SummaryUiRules.shouldShowEngineBadge("LLM"));
        assertFalse(SummaryUiRules.shouldShowEngineBadge(null));
        assertFalse(SummaryUiRules.shouldShowEngineBadge(""));
        assertFalse(SummaryUiRules.shouldShowEngineBadge("  "));
    }

    @Test
    public void restoredSummaryMissing_whenIdleStillHoldsAnId() {
        assertTrue(SummaryUiRules.restoredSummaryMissing(SummaryUiState.Status.IDLE, "sum-1"));
        assertFalse(SummaryUiRules.restoredSummaryMissing(SummaryUiState.Status.IDLE, null));
        assertFalse(SummaryUiRules.restoredSummaryMissing(SummaryUiState.Status.IDLE, "  "));
        assertFalse(SummaryUiRules.restoredSummaryMissing(SummaryUiState.Status.LOADING, "sum-1"));
        assertFalse(SummaryUiRules.restoredSummaryMissing(SummaryUiState.Status.READY, "sum-1"));
    }

    @Test
    public void isCitationJumpable_resolvesOnlyWhenPresentInLocalSet() {
        Set<String> localIds = new HashSet<>();
        localIds.add("msg-1");
        localIds.add("msg-2");

        assertTrue(SummaryUiRules.isCitationJumpable("msg-1", localIds));
        assertTrue(SummaryUiRules.isCitationJumpable("msg-2", localIds));
        assertFalse(SummaryUiRules.isCitationJumpable("msg-3", localIds));
        assertFalse(SummaryUiRules.isCitationJumpable(null, localIds));
        assertFalse(SummaryUiRules.isCitationJumpable("msg-1", null));
    }

    @Test
    public void canShareOrCopy_returnsFalseWhenNotReadyOrSummaryNull() {
        assertFalse(SummaryUiRules.canShareOrCopy(SummaryUiState.Status.LOADING, null));
        assertFalse(SummaryUiRules.canShareOrCopy(SummaryUiState.Status.IDLE, null));
        assertFalse(SummaryUiRules.canShareOrCopy(SummaryUiState.Status.ERROR, null));
    }

    @Test
    public void canShareOrCopy_returnsTrueWhenHasContent() {
        SummaryResponse withOverview = new SummaryResponse(
                "s1", "c1", 1, 10, 10, SummaryLanguage.VI, "LOCAL", null, null, false,
                "2026-11-05T00:00:00Z", "Overview content", null, null, null, null, null, null
        );
        assertTrue(SummaryUiRules.canShareOrCopy(SummaryUiState.Status.READY, withOverview));

        SummaryResponse withKeyPoint = new SummaryResponse(
                "s2", "c1", 1, 10, 10, SummaryLanguage.VI, "LOCAL", null, null, false,
                "2026-11-05T00:00:00Z", "", Collections.singletonList(new SummaryItem("Point 1", Collections.singletonList("m1"))),
                null, null, null, null, null
        );
        assertTrue(SummaryUiRules.canShareOrCopy(SummaryUiState.Status.READY, withKeyPoint));
    }

    @Test
    public void canShareOrCopy_returnsFalseWhenEmptySummary() {
        SummaryResponse empty = new SummaryResponse(
                "s3", "c1", 1, 10, 10, SummaryLanguage.VI, "LOCAL", null, null, false,
                "2026-11-05T00:00:00Z", "   ", null, null, null, null, null, null
        );
        assertFalse(SummaryUiRules.canShareOrCopy(SummaryUiState.Status.READY, empty));
    }

    @Test
    public void getScopeResourceName_mapsAllScopes() {
        assertEquals("summary_scope_unread", SummaryUiRules.getScopeResourceName(SummaryScope.UNREAD));
        assertEquals("summary_scope_last_n", SummaryUiRules.getScopeResourceName(SummaryScope.LAST_N));
        assertEquals("summary_scope_today", SummaryUiRules.getScopeResourceName(SummaryScope.TODAY));
    }

    @Test
    public void footerYieldsSpaceToTheScopePromptButKeepsUsableActions() {
        assertFalse(SummaryUiRules.footerButtonState(
                false, SummaryError.TOO_FEW, false, SummaryUiState.Status.ERROR, null).hasActions());
        assertTrue(SummaryUiRules.footerButtonState(
                false, SummaryError.NETWORK, false, SummaryUiState.Status.ERROR, null).hasActions());
        assertTrue(SummaryUiRules.footerButtonState(
                false, null, true, SummaryUiState.Status.READY, minimalSummary("Ready")).hasActions());
    }

    @Test
    public void footerButtonState_disablesAllActionsWhileLoading() {
        SummaryUiRules.FooterButtonState state = SummaryUiRules.footerButtonState(
                true, null, false, SummaryUiState.Status.READY, minimalSummary("Overview"));
        assertFalse(state.regenerateEnabled);
        assertFalse(state.copyEnabled);
        assertFalse(state.shareEnabled);
    }

    @Test
    public void footerButtonState_keepsCopyAndShareDisabledOnError() {
        SummaryUiRules.FooterButtonState state = SummaryUiRules.footerButtonState(
                false, SummaryError.NETWORK, false, SummaryUiState.Status.ERROR, null);
        assertTrue(state.regenerateEnabled);
        assertFalse(state.copyEnabled);
        assertFalse(state.shareEnabled);
    }

    @Test
    public void footerDoesNotRegenerateWhenTheFailureRequiresWaitingOrADifferentAction() {
        for (SummaryError error : Set.of(SummaryError.TOO_FEW, SummaryError.NOT_MEMBER,
                SummaryError.E2EE_UNAVAILABLE, SummaryError.LOCAL_MODE_UNAVAILABLE)) {
            assertFalse(SummaryUiRules.footerButtonState(
                    false, error, false, SummaryUiState.Status.ERROR, null).regenerateEnabled);
        }
        assertFalse(SummaryUiRules.footerButtonState(
                false, SummaryError.RATE_LIMITED, true,
                SummaryUiState.Status.ERROR, null).regenerateEnabled);
        assertTrue(SummaryUiRules.footerButtonState(
                false, SummaryError.RATE_LIMITED, false,
                SummaryUiState.Status.ERROR, null).regenerateEnabled);
    }

    @Test
    public void footerButtonState_enablesCopyAndShareOnlyWhenReadyWithContent() {
        SummaryResponse withOverview = minimalSummary("Overview");
        SummaryUiRules.FooterButtonState ready = SummaryUiRules.footerButtonState(
                false, null, false, SummaryUiState.Status.READY, withOverview);
        assertTrue(ready.regenerateEnabled);
        assertTrue(ready.copyEnabled);
        assertTrue(ready.shareEnabled);

        SummaryResponse empty = minimalSummary("   ");
        SummaryUiRules.FooterButtonState emptyReady = SummaryUiRules.footerButtonState(
                false, null, false, SummaryUiState.Status.READY, empty);
        assertTrue(emptyReady.regenerateEnabled);
        assertFalse(emptyReady.copyEnabled);
        assertFalse(emptyReady.shareEnabled);
    }

    private static SummaryResponse minimalSummary(String overview) {
        return new SummaryResponse(
                "s1", "c1", 1, 10, 10, SummaryLanguage.VI, "LOCAL", null, null, false,
                "2026-11-05T00:00:00Z", overview, null, null, null, null, null, null
        );
    }
}
