package com.nexachat.rag.dto;

import com.nexachat.summary.model.SummaryLanguage;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import com.nexachat.rag.model.AskPriorTurn;
import com.nexachat.rag.model.VerifiedAskPriorTurn;
import com.nexachat.rag.support.AskPriorTurns;
public record AskRequest(
        @NotBlank(message = "question must not be blank")
        @Size(min = 1, max = 500, message = "question must be between 1 and 500 characters")
        String question,
        SummaryLanguage language,
        @Valid
        @Size(max = 3)
        List<AskPriorTurn> priorTurns,
        @Size(max = AskPriorTurns.MAX) List<@NotNull @Valid VerifiedAskPriorTurn> verifiedPriorTurns) {

    public AskRequest {
        language = language == null ? SummaryLanguage.AUTO : language;
        priorTurns = AskPriorTurns.sanitize(priorTurns);
        verifiedPriorTurns = verifiedPriorTurns == null
                ? List.of() : Collections.unmodifiableList(new ArrayList<>(verifiedPriorTurns));
    }

    public AskRequest(String question, SummaryLanguage language, List<AskPriorTurn> priorTurns) {
        this(question, language, priorTurns, List.of());
    }

    public AskRequest(String question, SummaryLanguage language) {
        this(question, language, List.of());
    }
}
