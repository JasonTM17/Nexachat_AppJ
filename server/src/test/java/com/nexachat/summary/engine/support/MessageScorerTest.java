package com.nexachat.summary.engine.support;

import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.nexachat.summary.engine.model.SummaryCandidate;
import com.nexachat.summary.engine.model.SummaryLanguage;
import com.nexachat.summary.engine.model.SummaryMessage;
import com.nexachat.summary.engine.model.SummarySignals;
public class MessageScorerTest {

    @Test
    public void emptyInputProducesNoCandidates() {
        assertTrue(MessageScorer.score(List.of(), SummaryLanguage.EN).isEmpty());
    }

    @Test
    public void pinnedDuplicateOutranksTheSameWording() {
        SummaryMessage plain = new SummaryMessage("a", 1, "u", "An", "ok");
        SummaryMessage pinned = new SummaryMessage(
                "b",
                2,
                "u",
                "An",
                "ok",
                null,
                null,
                new SummarySignals(null, 0, true));

        List<SummaryCandidate> scored = MessageScorer.score(List.of(plain, pinned), SummaryLanguage.EN);

        assertEquals(2, scored.size());
        assertEquals(0.0, scored.get(0).score(), 1e-9);
        assertEquals(1.0, scored.get(1).score(), 1e-9);
    }
}
