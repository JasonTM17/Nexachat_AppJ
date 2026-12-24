package com.nexachat.summary.service;

import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import com.nexachat.summary.exception.SummaryProviderException;
import com.nexachat.summary.model.ProviderResult;
import com.nexachat.summary.model.SummaryActionItem;
import com.nexachat.summary.model.SummaryContent;
import com.nexachat.summary.model.SummaryFallbackReason;
import com.nexachat.summary.model.SummaryGeneration;
import com.nexachat.summary.model.SummaryItem;
import com.nexachat.summary.model.SummaryLanguage;
import com.nexachat.summary.model.SummaryMessage;
import com.nexachat.summary.model.SummaryWindow;
import com.nexachat.summary.support.SummaryComplexityAssessor;
public class SummaryProviderSelectorTest {

    @Test
    public void lackOfConsentAlwaysSelectsLocalAndUsesLocalCacheIdentity() {
        StubProvider local = new StubProvider("LOCAL");
        StubProvider llm = new StubProvider("LLM");
        SummaryProviderSelector selector = selector(local, llm, true, "test-only-key");
        PreparedSummaryProvider prepared = selector.prepare(false);

        SummaryGeneration result = selector.generate(prepared, window(), SummaryLanguage.EN);

        assertThat(prepared.cacheProvider()).isEqualTo("LOCAL");
        assertThat(llm.calls).isZero();
        assertThat(local.calls).isEqualTo(1);
        assertThat(result.generatedBy()).isEqualTo("LOCAL");
        assertThat(result.fallbackReason()).isEqualTo(SummaryFallbackReason.NO_CONSENT);
    }

    @Test
    public void missingOperatorConfigurationKeepsConsentedRequestLocal() {
        StubProvider local = new StubProvider("LOCAL");
        StubProvider llm = new StubProvider("LLM");
        SummaryProviderSelector selector = selector(local, llm, true, " ");
        PreparedSummaryProvider prepared = selector.prepare(true);

        SummaryGeneration result = selector.generate(prepared, window(), SummaryLanguage.EN);

        assertThat(prepared.cacheProvider()).isEqualTo("LOCAL");
        assertThat(llm.calls).isZero();
        assertThat(result.fallbackReason()).isEqualTo(SummaryFallbackReason.LLM_DISABLED);
    }

    @Test
    public void consentAndOperatorConfigurationAreBothRequiredToCallLlm() {
        StubProvider local = new StubProvider("LOCAL");
        StubProvider llm = new StubProvider("LLM");
        SummaryProviderSelector selector = selector(local, llm, true, "test-only-key");
        PreparedSummaryProvider prepared = selector.prepare(true);

        SummaryGeneration result = selector.generate(prepared, window(), SummaryLanguage.EN);

        assertThat(prepared.cacheProvider()).isEqualTo("LLM");
        assertThat(llm.calls).isEqualTo(1);
        assertThat(local.calls).isZero();
        assertThat(result.generatedBy()).isEqualTo("LLM");
        assertThat(result.fallbackReason()).isNull();
    }

    @Test
    public void providerTimeoutFallsBackToLocalWithTypedReason() {
        StubProvider local = new StubProvider("LOCAL");
        StubProvider llm = new StubProvider("LLM");
        llm.failure = new SummaryProviderException(SummaryFallbackReason.LLM_TIMEOUT);
        SummaryProviderSelector selector = selector(local, llm, true, "test-only-key");

        SummaryGeneration result = selector.generate(selector.prepare(true), window(), SummaryLanguage.EN);

        assertThat(llm.calls).isEqualTo(1);
        assertThat(local.calls).isEqualTo(1);
        assertThat(result.generatedBy()).isEqualTo("LOCAL");
        assertThat(result.fallbackReason()).isEqualTo(SummaryFallbackReason.LLM_TIMEOUT);
    }

