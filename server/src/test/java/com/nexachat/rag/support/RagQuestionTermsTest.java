package com.nexachat.rag.support;

import com.nexachat.summary.model.SummaryLanguage;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import com.nexachat.rag.model.RagMessage;
import com.nexachat.rag.model.RetrievalResult;
import com.nexachat.rag.model.ScoredMessage;
import com.nexachat.rag.service.RagRetrievalService;
public class RagQuestionTermsTest {

    @Test
    public void splitsLowerToUpperGluedTokensWithoutChangingPlainText() {
        assertThat(RagQuestionNormalizer.segmentedTokens("Việc nàyBuoi trinh dien"))
                .extracting(token -> token.folded())
                .containsExactly("viec", "nay", "buoi", "trinh", "dien");

        List<String> terms = RagQuestionTerms.contentTerms("Việc nàyBuoi", SummaryLanguage.VI);
        assertThat(terms).contains("viec", "buoi").doesNotContain("naybuoi");
    }

    @Test
    public void stripsDemonstrativeFramesAndCuesFromSalientTerms() {
        assertThat(RagQuestionTerms.answerTerms(
                "Việc nàyBuoi trinh dien bat dau luc may gio? dien ra khi nao?",
                SummaryLanguage.VI, 16, false))
                .contains("buoi", "trinh", "dien", "bat", "dau", "ra")
                .doesNotContain("viec", "naybuoi", "khi", "nao");
        assertThat(RagQuestionTerms.answerTerms(
                "Việc này diễn ra khi nào?", SummaryLanguage.VI, 16, false))
                .containsExactly("dien", "ra");
        assertThat(RagQuestionTerms.answerTerms(
                "Cái đó là gì?", SummaryLanguage.VI, 16, false)).isEmpty();
        assertThat(RagQuestionTerms.answerTerms(
                "Chuyện đó thì sao?", SummaryLanguage.VI, 16, false))
                .doesNotContain("chuyen");
        assertThat(RagQuestionTerms.answerTerms(
                "Điều này xảy ra lúc nào?", SummaryLanguage.VI, 16, false))
                .contains("xay", "ra");
        // A frame word without a demonstrative remains a content word.
        assertThat(RagQuestionTerms.answerTerms(
                "Có những việc gì cần làm?", SummaryLanguage.VI, 16, false))
                .contains("viec", "lam")
                .doesNotContain("can");
    }

    @Test
    public void expandsConservativeVietnameseShorthandOnlyOnWholeTokens() {
        assertThat(RagQuestionNormalizer.expandShorthand("ko dc mn ơi bn h vs j cx ntn"))
                .isEqualTo("khong duoc moi nguoi ơi bao nhieu gio voi gi cung nhu the nao");
        // Words containing a shorthand spelling are not rewritten.
        assertThat(RagQuestionNormalizer.expandShorthand("không khó, học hành"))
                .isEqualTo("không khó, học hành");
        assertThat(RagQuestionTerms.answerTerms(
                "buoi trinh dien bat dau luc may h? dien ra khi nao?",
                SummaryLanguage.VI, 16, false))
                .contains("buoi", "trinh", "dien", "bat", "dau", "ra");
        // Existing normalize() contract stays untouched.
        assertThat(RagQuestionNormalizer.normalize("Việc nàyBuoi")).isEqualTo("viec naybuoi");
    }

    @Test
    public void openRetrievalTermsAreCueClean() {
        assertThat(RagQuestionTerms.openTerms(
                "Việc này diễn ra khi nào?", SummaryLanguage.VI, 8))
                .containsExactly("dien", "ra");
        assertThat(RagQuestionTerms.openTerms(
                "Buổi trình diễn bắt đầu lúc mấy giờ? Diễn ra khi nào?", SummaryLanguage.VI, 8))
                .contains("buoi", "trinh", "dien", "bat", "dau", "ra")
                .doesNotContain("khi", "nao", "may");
        assertThat(RagQuestionTerms.openTerms(
                "When does the performance start?", SummaryLanguage.EN, 8))
                .contains("performance", "start")
                .doesNotContain("when", "does", "the");
    }

