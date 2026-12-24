package com.nexachat.rag;

import com.nexachat.summary.model.SummaryLanguage;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.SoftAssertions.assertSoftly;
import com.nexachat.rag.model.AskMode;
public class RagRepresentativeSliceEvaluationTest {

    @Test
    public void developmentSliceMeetsRetrievalAndAbstentionTargets() throws Exception {
        var report = RagRepresentativeEvaluation.run(RagRepresentativeCorpus.load("dev"));
        report.print();

        assertSoftly(softly -> {
            softly.assertThat(report.recallAt(5)).as("Recall@5").isGreaterThanOrEqualTo(0.90);
            softly.assertThat(report.reciprocalRank()).as("MRR").isGreaterThanOrEqualTo(0.85);
            softly.assertThat(report.citationValidity()).as("citation validity").isGreaterThanOrEqualTo(0.95);
            softly.assertThat(report.zeroLlm()).as("requests without simulated LLM routing").isGreaterThanOrEqualTo(0.80);
            softly.assertThat(report.positives()).filteredOn(result -> !result.supportedAnswer())
                    .extracting(result -> result.question().id()).as("positive requests without a grounded answer").isEmpty();
            softly.assertThat(report.negatives()).filteredOn(result -> !result.abstained())
                    .extracting(result -> result.question().id()).as("negative requests that did not abstain").isEmpty();
            softly.assertThat(report.cases()).filteredOn(RagRepresentativeEvaluation.CaseResult::scopeViolation)
                    .extracting(result -> result.question().id()).as("out-of-scope evidence").isEmpty();
        });
    }

    @Test
    public void recordsNamedProviderRoutingAndWhyAnAdmittedSourceCouldNotBeQuoted() {
        var fact = new RagRepresentativeCorpus.Message("fact", "Nell",
                "The inspection desk is near reception and "
                        + "below the fresh floor sign ".repeat(40) + "is staffed.", false, false);
        var other = new RagRepresentativeCorpus.Message("other", "Robin",
                "The inspection desk is beside the warehouse door.", false, false);
        var conversation = new RagRepresentativeCorpus.Conversation("fixtures", 0, List.of(fact, other));
        var question = new RagRepresentativeCorpus.Question("named-long", conversation.id(), SummaryLanguage.EN,
                RagRepresentativeCorpus.Category.LOOKUP, "According to Nell, where is the inspection desk?",
                List.of(fact.id()), "reception");
        var report = RagRepresentativeEvaluation.run(new RagRepresentativeCorpus(1, "dev-stage-probe", 91827,
                List.of(conversation), List.of(question)));

        var result = report.cases().getFirst();
        assertThat(result.admittedGoldRank()).isEqualTo(1);
        assertThat(result.goldInPrompt()).isTrue();
        assertThat(result.groundedGold()).isFalse();
        assertThat(result.scopeViolation()).isFalse();
        assertThat(result.providerRoutes()).isEqualTo(1);
        assertThat(result.mode()).isEqualTo(AskMode.NOT_FOUND);
        assertThat(result.citations()).isZero();
    }
}