    @Test
    public void invalidLlmCitationsFallBackToLocal() {
        StubProvider local = new StubProvider("LOCAL");
        StubProvider llm = new StubProvider("LLM");
        llm.invalidCitation = true;
        SummaryProviderSelector selector = selector(local, llm, true, "test-only-key");

        SummaryGeneration result = selector.generate(selector.prepare(true), window(), SummaryLanguage.EN);

        assertThat(result.generatedBy()).isEqualTo("LOCAL");
        assertThat(result.fallbackReason()).isEqualTo(SummaryFallbackReason.LLM_BAD_OUTPUT);
    }

    @Test
    public void localLlmEnabledAllowsRoutineWindowsToUseLlmProvider() {
        StubProvider local = new StubProvider("LOCAL");
        StubProvider llm = new StubProvider("LLM");
        SummaryProviderSelector selector = new SummaryProviderSelector(
                List.of(local, llm), "auto", false, "", true, new SummaryComplexityAssessor(12, 1500, 4));

        PreparedSummaryProvider prepared = selector.prepare(true, window(), false);
        assertThat(prepared.provider().id()).isEqualTo("LLM");
    }

    @Test
    public void requestedLanguageDifferentFromDetectedEscalatesRoutineWindowToLlm() {
        StubProvider local = new StubProvider("LOCAL");
        StubProvider llm = new StubProvider("LLM");
        SummaryProviderSelector selector = selector(local, llm, true, "test-only-key");

        PreparedSummaryProvider prepared =
                selector.prepare(true, vietnameseWindow(), false, SummaryLanguage.EN);

        assertThat(prepared.provider().id()).isEqualTo("LLM");
    }

    @Test
    public void autoOrMatchingRequestedLanguageKeepsRoutineWindowLocal() {
        StubProvider local = new StubProvider("LOCAL");
        StubProvider llm = new StubProvider("LLM");
        SummaryProviderSelector selector = selector(local, llm, true, "test-only-key");

        assertThat(selector.prepare(true, vietnameseWindow(), false, SummaryLanguage.AUTO)
                .provider().id()).isEqualTo("LOCAL");
        assertThat(selector.prepare(true, vietnameseWindow(), false, SummaryLanguage.VI)
                .provider().id()).isEqualTo("LOCAL");
        assertThat(llm.calls).isZero();
    }

    @Test
    void validatesOverviewBoundaryAndRejectsForeignOwnerWithLocalFallback() {
        StubProvider local = new StubProvider("LOCAL");
        SummaryWindow window = window();
        UUID cited = window.messages().get(0).id();
        SummaryContent exactOverview = new SummaryContent("a".repeat(400),
                List.of(new SummaryItem("A key point.", List.of(cited))),
                List.of(), List.of(), List.of(), List.of(), List.of());

        SummaryProviderSelector acceptedSelector = new SummaryProviderSelector(
                List.of(local, fixedProvider("LLM", exactOverview)), "auto", true, "test-only-key");
        SummaryGeneration accepted = acceptedSelector.generate(
                acceptedSelector.prepare(true), window, SummaryLanguage.EN);
        assertThat(accepted.generatedBy()).isEqualTo("LLM");

        SummaryContent overflowOverview = new SummaryContent("a".repeat(401),
                List.of(new SummaryItem("A key point.", List.of(cited))),
                List.of(), List.of(), List.of(), List.of(), List.of());
        SummaryProviderSelector overflowSelector = new SummaryProviderSelector(
                List.of(local, fixedProvider("LLM", overflowOverview)), "auto", true, "test-only-key");
        SummaryGeneration overflowed = overflowSelector.generate(
                overflowSelector.prepare(true), window, SummaryLanguage.EN);
        assertThat(overflowed.generatedBy()).isEqualTo("LOCAL");
        assertThat(overflowed.fallbackReason()).isEqualTo(SummaryFallbackReason.LLM_BAD_OUTPUT);

        SummaryContent foreignOwner = new SummaryContent("Valid overview.",
                List.of(), List.of(),
                List.of(new SummaryActionItem("Send notes", UUID.randomUUID(), null, List.of(cited))),
                List.of(), List.of(), List.of());
        SummaryProviderSelector ownerSelector = new SummaryProviderSelector(
                List.of(local, fixedProvider("LLM", foreignOwner)), "auto", true, "test-only-key");
        SummaryGeneration ownerDegraded = ownerSelector.generate(
                ownerSelector.prepare(true), window, SummaryLanguage.EN);
        assertThat(ownerDegraded.generatedBy()).isEqualTo("LOCAL");
        assertThat(ownerDegraded.fallbackReason()).isEqualTo(SummaryFallbackReason.LLM_BAD_OUTPUT);
    }

