package com.nexachat.rag.support;

import com.nexachat.summary.model.SummaryLanguage;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;
import com.nexachat.rag.model.AskPriorTurn;
public class RagQueryRewriterTest {

    @Test
    public void rewritesVietnameseAndEnglishFollowUpsWithEntityTermsFromPriorTurns() {
        List<AskPriorTurn> viTurns = List.of(
                new AskPriorTurn("Hội thảo Nexa Summit tổ chức khi nào?", "Thứ Sáu tuần sau."));
        String viRewritten = RagQueryRewriter.rewrite("Còn địa điểm?", viTurns, SummaryLanguage.VI);
        assertThat(viRewritten).contains("Nexa").contains("Summit");

        List<AskPriorTurn> enTurns = List.of(
                new AskPriorTurn("Who is leading the server migration?", "Alice is leading it."));
        String enRewritten = RagQueryRewriter.rewrite("What about the deadline?", enTurns, SummaryLanguage.EN);
        assertThat(enRewritten).contains("server").contains("migration");
    }

    @Test
    public void leavesStandaloneRichQuestionsUntouched() {
        List<AskPriorTurn> turns = List.of(
                new AskPriorTurn("Where is lunch today?", "Floor 2 cafeteria."));
        String standalone = "When does the annual security audit start for mobile?";
        assertThat(RagQueryRewriter.rewrite(standalone, turns, SummaryLanguage.EN))
                .isEqualTo(standalone);
    }
}