    @Test
    public void englishQueriesKeepOriginalTokensWithoutVietnameseShorthandExpansion() {
        assertThat(RagQuestionTerms.answerTerms("Hong Kong trip?", SummaryLanguage.EN, 16, false))
                .contains("hong", "kong", "trip")
                .doesNotContain("khong");
        assertThat(RagQuestionTerms.openTerms("Hong Kong trip?", SummaryLanguage.EN, 16))
                .contains("hong", "kong", "trip")
                .doesNotContain("khong");

        assertThat(RagQuestionTerms.answerTerms("Washington DC office?", SummaryLanguage.EN, 16, false))
                .contains("washington", "dc", "office")
                .doesNotContain("duoc");
        assertThat(RagQuestionTerms.openTerms("Washington DC office?", SummaryLanguage.EN, 16))
                .contains("washington", "dc")
                .doesNotContain("duoc");

        assertThat(RagQuestionTerms.answerTerms("Docker vs Kubernetes", SummaryLanguage.EN, 16, false))
                .contains("docker", "vs", "kubernetes")
                .doesNotContain("voi");
        assertThat(RagQuestionTerms.openTerms("Docker vs Kubernetes", SummaryLanguage.EN, 16))
                .contains("docker", "vs", "kubernetes")
                .doesNotContain("voi");

        assertThat(RagQuestionTerms.answerTerms("K-pop concert?", SummaryLanguage.EN, 16, false))
                .contains("pop", "concert")
                .doesNotContain("khong", "khong-pop");
        assertThat(RagQuestionTerms.openTerms("K-pop concert?", SummaryLanguage.EN, 16))
                .contains("pop", "concert")
                .doesNotContain("khong");
    }

    @Test
    public void prefilterAdmitsNaturalVenueAndTimeQuestionsAndStillRejectsUnrelated() {
        UUID conversationId = UUID.randomUUID();
        UUID sender = UUID.randomUUID();
        RagMessage fact = new RagMessage(UUID.randomUUID(), conversationId, 2, sender, "B",
                "Chốt rồi nha. Buổi trình diễn bắt đầu lúc 19h30 ngày 20/12 tại hội trường A.",
                Instant.parse("2026-12-19T10:00:00Z"), null, null);
        RagMessage marketing = new RagMessage(UUID.randomUUID(), conversationId, 3, sender, "A",
                "Phòng marketing lo chiến dịch ra mắt.", Instant.parse("2026-12-19T10:01:00Z"), null, null);
        List<RagMessage> recent = List.of(fact, marketing);
        RetrievalResult retrieval = new RetrievalResult(
                List.of(new ScoredMessage(fact, 0.9)), fact, List.of(), 0.9, 0,
                Map.of(fact.id(), fact));

        assertThat(RagRetrievalService.providerPrefilterAdmits(
                "Việc nàyBuoi trinh dien bat dau luc may gio? dien ra khi nao?",
                SummaryLanguage.VI, recent, retrieval)).isTrue();
        assertThat(RagRetrievalService.providerPrefilterAdmits(
                "Địa điểm buổi trình diễn ở đâu?", SummaryLanguage.VI, recent, retrieval)).isTrue();
        assertThat(RagRetrievalService.providerPrefilterAdmits(
                "Buổi trình diễn diễn ra ở đâu?", SummaryLanguage.VI, recent, retrieval)).isTrue();
        assertThat(RagRetrievalService.providerPrefilterAdmits(
                "Việc này xảy ra khi nào?", SummaryLanguage.VI, recent, retrieval)).isTrue();
        // A longer distinctive term with a one-character typo still matches.
        assertThat(RagRetrievalService.providerPrefilterAdmits(
                "Phòng markting ở đâu?", SummaryLanguage.VI, recent, retrieval)).isTrue();
        // Unrelated questions still fail with at least three absent salient terms.
        assertThat(RagRetrievalService.providerPrefilterAdmits(
                "Kế hoạch mở rộng thị trường nước ngoài ra sao?", SummaryLanguage.VI, recent, retrieval)).isFalse();
        assertThat(RagRetrievalService.providerPrefilterAdmits(
                "Lương tháng này bao nhiêu?", SummaryLanguage.VI, recent, retrieval)).isFalse();
    }
}