    private static SummaryProviderSelector selector(
            StubProvider local, StubProvider llm, boolean enabled, String apiKey) {
        return new SummaryProviderSelector(List.of(local, llm), "auto", enabled, apiKey);
    }

    private static SummaryWindow vietnameseWindow() {
        UUID conversationId = UUID.randomUUID();
        UUID senderId = UUID.randomUUID();
        return new SummaryWindow(conversationId, 0, 0, List.of(
                new SummaryMessage(UUID.randomUUID(), 1, senderId, "Người gửi",
                        "Chốt lịch họp vào 9 giờ sáng thứ Năm tại phòng 402 nhé.", Instant.EPOCH, null),
                new SummaryMessage(UUID.randomUUID(), 2, senderId, "Người gửi",
                        "Hạn nộp báo cáo tổng kết là ngày 20/12.", Instant.EPOCH, null),
                new SummaryMessage(UUID.randomUUID(), 3, senderId, "Người gửi",
                        "Nhớ gửi qua email cho chị Hương.", Instant.EPOCH, null),
                new SummaryMessage(UUID.randomUUID(), 4, senderId, "Người gửi",
                        "Máy chiếu phòng họp đang hỏng rồi.", Instant.EPOCH, null),
                new SummaryMessage(UUID.randomUUID(), 5, senderId, "Người gửi",
                        "Mình đã báo anh Tuấn bên IT.", Instant.EPOCH, null)));
    }

    private static SummaryWindow window() {
        UUID conversationId = UUID.randomUUID();
        UUID senderId = UUID.randomUUID();
        return new SummaryWindow(conversationId, 0, 0, List.of(
                new SummaryMessage(UUID.randomUUID(), 1, senderId, "Sender", "First message", Instant.EPOCH, null),
                new SummaryMessage(UUID.randomUUID(), 2, senderId, "Sender", "Second message", Instant.EPOCH, null),
                new SummaryMessage(UUID.randomUUID(), 3, senderId, "Sender", "Third message", Instant.EPOCH, null),
                new SummaryMessage(UUID.randomUUID(), 4, senderId, "Sender", "Fourth message", Instant.EPOCH, null),
                new SummaryMessage(UUID.randomUUID(), 5, senderId, "Sender", "Fifth message", Instant.EPOCH, null)));
    }

    private static final class StubProvider implements SummaryProvider {

        private final String id;
        private int calls;
        private RuntimeException failure;
        private boolean invalidCitation;

        private StubProvider(String id) {
            this.id = id;
        }

        @Override
        public ProviderResult summarize(SummaryWindow window, SummaryLanguage language) {
            calls++;
            if (failure != null) {
                throw failure;
            }
            UUID citation = invalidCitation ? UUID.randomUUID() : window.messages().get(0).id();
            SummaryContent content = new SummaryContent(
                    "A concise overview.",
                    List.of(new SummaryItem("A key point.", List.of(citation))),
                    List.of(), List.of(), List.of(), List.of(), List.of());
            return new ProviderResult(content, SummaryLanguage.EN, null);
        }

        @Override
        public String id() {
            return id;
        }
    }

    private static SummaryProvider fixedProvider(String id, SummaryContent content) {
        return new SummaryProvider() {
            @Override
            public ProviderResult summarize(SummaryWindow window, SummaryLanguage language) {
                return new ProviderResult(content, SummaryLanguage.EN, null);
            }

            @Override
            public String id() {
                return id;
            }
        };
    }
}
